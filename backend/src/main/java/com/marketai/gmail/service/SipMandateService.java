package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.learning.LearningStatus;
import com.marketai.learning.ParserGapService;
import com.marketai.learning.SipMandateRule;
import com.marketai.learning.SipMandateRuleRepository;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Learns which scheme a standing bank mandate feeds, from the fund house's own SIP debit alerts, instead of assuming.
 *
 * <p>A bank debit "towards HDFC Mutual Fund OTM/••••0633 with UMRN HDFC••••2408" names a mandate and a payee, never the
 * scheme or plan. The fund house's alert for the same instalment does ("HDFC Flexi Cap Fund - Direct Plan - Growth
 * Option", folio ending 6883, ₹5,000). When the alert's date is the debit's date or up to three days after, the amounts
 * agree and one scheme fits, the debit is that scheme's purchase. Several such pairs agreeing teach a
 * {@link SipMandateRule} keyed on the bank account's last four digits, the masked mandate references and the payee, and
 * the rule then names the scheme for debits whose own alert was never stored — those are attributed as
 * <em>inferred from the mandate</em>, flagged, and revocable.
 *
 * <p>What this never does: attribute a debit that the evidence does not cover (an extra debit on a day the mandate
 * already debited, or an amount no alert ever showed) — those are recorded as "scheme unverified", booked to no fund,
 * and collected under one parser gap that closes by itself when an allotment or statement names the scheme; and touch a
 * debit from an account of someone else (see {@link ExcludedAccounts}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SipMandateService {

    /** Alert-and-debit pairs that must agree, one scheme throughout, before a mandate is remembered. */
    static final int MIN_PAIRS = 2;
    /** An alert states the debit on its own date or up to this many days after it. */
    static final int ALERT_WINDOW_DAYS = 3;
    /** A statement line may be dated up to this many days after the debit. */
    static final int STATEMENT_WINDOW_DAYS = 7;

    static final String UNVERIFIED_MARK = " MF SIP — scheme unverified";
    static final String ATTRIBUTION_MARK = "mandate rule #";
    /** Reason written on an alert that was matched to a bank debit, so it is not later mistaken for a booked purchase. */
    static final String MATCHED_ALERT_PREFIX = "Matched to the ₹";
    static final String ALERT_MATCH_MARK = "sip alert match";
    /** Synthetic message id of the one review item that represents a mandate's unverified debits. */
    public static final String GAP_MESSAGE_PREFIX = "mandate-gap:";

    private static final Pattern FUND_HOUSE = Pattern.compile("(?i)mutual\\s*fund|\\bamc\\b|\\bmf\\b");
    private static final Pattern OTM = Pattern.compile("(?i)\\bOTM/\\S*?(\\d{3,})");
    private static final Pattern UMRN = Pattern.compile("(?i)\\bUMRN\\s+\\S*?(\\d{3,})");
    private static final Pattern DUE_NOTICE = Pattern.compile("(?i)\\bis due on\\b|\\bwill be debited\\b|\\bupcoming\\b");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    private final EmailFinancialEventRepository events;
    private final EmailReviewItemRepository reviewItems;
    private final SipMandateRuleRepository rules;
    private final HeldFundResolver heldFunds;
    private final MfSchemeLinkService schemeLinks;
    private final ExcludedAccounts excluded;
    private final PortfolioService portfolioService;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;

    @Autowired(required = false)
    private ParserGapService parserGaps;

    // --- vocabulary -----------------------------------------------------------------------------

    /** The fund an attribution names; {@code held} is its holding when the user has one. */
    public record Fund(HeldFundResolver.Held held, String name, String folioTail, String isin, String key) {
        public Long holdingId() { return held == null ? null : held.holding().getId(); }
    }

    public enum Kind {
        /** The fund house's own alert (or allotment) for this debit names the scheme. */
        VERIFIED,
        /** No alert for this debit, but a mandate learned from other debits names the scheme. */
        INFERRED,
        /** Nothing names the scheme: recorded, booked to no fund. */
        UNVERIFIED
    }

    /**
     * @param covered a real purchase of this debit is already booked (the evidence is an imported purchase), so no
     *                units are estimated from the debit
     */
    public record Attribution(Kind kind, EmailFinancialEvent debit, List<EmailFinancialEvent> mirrors, SipMandateRule rule,
                              Fund fund, List<EmailFinancialEvent> evidence, boolean covered, String mandateKey, String note) {
        public boolean attributed() { return kind != Kind.UNVERIFIED; }
    }

    public record Analysis(List<Attribution> attributions, List<SipMandateRule> rules, List<String> findings) {
        public List<Attribution> unverified() {
            return attributions.stream().filter(a -> a.kind() == Kind.UNVERIFIED).toList();
        }
    }

    /** The references a bank prints on a mandate debit; empty when the debit names no mandate. */
    record Refs(String bankLast4, String mandateKey, String payeeKey) {
        static Optional<Refs> of(EmailFinancialEvent e) {
            String text = ((e.getEvidence() == null ? "" : e.getEvidence()) + " " + (e.getReference() == null ? "" : e.getReference())
                + " " + (e.getInstrument() == null ? "" : e.getInstrument()));
            String otm = last4(OTM, text), umrn = last4(UMRN, text);
            String bank = ExcludedAccounts.tailOf(e);
            String payee = payeeOf(e);
            if (bank == null || payee.isEmpty() || (otm.isEmpty() && umrn.isEmpty())) return Optional.empty();
            return Optional.of(new Refs(bank, otm + "|" + umrn, payee));
        }

        String groupKey() { return bankLast4 + "|" + mandateKey + "|" + payeeKey; }

        private static String last4(Pattern p, String text) {
            Matcher m = p.matcher(text);
            if (!m.find()) return "";
            String d = m.group(1);
            return d.length() > 4 ? d.substring(d.length() - 4) : d;
        }

        private static String payeeOf(EmailFinancialEvent e) {
            String m = e.getMerchant();
            if ((m == null || m.isBlank()) && e.getEvidence() != null) {
                Matcher t = Pattern.compile("(?i)towards\\s+(.+?)\\s+OTM").matcher(e.getEvidence());
                if (t.find()) m = t.group(1);
            }
            return m == null ? "" : m.toLowerCase(Locale.ROOT).replaceAll("(?i)\\s*otm.*$", "").replaceAll("[^a-z0-9]", "");
        }
    }

    private record Debit(EmailFinancialEvent event, Refs refs) { }

    /** One purchase-like event that names a scheme, with every duplicate of it folded in. */
    private record Evidence(EmailFinancialEvent event, List<EmailFinancialEvent> same, Fund fund, boolean statementLine) {
        LocalDate date() { return event.getEventDate(); }
    }

    // --- analysis -------------------------------------------------------------------------------

    /** What would be learned and attributed, written nowhere. */
    @Transactional(readOnly = true)
    public Analysis plan(Long uid) { return analyse(uid, false); }

    /** The same analysis, remembering the mandates it learned. */
    @Transactional
    public Analysis learn(Long uid) { return analyse(uid, true); }

    private Analysis analyse(Long uid, boolean persist) {
        List<String> findings = new ArrayList<>();
        ExcludedAccounts.Scope scope = excluded.scope(uid);

        List<EmailFinancialEvent> bankDebits = events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(uid, "BANK/DEBIT");
        Map<String, List<Debit>> groups = new LinkedHashMap<>();
        List<EmailFinancialEvent> refLess = new ArrayList<>();
        for (EmailFinancialEvent e : bankDebits) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0 || e.getEventDate() == null || scope.covers(e)) continue;
            if (!awaitingOrProcessed(e) || !fundHouseText(e)) continue;
            Optional<Refs> refs = Refs.of(e);
            if (refs.isPresent()) groups.computeIfAbsent(refs.get().groupKey() + "|" + money(e.getAmount()), k -> new ArrayList<>())
                .add(new Debit(e, refs.get()));
            else refLess.add(e);
        }
        if (groups.isEmpty()) return new Analysis(List.of(), List.of(), findings);

        List<Evidence> evidence = evidenceEvents(uid, scope);
        Map<Long, Boolean> used = new HashMap<>();
        Map<Long, String> ambiguous = new HashMap<>();
        List<Attribution> out = new ArrayList<>();
        List<SipMandateRule> learned = new ArrayList<>();
        List<Debit> extras = new ArrayList<>();
        Map<String, SipMandateRule> ruleByGroup = new HashMap<>();
        Map<String, List<Object[]>> pairsByGroup = new LinkedHashMap<>();

        for (Map.Entry<String, List<Debit>> g : groups.entrySet()) {
            Map<LocalDate, List<Debit>> byDay = new LinkedHashMap<>();
            g.getValue().stream().sorted(Comparator.comparing((Debit d) -> d.event().getEventDate()).thenComparing(d -> d.event().getId()))
                .forEach(d -> byDay.computeIfAbsent(d.event().getEventDate(), k -> new ArrayList<>()).add(d));
            List<Object[]> pairs = new ArrayList<>();
            for (List<Debit> day : byDay.values()) {
                Debit slot = day.get(0);
                for (int i = 1; i < day.size(); i++) extras.add(day.get(i));
                Optional<Evidence> ev = pair(slot, evidence, used, ambiguous, findings);
                ev.ifPresent(x -> pairs.add(new Object[] {slot, x}));
            }
            pairsByGroup.put(g.getKey(), pairs);
        }

        // Learn (or confirm) one rule per mandate and amount from the pairs that agree.
        for (Map.Entry<String, List<Object[]>> g : pairsByGroup.entrySet()) {
            Debit first = groups.get(g.getKey()).get(0);
            Refs refs = first.refs();
            BigDecimal amount = first.event().getAmount().setScale(2, RoundingMode.HALF_UP);
            Optional<SipMandateRule> existing = rules.findByUserIdAndBankLast4AndMandateKeyAndPayeeKeyAndAmount(
                uid, refs.bankLast4(), refs.mandateKey(), refs.payeeKey(), amount);
            List<Object[]> pairs = g.getValue();
            Map<String, Fund> funds = new LinkedHashMap<>();
            for (Object[] p : pairs) funds.putIfAbsent(((Evidence) p[1]).fund().key(), ((Evidence) p[1]).fund());
            if (existing.isPresent() && !existing.get().applies()) {
                findings.add("The mandate ending " + refs.bankLast4() + " (₹" + money(amount) + ") has a forgotten rule; it is not applied.");
                continue;
            }
            if (existing.isPresent()) {
                SipMandateRule r = existing.get();
                if (funds.size() > 1 || (funds.size() == 1 && !sameFund(r, funds.values().iterator().next()))) {
                    findings.add("Alerts for the mandate ending " + refs.bankLast4() + " (₹" + money(amount) + ") now name a scheme other than rule #"
                        + r.getId() + "'s; each debit follows its own alert and the rule is left for you to forget or keep.");
                } else if (!pairs.isEmpty() && persist) {
                    refresh(r, pairs);
                    rules.save(r);
                }
                ruleByGroup.put(g.getKey(), r);
                learned.add(r);
                continue;
            }
            if (pairs.size() >= MIN_PAIRS && funds.size() == 1) {
                Fund f = funds.values().iterator().next();
                SipMandateRule r = SipMandateRule.builder().userId(uid).bankLast4(refs.bankLast4()).mandateKey(refs.mandateKey())
                    .payeeKey(refs.payeeKey()).amount(amount).folioTail(f.folioTail()).schemeCode(schemeCodeOf(f)).isin(f.isin())
                    .schemeName(f.name()).status(LearningStatus.ACTIVE).createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
                refresh(r, pairs);
                if (persist) r = rules.save(r);
                ruleByGroup.put(g.getKey(), r);
                learned.add(r);
            } else if (funds.size() > 1) {
                findings.add("Alerts for the mandate ending " + refs.bankLast4() + " (₹" + money(amount) + ") name more than one scheme; no rule was learned.");
            }
        }

        // Attribute each day's debit: its own alert first, then the mandate's rule, otherwise nothing.
        Map<Long, Evidence> pairedEvidence = new HashMap<>();
        for (List<Object[]> pairs : pairsByGroup.values()) for (Object[] p : pairs) pairedEvidence.put(((Debit) p[0]).event().getId(), (Evidence) p[1]);
        for (Map.Entry<String, List<Debit>> g : groups.entrySet()) {
            SipMandateRule rule = ruleByGroup.get(g.getKey());
            Map<LocalDate, Boolean> seenDay = new HashMap<>();
            for (Debit d : g.getValue().stream().sorted(Comparator.comparing((Debit x) -> x.event().getEventDate())
                    .thenComparing(x -> x.event().getId())).toList()) {
                if (seenDay.put(d.event().getEventDate(), true) != null) continue;
                Evidence ev = pairedEvidence.get(d.event().getId());
                if (ev != null) {
                    out.add(verified(d, ev, rule, mirrorsOf(d, refLess)));
                } else if (ambiguous.containsKey(d.event().getId())) {
                    out.add(unverified(d, mirrorsOf(d, refLess), ambiguous.get(d.event().getId())));
                } else if (rule != null && rule.applies()) {
                    Fund f = fundOfRule(uid, rule);
                    out.add(new Attribution(Kind.INFERRED, d.event(), mirrorsOf(d, refLess), rule, f, List.of(), false, d.refs().groupKey(),
                        "inferred from the mandate: " + f.name() + " — mandate rule " + ruleLabel(rule) + ", no alert for this debit"));
                } else {
                    out.add(unverified(d, mirrorsOf(d, refLess), "no alert or rule names the scheme"));
                }
            }
        }

        // Extra debits on a day the mandate already debited: only an alert of their own can name a scheme.
        for (Debit d : extras.stream().sorted(Comparator.comparing((Debit x) -> x.event().getEventDate()).thenComparing(x -> x.event().getId())).toList()) {
            Optional<Evidence> ev = pair(d, evidence, used, ambiguous, findings);
            if (ev.isPresent()) out.add(verified(d, ev.get(), null, mirrorsOf(d, refLess)));
            else out.add(unverified(d, mirrorsOf(d, refLess),
                "a further debit on a day this mandate already debited, and no alert names a scheme for it"));
        }
        out.sort(Comparator.comparing((Attribution a) -> a.debit().getEventDate()).thenComparing(a -> a.debit().getId()));
        return new Analysis(out, learned, findings);
    }

    private Optional<Evidence> pair(Debit d, List<Evidence> evidence, Map<Long, Boolean> used, Map<Long, String> ambiguous,
                                    List<String> findings) {
        List<Evidence> fits = new ArrayList<>();
        for (Evidence e : evidence) {
            if (used.containsKey(e.event().getId()) || e.date() == null) continue;
            if (money(e.event().getAmount()).compareTo(money(d.event().getAmount())) != 0) continue;
            if (!houseMatches(d.refs().payeeKey(), e.event().getInstrument())) continue;
            long days = java.time.temporal.ChronoUnit.DAYS.between(d.event().getEventDate(), e.date());
            if (days < 0 || days > (e.statementLine() ? STATEMENT_WINDOW_DAYS : ALERT_WINDOW_DAYS)) continue;
            fits.add(e);
        }
        if (fits.isEmpty()) return Optional.empty();
        long distinct = fits.stream().map(x -> x.fund().key()).distinct().count();
        if (distinct > 1) {
            String why = "its day's alerts name " + distinct + " different schemes, so none was chosen";
            ambiguous.put(d.event().getId(), why);
            findings.add("The ₹" + money(d.event().getAmount()) + " debit of " + d.event().getEventDate() + ": " + why + ".");
            return Optional.empty();
        }
        Evidence best = fits.stream().min(Comparator.comparing((Evidence x) -> x.date()).thenComparing(x -> x.event().getId())).orElseThrow();
        used.put(best.event().getId(), true);
        for (EmailFinancialEvent s : best.same()) used.put(s.getId(), true);
        return Optional.of(best);
    }

    private Attribution verified(Debit d, Evidence ev, SipMandateRule rule, List<EmailFinancialEvent> mirrors) {
        boolean covered = ev.same().stream().anyMatch(x -> (x.getState() == EventState.IMPORTED
            || x.getState() == EventState.DUPLICATE_OF_EXISTING)
            && (x.getReason() == null || !x.getReason().startsWith(MATCHED_ALERT_PREFIX)));
        SipMandateRule named = rule != null && rule.applies() && sameFund(rule, ev.fund()) ? rule : null;
        return new Attribution(Kind.VERIFIED, d.event(), mirrors, named, ev.fund(), ev.same(), covered, d.refs().groupKey(),
            "verified by the fund house's alert of " + ev.date() + " (event " + ev.event().getId() + ", folio ending "
                + ev.fund().folioTail() + ")" + (named == null ? "" : "; mandate rule " + ruleLabel(named)));
    }

    private Attribution unverified(Debit d, List<EmailFinancialEvent> mirrors, String why) {
        return new Attribution(Kind.UNVERIFIED, d.event(), mirrors, null, null, List.of(), false, d.refs().groupKey(), why);
    }

    /** The statement line of the same payment: same day and amount, and no other bank account named. */
    private static List<EmailFinancialEvent> mirrorsOf(Debit debit, List<EmailFinancialEvent> refLess) {
        EmailFinancialEvent e = debit.event();
        return refLess.stream().filter(m -> e.getEventDate().equals(m.getEventDate())
            && m.getAmount().compareTo(e.getAmount()) == 0 && !m.getId().equals(e.getId())
            && (ExcludedAccounts.tailOf(m) == null || debit.refs().bankLast4().equals(ExcludedAccounts.tailOf(m)))).toList();
    }

    /** A debit not yet turned into a purchase, or one this service already attributed (so a change of rule re-reads it). */
    private static boolean awaitingOrProcessed(EmailFinancialEvent e) {
        String r = e.getReason() == null ? "" : e.getReason();
        if (e.getState() == EventState.RESOLVED && r.startsWith(MfFlowRepairService.INVESTMENT_MONEY_PREFIX)) return true;
        return r.contains(ATTRIBUTION_MARK) || r.contains(ALERT_MATCH_MARK) || r.contains(UNVERIFIED_MARK);
    }

    private static boolean fundHouseText(EmailFinancialEvent e) {
        return FUND_HOUSE.matcher((e.getMerchant() == null ? "" : e.getMerchant()) + " " + (e.getEvidence() == null ? "" : e.getEvidence())).find();
    }

    private List<Evidence> evidenceEvents(Long uid, ExcludedAccounts.Scope scope) {
        List<EmailFinancialEvent> all = new ArrayList<>();
        for (String type : List.of("MF/SIP", "SIP/SIP", "MF/PURCHASE")) all.addAll(events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(uid, type));
        Map<String, Evidence> byKey = new LinkedHashMap<>();
        for (EmailFinancialEvent e : all.stream().sorted(Comparator.comparing(EmailFinancialEvent::getId)).toList()) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0 || e.getEventDate() == null) continue;
            if (e.getInstrument() == null || e.getInstrument().isBlank() || !schemeLinks.statesPlan(e.getInstrument())) continue;
            if (scope.covers(e) || isBank(e.getStatementProvider())) continue;
            if (e.getEvidence() != null && DUE_NOTICE.matcher(e.getEvidence()).find()) continue;
            Fund fund = fundOf(uid, e.getInstrument(), e.getAccount());
            String key = e.getEventDate() + "|" + money(e.getAmount()) + "|" + fund.key();
            Evidence prior = byKey.get(key);
            boolean line = "ATTACHMENT".equalsIgnoreCase(e.getSourceKind());
            if (prior == null) {
                byKey.put(key, new Evidence(e, new ArrayList<>(List.of(e)), fund, line));
            } else {
                prior.same().add(e);
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static boolean isBank(String provider) {
        return provider != null && provider.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").contains("bank");
    }

    private Fund fundOf(Long uid, String instrument, String folio) {
        Optional<HeldFundResolver.Held> held = heldFunds.find(uid, instrument, folio, null);
        String folioTail = tail(folio);
        if (held.isPresent()) {
            Holding h = held.get().holding();
            return new Fund(held.get(), instrument, folioTail, h.getIsin(), "H" + h.getId());
        }
        return new Fund(null, instrument, folioTail, null, "N" + instrument.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""));
    }

    Fund fundOfRule(Long uid, SipMandateRule r) {
        Optional<HeldFundResolver.Held> held = heldFunds.find(uid, r.getSchemeName(), r.getFolioTail(), r.getIsin());
        if (held.isPresent()) return new Fund(held.get(), r.getSchemeName(), r.getFolioTail(), r.getIsin(), "H" + held.get().holding().getId());
        return new Fund(null, r.getSchemeName(), r.getFolioTail(), r.getIsin(), "N" + r.getSchemeName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""));
    }

    private boolean sameFund(SipMandateRule r, Fund f) {
        if (f.held() != null) {
            Optional<HeldFundResolver.Held> ruleHeld = heldFunds.find(r.getUserId(), r.getSchemeName(), r.getFolioTail(), r.getIsin());
            return ruleHeld.isPresent() && ruleHeld.get().holding().getId().equals(f.holdingId());
        }
        return r.getSchemeName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").equals(f.key().substring(1));
    }

    private static String schemeCodeOf(Fund f) { return f.held() == null ? null : f.held().holding().getAmfiSchemeCode(); }

    private void refresh(SipMandateRule r, List<Object[]> pairs) {
        r.setEvidenceCount(Math.max(r.getEvidenceCount(), pairs.size()));
        LocalDate first = null, last = null;
        List<String> parts = new ArrayList<>();
        for (Object[] p : pairs) {
            Evidence ev = (Evidence) p[1];
            if (first == null || ev.date().isBefore(first)) first = ev.date();
            if (last == null || ev.date().isAfter(last)) last = ev.date();
            if (parts.size() < 12) parts.add(ev.date().format(DAY) + " (" + ev.same().stream().map(EmailFinancialEvent::getGmailMessageId)
                .filter(java.util.Objects::nonNull).findFirst().map(id -> id.length() > 8 ? id.substring(0, 8) : id).orElse("alert") + ")");
        }
        r.setFirstAlertDate(first);
        r.setLastAlertDate(last);
        r.setEvidenceNote(truncate(pairs.size() + " fund-house alert" + (pairs.size() == 1 ? "" : "s") + " matched " + pairs.size()
            + " debit" + (pairs.size() == 1 ? "" : "s") + " of ₹" + money(r.getAmount()) + " (alert dates: " + String.join(", ", parts) + ")", 990));
        r.setUpdatedAt(LocalDateTime.now());
    }

    static String ruleLabel(SipMandateRule r) { return "#" + (r.getId() == null ? "new" : r.getId()); }

    // --- writing what the analysis found --------------------------------------------------------

    /** The marker written into the note of an estimated purchase, so a withdrawn rule can take exactly those back. */
    public static String purchaseMarker(Attribution a) {
        return a.kind() == Kind.INFERRED && a.rule() != null
            ? "[" + ATTRIBUTION_MARK + (a.rule().getId() == null ? "new" : a.rule().getId()) + "]" : "[" + ALERT_MATCH_MARK + "]";
    }

    /** Records that a debit was attributed to a scheme (booked, or already in the statement the holding came from). */
    @Transactional
    public void settleAttributed(Attribution a, String detail) {
        String why = purchaseMarker(a).replace("[", "(").replace("]", ")") + " " + a.note() + " — " + detail;
        for (EmailFinancialEvent e : all(a)) {
            e.setState(EventState.IMPORTED);
            e.setReason(truncate(MfFlowRepairService.INVESTMENT_MONEY_PREFIX + " — attributed to " + a.fund().name() + ": " + why, 990));
            e.setLastSeenAt(LocalDateTime.now());
            events.save(e);
        }
    }

    private static List<EmailFinancialEvent> all(Attribution a) {
        List<EmailFinancialEvent> l = new ArrayList<>();
        l.add(a.debit());
        l.addAll(a.mirrors());
        return l;
    }

    /**
     * Brings the stored picture of the unverified debits in line with the analysis: every unverified debit is labelled and
     * counted as invested cash, one parser gap and one review item stand for each mandate's debits together, and a mandate
     * whose debits are all attributed has its gap closed.
     */
    @Transactional
    public void syncUnverified(Long uid, Analysis analysis) {
        Map<String, List<Attribution>> byMandate = new LinkedHashMap<>();
        for (Attribution a : analysis.unverified()) byMandate.computeIfAbsent(a.mandateKey(), k -> new ArrayList<>()).add(a);
        for (Map.Entry<String, List<Attribution>> m : byMandate.entrySet()) {
            List<Attribution> list = m.getValue();
            for (Attribution a : list) {
                String label = label(a.debit());
                for (EmailFinancialEvent e : all(a)) {
                    String reason = label + UNVERIFIED_MARK + " — " + a.note() + ". Counted as cash invested and in transit, not toward any fund's units; "
                        + "it resolves itself when a statement or allotment names the scheme.";
                    if (e.getState() == EventState.RESOLVED && reason.equals(e.getReason())) continue;
                    e.setState(EventState.RESOLVED);
                    e.setReason(truncate(reason, 990));
                    e.setLastSeenAt(LocalDateTime.now());
                    events.save(e);
                }
            }
            openGap(uid, m.getKey(), list);
        }
        closeGapsWithoutDebits(uid, byMandate.keySet());
    }

    private static String label(EmailFinancialEvent debit) {
        String m = debit.getMerchant() == null ? "Fund house" : debit.getMerchant().trim().split("\\s+")[0].toUpperCase(Locale.ROOT);
        return m;
    }

    private void openGap(Long uid, String mandateKey, List<Attribution> list) {
        String messageId = GAP_MESSAGE_PREFIX + Integer.toHexString((uid + "|" + mandateKey).hashCode());
        BigDecimal total = list.stream().map(a -> a.debit().getAmount()).reduce(BigDecimal.ZERO, BigDecimal::add);
        LocalDate latest = list.stream().map(a -> a.debit().getEventDate()).max(Comparator.naturalOrder()).orElse(null);
        String reason = label(list.get(0).debit()) + UNVERIFIED_MARK + ": " + list.size() + " debit" + (list.size() == 1 ? "" : "s")
            + " (₹" + total.stripTrailingZeros().toPlainString() + " in all) from bank account ending " + list.get(0).mandateKey().split("\\|")[0]
            + " went to the fund house with no scheme named. They are counted as invested cash in transit and close by themselves when a CAS or allotment names the scheme.";
        EmailReviewItem item = reviewItems.findByUserIdAndGmailMessageIdAndItemIndex(uid, messageId, 0).orElse(null);
        if (item == null) {
            item = EmailReviewItem.builder().userId(uid).gmailMessageId(messageId).itemIndex(0)
                .sender(label(list.get(0).debit()) + " mandate").subject("SIP debits whose scheme is unverified").proposedType("MF_SIP")
                .counterparty(list.get(0).debit().getMerchant()).status(ReviewStatus.PENDING).build();
        } else if (item.getStatus() != ReviewStatus.PENDING) {
            item.setStatus(ReviewStatus.PENDING);
            item.setResolvedAt(null);
            item.setResolutionNote(null);
        }
        item.setReviewReason(truncate(reason, 490));
        item.setAmount(total);
        item.setTransactionDate(latest);
        item.setEvidence(truncate(list.stream().map(a -> a.debit().getEventDate() + " ₹" + a.debit().getAmount().stripTrailingZeros().toPlainString())
            .reduce((x, y) -> x + "; " + y).orElse(""), 2000));
        item = reviewItems.save(item);
        if (parserGaps != null) parserGaps.recordMandateGap(uid, mandateKey, list.size(), item.getId(), reason);
    }

    private void closeGapsWithoutDebits(Long uid, Set<String> stillUnverified) {
        for (EmailReviewItem item : reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(uid, ReviewStatus.PENDING)) {
            if (item.getGmailMessageId() == null || !item.getGmailMessageId().startsWith(GAP_MESSAGE_PREFIX)) continue;
            boolean open = stillUnverified.stream().anyMatch(k ->
                item.getGmailMessageId().equals(GAP_MESSAGE_PREFIX + Integer.toHexString((uid + "|" + k).hashCode())));
            if (open) continue;
            item.setStatus(ReviewStatus.REJECTED);
            item.setResolvedAt(LocalDateTime.now());
            item.setResolutionNote("Auto-ignored: every debit under this mandate is now attributed to a scheme by an alert or statement.");
            reviewItems.save(item);
            if (parserGaps != null) parserGaps.resolveMandateGap(uid, item.getId());
        }
    }

    // --- forgetting a rule -----------------------------------------------------------------------

    public List<SipMandateRule> list(Long uid) { return rules.findByUserIdOrderByUpdatedAtDesc(uid); }

    /**
     * Forgets or restores a rule. Forgetting takes back the purchases it estimated and returns the debits it attributed to
     * the unattributed state, so the next pass treats them as unverified; restoring lets the next pass attribute them again.
     */
    @Transactional
    public boolean setStatus(Long uid, Long ruleId, LearningStatus status) {
        Optional<SipMandateRule> found = rules.findById(ruleId).filter(r -> uid.equals(r.getUserId()));
        if (found.isEmpty()) return false;
        SipMandateRule r = found.get();
        r.setStatus(status);
        r.setUpdatedAt(LocalDateTime.now());
        r.setRevokedAt(status == LearningStatus.REVOKED ? LocalDateTime.now() : null);
        rules.save(r);
        if (status == LearningStatus.REVOKED) undo(uid, r);
        return true;
    }

    private void undo(Long uid, SipMandateRule r) {
        String marker = "[" + ATTRIBUTION_MARK + r.getId() + "]";
        int removed = 0;
        for (var portfolio : portfolioRepository.findByUserIdOrderByIdAsc(uid)) {
            for (Holding h : holdingRepository.findByPortfolioId(portfolio.getId())) {
                if (h.getSymbol() == null || !h.getSymbol().endsWith(".MF")) continue;
                removed += portfolioService.removeNotedPurchases(portfolio.getId(), h.getId(), uid, marker);
            }
        }
        int reset = 0;
        String mark = "(" + ATTRIBUTION_MARK + r.getId() + ")";
        for (EmailFinancialEvent e : events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(uid, "BANK/DEBIT")) {
            if (e.getReason() == null || !e.getReason().contains(mark)) continue;
            e.setState(EventState.RESOLVED);
            e.setReason(MfFlowRepairService.INVESTMENT_MONEY_PREFIX + " — its scheme attribution was withdrawn when the mandate rule was forgotten.");
            e.setLastSeenAt(LocalDateTime.now());
            events.save(e);
            reset++;
        }
        log.info("Mandate rule {} forgotten for user {}: {} estimated purchases removed, {} debits returned to unattributed", r.getId(), uid, removed, reset);
    }

    // --- small helpers ---------------------------------------------------------------------------

    private static boolean houseMatches(String payeeKey, String instrument) {
        if (instrument == null) return false;
        String first = instrument.trim().split("\\s+")[0].toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return !first.isEmpty() && payeeKey.startsWith(first);
    }

    private static BigDecimal money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    private static String tail(String folio) {
        String f = folio == null ? "" : folio.replaceAll("[^0-9A-Za-z]", "");
        return f.length() > 4 ? f.substring(f.length() - 4) : f;
    }

    private static String truncate(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
}
