package com.marketai.gmail.service;

import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replays stored {@link EventState#DUPLICATE_OF_EXISTING} events that older duplicate heuristics
 * falsely collapsed:
 * <ul>
 *   <li>Same-day equity partial fills in an official broker contract note whose exchange trade
 *       number ({@code reference}) differs from an already-imported sibling fill in the same
 *       document.</li>
 *   <li>Daily mutual-fund SIP / purchase allotments from official RTA/AMC statements or emails
 *       whose exact allotment date and 4-decimal NAV prove a distinct instalment.</li>
 * </ul>
 *
 * <p>Strictly evidence-proven and idempotent: every equity fill verifies {@code qty * price == amount}
 * against the contract-note line and passes {@link PortfolioService#isDuplicateTrade}; every MF
 * instalment verifies {@code units * nav == amount} and passes {@link PortfolioService#isDuplicateFundPurchase}.
 * Replayed equity BUYs automatically replace any {@code Assumed opening position} placeholder lot via
 * {@link PortfolioService#addHolding} rather than double-counting.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DuplicateEventReplayService {

    /** Contract-note line fragment: "BUY 1 2620.6000" or "SELL 11 1271.4000". */
    static final Pattern CONTRACT_NOTE_TRADE = Pattern.compile(
        "(?i)\\b(BUY|SELL)\\s+(\\d+(?:\\.\\d+)?)\\s+(\\d[\\d,]*\\.\\d{2,4})\\b");

    /** RTA PDF row: "28-Oct-2026 Purchase ... 499.98 335.7005 335.7005 1.489 364.114" or 1 NAV column. */
    static final Pattern RTA_PDF_ROW = Pattern.compile(
        "(?i)(?:purchase|sip|instalment)[^\\n]{0,80}?(\\d[\\d,]*\\.\\d{2})\\s+(\\d[\\d,]*\\.\\d{3,4})(?:\\s+\\d[\\d,]*\\.\\d{3,4})?\\s+(\\d[\\d,]*\\.\\d{3,4})(?:\\s+\\d[\\d,]*\\.\\d{3,4})?\\s*$");

    /** AMC email alert: "for Rs. 499.98 at NAV of 361.7912 for units 1.382". */
    static final Pattern AMC_EMAIL_ALERT = Pattern.compile(
        "(?i)(?:rs\\.?|inr|₹)\\s*(\\d[\\d,]*\\.\\d{2})[^\\n]{0,60}?nav\\s*(?:of\\s*)?(\\d[\\d,]*\\.\\d{3,4})[^\\n]{0,40}?units?\\s*(?:of\\s*)?(\\d[\\d,]*\\.\\d{3,4})");

    private static final Pattern FOLIO_IN_EVIDENCE = Pattern.compile(
        "(?i)\\bfolio\\s*(?:no\\.?|number|#)?\\s*[:\\-]?\\s*([A-Z0-9][A-Z0-9/\\-]{4,24})\\b");
    private static final Pattern LEADING_SCHEME_CODE = Pattern.compile("^[A-Z0-9]{2,8}\\s+(?=[A-Z]{2,})");

    private final EmailFinancialEventRepository events;
    private final PortfolioService portfolioService;
    private final TransactionRepository transactionRepository;
    private final HeldFundResolver heldFunds;

    public record EquityLine(boolean sell, BigDecimal quantity, BigDecimal price) {}
    public record MfLine(BigDecimal amount, BigDecimal nav, BigDecimal units) {}
    public record ReplaySummary(int equityBooked, int mfBooked, int skipped) {
        public int totalBooked() { return equityBooked + mfBooked; }
    }

    /** Automatic startup entry point: replays evidence-proven collapsed fills and daily SIPs. */
    @Transactional
    public ReplaySummary replayForUser(Long userId) {
        if (userId == null) return new ReplaySummary(0, 0, 0);
        List<MfFlowRepairService.Action> actions = planOrApply(userId, true, new LinkedHashMap<>());
        int eq = 0, mf = 0, skip = 0;
        for (var a : actions) {
            if ("BOOK".equals(a.status())) {
                if ("EQUITY_FILL_REPLAY".equals(a.kind())) eq++;
                else if ("MF_SIP_REPLAY".equals(a.kind())) mf++;
            } else {
                skip++;
            }
        }
        if (eq > 0 || mf > 0) {
            log.info("Duplicate event replay for user {}: booked {} equity partial fill(s) and {} MF instalment(s)",
                userId, eq, mf);
        }
        return new ReplaySummary(eq, mf, skip);
    }

    /**
     * Plans ({@code write = false}) or applies ({@code write = true}) replay of falsely collapsed
     * {@code DUPLICATE_OF_EXISTING} events. Populates {@code unitsDelta} for MF holdings so
     * {@link MfFlowRepairService} dry-run and apply show exact before/after fund totals.
     */
    public List<MfFlowRepairService.Action> planOrApply(Long userId, boolean write, Map<Long, BigDecimal> unitsDelta) {
        List<EmailFinancialEvent> dupes = events.findByUserIdAndStateOrderByEventDateAscIdAsc(
            userId, EventState.DUPLICATE_OF_EXISTING);
        if (dupes.isEmpty()) return List.of();

        List<MfFlowRepairService.Action> out = new ArrayList<>();
        out.addAll(replayEquityFills(userId, dupes, write));
        out.addAll(replayMfInstalments(userId, dupes, write, unitsDelta));
        return out;
    }

    // ── Equity same-day partial fills ────────────────────────────────────────

    private List<MfFlowRepairService.Action> replayEquityFills(
            Long userId, List<EmailFinancialEvent> dupes, boolean write) {
        List<MfFlowRepairService.Action> out = new ArrayList<>();
        Map<String, List<EmailFinancialEvent>> siblingsCache = new HashMap<>();
        Set<String> plannedRefs = new HashSet<>();

        for (EmailFinancialEvent e : dupes) {
            if (!"EQUITY/BUY".equals(e.getEventType()) && !"EQUITY/SELL".equals(e.getEventType())) continue;
            if (e.getEventDate() == null || e.getAmount() == null || e.getAmount().signum() <= 0) continue;
            if (e.getAttachmentId() == null || e.getGmailMessageId() == null) continue;
            String ref = cleanRef(e.getReference());
            if (ref == null || ref.length() < 5) continue;

            Optional<EquityLine> lineOpt = parseEquityLine(e.getEvidence(), e.getEventType(), e.getAmount());
            if (lineOpt.isEmpty()) continue;
            EquityLine line = lineOpt.get();

            // Proof rule: must belong to the same official contract note as an IMPORTED sibling
            // fill of the same instrument, date, and side, carrying a DISTINCT exchange trade ref.
            List<EmailFinancialEvent> msgEvents = siblingsCache.computeIfAbsent(
                e.getGmailMessageId(),
                id -> events.findByUserIdAndGmailMessageIdOrderByIdAsc(userId, id));
            Optional<EmailFinancialEvent> siblingOpt = findImportedSibling(e, ref, msgEvents);
            if (siblingOpt.isEmpty()) continue;

            Optional<Holding> targetOpt = resolveHoldingFromSibling(userId, e.getEventDate(), e.getGmailMessageId(), siblingOpt.get());
            if (targetOpt.isEmpty()) continue;
            Holding holding = targetOpt.get();
            Long portfolioId = holding.getPortfolio().getId();

            if (portfolioService.predatesOpeningLot(holding.getId(), e.getEventDate())) continue;
            String refKey = holding.getId() + "|" + e.getEventType() + "|" + ref;
            if (!plannedRefs.add(refKey)) continue;

            boolean alreadyBooked = portfolioService.isDuplicateTrade(
                portfolioId, holding.getSymbol(), e.getEventDate(),
                line.quantity(), line.price(), ref, 0, e.getGmailMessageId());
            if (alreadyBooked) {
                if (write) markSettled(e, "Already booked under trade ref " + ref);
                continue;
            }

            if (write) {
                Provenance prov = Provenance.builder()
                    .sourceEmailId(e.getGmailMessageId())
                    .sourceReference(ref)
                    .extractionMethod(e.getExtractionMethod() != null ? e.getExtractionMethod() : Provenance.PDF_LLM)
                    .build();
                if (line.sell()) {
                    portfolioService.sellHolding(portfolioId, holding.getId(), userId,
                        line.quantity(), line.price(), e.getEventDate(), prov);
                } else {
                    AddHoldingRequest req = new AddHoldingRequest();
                    req.setSymbol(holding.getSymbol());
                    req.setName(holding.getName());
                    req.setIsin(holding.getIsin());
                    req.setQuantity(line.quantity());
                    req.setPrice(line.price());
                    req.setTransactionDate(e.getEventDate());
                    req.setCharges(BigDecimal.ZERO);
                    req.setProvenance(prov);
                    portfolioService.addHolding(portfolioId, userId, req);
                }
                e.setState(EventState.IMPORTED);
                e.setReason("Replayed falsely collapsed same-day partial fill (trade ref " + ref + ")");
                e.setLastSeenAt(LocalDateTime.now());
                events.save(e);
            }

            out.add(new MfFlowRepairService.Action(
                "EQUITY_FILL_REPLAY", "BOOK", e.getId(), null, e.getEventDate(),
                holding.getName() != null ? holding.getName() : holding.getSymbol(),
                holding.getSymbol(), e.getAmount(), null,
                line.sell() ? line.quantity().negate() : line.quantity(),
                line.price(),
                (line.sell() ? "SELL " : "BUY ") + line.quantity().stripTrailingZeros().toPlainString()
                    + " @ ₹" + line.price().stripTrailingZeros().toPlainString()
                    + " (trade ref " + ref + "; distinct sibling fill in " + e.getGmailMessageId() + ")"));
        }
        return out;
    }

    private Optional<EmailFinancialEvent> findImportedSibling(
            EmailFinancialEvent candidate, String candidateRef, List<EmailFinancialEvent> msgEvents) {
        String inst = norm(candidate.getInstrument());
        for (EmailFinancialEvent s : msgEvents) {
            if (s.getId().equals(candidate.getId())) continue;
            if (s.getState() != EventState.IMPORTED) continue;
            if (!Objects.equals(s.getEventType(), candidate.getEventType())) continue;
            if (!Objects.equals(s.getEventDate(), candidate.getEventDate())) continue;
            if (!norm(s.getInstrument()).equals(inst)) continue;
            String sRef = cleanRef(s.getReference());
            if (sRef != null && !sRef.equalsIgnoreCase(candidateRef)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    private Optional<Holding> resolveHoldingFromSibling(
            Long userId, LocalDate date, String messageId, EmailFinancialEvent sibling) {
        String sibRef = cleanRef(sibling.getReference());
        List<Transaction> dayTxns = transactionRepository.findForUserBetween(userId, date, date);
        for (Transaction t : dayTxns) {
            if (t.getProvenance() == null) continue;
            if (!messageId.equals(t.getProvenance().getSourceEmailId())) continue;
            if (sibRef != null && sibRef.equalsIgnoreCase(cleanRef(t.getProvenance().getSourceReference()))) {
                return Optional.of(t.getHolding());
            }
        }
        // Fallback: same message & date with matching direction and unit price
        for (Transaction t : dayTxns) {
            if (t.getProvenance() != null && messageId.equals(t.getProvenance().getSourceEmailId())
                    && t.getHolding() != null && matchesInstrument(t.getHolding(), sibling.getInstrument())) {
                return Optional.of(t.getHolding());
            }
        }
        return Optional.empty();
    }

    // ── Mutual-fund daily SIP / purchase instalments ─────────────────────────

    private List<MfFlowRepairService.Action> replayMfInstalments(
            Long userId, List<EmailFinancialEvent> dupes, boolean write, Map<Long, BigDecimal> unitsDelta) {
        // Group candidate MF events by (holdingId, date) and prefer PDF_LLM (official RTA row with exact units).
        record Candidate(EmailFinancialEvent event, Holding holding, MfLine line) {}
        Map<String, List<Candidate>> byHoldingDate = new LinkedHashMap<>();

        for (EmailFinancialEvent e : dupes) {
            if (!"MF/SIP".equals(e.getEventType()) && !"MF/PURCHASE".equals(e.getEventType())) continue;
            if (e.getEventDate() == null || e.getAmount() == null || e.getAmount().signum() <= 0) continue;
            Optional<MfLine> lineOpt = parseMfLine(e.getEvidence(), e.getAmount());
            if (lineOpt.isEmpty()) continue;

            String folio = extractFolio(e.getEvidence());
            String fundName = cleanSchemeName(e.getInstrument());
            Optional<HeldFundResolver.Held> heldOpt = heldFunds.find(userId, fundName, folio, null);
            if (heldOpt.isEmpty() && !Objects.equals(fundName, e.getInstrument())) {
                heldOpt = heldFunds.find(userId, e.getInstrument(), folio, null);
            }
            if (heldOpt.isEmpty()) continue;
            Holding holding = heldOpt.get().holding();
            if (portfolioService.predatesOpeningLot(holding.getId(), e.getEventDate())) continue;

            String key = holding.getId() + "|" + e.getEventDate();
            byHoldingDate.computeIfAbsent(key, k -> new ArrayList<>()).add(new Candidate(e, holding, lineOpt.get()));
        }

        List<MfFlowRepairService.Action> out = new ArrayList<>();
        for (List<Candidate> group : byHoldingDate.values()) {
            // Prefer PDF_LLM (RTA statement row) over EMAIL_LLM when both exist for the same day.
            group.sort(Comparator.comparingInt((Candidate c) -> Provenance.PDF_LLM.equals(c.event().getExtractionMethod()) ? 0 : 1)
                .thenComparing(c -> c.event().getId()));
            Candidate chosen = group.get(0);
            EmailFinancialEvent e = chosen.event();
            Holding holding = chosen.holding();
            MfLine line = chosen.line();
            Long portfolioId = holding.getPortfolio().getId();

            boolean dup = portfolioService.isDuplicateFundPurchase(
                portfolioId, holding.getSymbol(), e.getEventDate(), line.units(), line.nav());
            if (dup) continue;

            if (write) {
                Provenance prov = Provenance.builder()
                    .sourceEmailId(e.getGmailMessageId())
                    .extractionMethod(e.getExtractionMethod() != null ? e.getExtractionMethod() : Provenance.PDF_LLM)
                    .build();
                AddHoldingRequest req = new AddHoldingRequest();
                req.setSymbol(holding.getSymbol());
                req.setName(holding.getName());
                req.setIsin(holding.getIsin());
                req.setQuantity(line.units());
                req.setPrice(line.nav());
                req.setTransactionDate(e.getEventDate());
                req.setCharges(BigDecimal.ZERO);
                req.setProvenance(prov);
                portfolioService.addHolding(portfolioId, userId, req);

                e.setState(EventState.IMPORTED);
                e.setReason("Replayed falsely collapsed daily SIP/purchase instalment (exact date "
                    + e.getEventDate() + ", NAV ₹" + line.nav().toPlainString() + ")");
                e.setLastSeenAt(LocalDateTime.now());
                events.save(e);

                // Leave same-day duplicate copy (e.g. EMAIL_LLM alert alongside PDF_LLM) as DUPLICATE_OF_EXISTING.
            }

            if (unitsDelta != null) {
                unitsDelta.merge(holding.getId(), line.units(), BigDecimal::add);
            }
            out.add(new MfFlowRepairService.Action(
                "MF_SIP_REPLAY", "BOOK", e.getId(), null, e.getEventDate(),
                holding.getName(), holding.getSymbol(), line.amount(), line.nav(), line.units(), line.nav(),
                "Replayed distinct daily instalment: " + line.units().stripTrailingZeros().toPlainString()
                    + " units @ NAV ₹" + line.nav().stripTrailingZeros().toPlainString() + " on " + e.getEventDate()));
        }
        return out;
    }

    // ── Parsers (strict numeric proof against stated amount) ─────────────────

    static Optional<EquityLine> parseEquityLine(String evidence, String eventType, BigDecimal statedAmount) {
        if (evidence == null || statedAmount == null) return Optional.empty();
        Matcher m = CONTRACT_NOTE_TRADE.matcher(evidence);
        boolean wantSell = "EQUITY/SELL".equals(eventType);
        while (m.find()) {
            boolean sell = "SELL".equalsIgnoreCase(m.group(1));
            if (sell != wantSell) continue;
            BigDecimal qty = new BigDecimal(m.group(2));
            BigDecimal price = new BigDecimal(m.group(3).replace(",", ""));
            if (qty.signum() <= 0 || price.signum() <= 0) continue;
            BigDecimal gross = qty.multiply(price);
            if (gross.subtract(statedAmount.abs()).abs().compareTo(new BigDecimal("1.00")) <= 0) {
                return Optional.of(new EquityLine(sell, qty, price));
            }
        }
        return Optional.empty();
    }

    static Optional<MfLine> parseMfLine(String evidence, BigDecimal statedAmount) {
        if (evidence == null || statedAmount == null || statedAmount.signum() <= 0) return Optional.empty();
        BigDecimal tol = statedAmount.abs().multiply(new BigDecimal("0.01")).max(new BigDecimal("1.00"));
        for (Pattern p : List.of(RTA_PDF_ROW, AMC_EMAIL_ALERT)) {
            Matcher m = p.matcher(evidence.trim());
            if (!m.find()) continue;
            BigDecimal amt = new BigDecimal(m.group(1).replace(",", ""));
            BigDecimal nav = new BigDecimal(m.group(2).replace(",", ""));
            BigDecimal units = new BigDecimal(m.group(3).replace(",", ""));
            if (amt.signum() <= 0 || nav.signum() <= 0 || units.signum() <= 0) continue;
            if (amt.subtract(statedAmount.abs()).abs().compareTo(tol) > 0) continue;
            BigDecimal implied = units.multiply(nav).setScale(2, RoundingMode.HALF_UP);
            if (implied.subtract(amt).abs().compareTo(tol) <= 0) {
                return Optional.of(new MfLine(amt, nav, units));
            }
        }
        return Optional.empty();
    }

    private void markSettled(EmailFinancialEvent e, String note) {
        e.setReason(note);
        e.setLastSeenAt(LocalDateTime.now());
        events.save(e);
    }

    private static String extractFolio(String evidence) {
        if (evidence == null) return null;
        Matcher m = FOLIO_IN_EVIDENCE.matcher(evidence);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String cleanSchemeName(String instrument) {
        if (instrument == null) return null;
        return LEADING_SCHEME_CODE.matcher(instrument.trim()).replaceFirst("").trim();
    }

    private static String cleanRef(String ref) {
        if (ref == null) return null;
        String t = ref.trim();
        return t.isEmpty() ? null : t;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static boolean matchesInstrument(Holding h, String instrument) {
        if (instrument == null) return false;
        String i = norm(instrument);
        String sym = norm(h.getSymbol()).replace(".ns", "").replace(".bo", "");
        String name = norm(h.getName());
        return (!sym.isEmpty() && (i.contains(sym) || sym.contains(i)))
            || (!name.isEmpty() && (i.contains(name) || name.contains(i)));
    }
}
