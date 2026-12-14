package com.marketai.gmail.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.mf.service.MfRedemptionPricing;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.service.PortfolioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Repairs mutual fund movements that the bank saw but the portfolio never booked: redemption
 * proceeds credited with no matching sale, and SIP debits with no purchase. Never automatic.
 *
 * <p>{@link #dryRun} reads only — it lists every row it would write and the portfolio's mutual
 * fund totals before and after, and writes nothing. {@link #apply} writes the same rows in one
 * transaction, and only when {@code app.mf.repair.allow-apply} is switched on. Both run one planner,
 * so the dry run is the apply.
 *
 * <p>Every booking is idempotent: a movement already on the ledger (the same fund, within a few days,
 * the same units or rupees) is reported as already booked and left alone, so a second apply writes
 * nothing. Estimates are labelled as such on the transaction, and a real allotment later supersedes
 * them through the ordinary duplicate rules.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfFlowRepairService {

    /**
     * @param sipFrom  earliest debit date to book, or null for all
     * @param skipSips plan without the mandate debits, to show what the portfolio is worth without them
     * @param sipsOnly leave redemptions, allotments and own-folio rows alone: only SIP and mandate debits are planned
     */
    public record Options(LocalDate sipFrom, boolean skipSips, boolean sipsOnly) {
        public Options(LocalDate sipFrom, boolean skipSips) { this(sipFrom, skipSips, false); }
        public static Options none() { return new Options(null, false, false); }
        public static Options from(LocalDate sipFrom) { return new Options(sipFrom, false, false); }
    }

    public record Action(String kind, String status, Long eventId, Long reviewItemId, LocalDate date, String fund, String symbol,
                         BigDecimal amount, BigDecimal nav, BigDecimal units, BigDecimal price, String note) { }

    public record FundTotals(String symbol, String name, BigDecimal unitsBefore, BigDecimal unitsAfter,
                             BigDecimal valueBefore, BigDecimal valueAfter) { }

    /**
     * @param mfValueAfterWithoutSips the same plan with no mandate debits booked (dry run only), so the two figures can be read side by side
     * @param attributedOnly          debits attributed to a scheme whose units were already inside the CAS summary, so none were added
     * @param unverifiedDebits        mandate debits no document ties to a scheme: invested cash in transit, booked to no fund
     */
    public record Report(boolean dryRun, List<Action> actions, List<FundTotals> funds, BigDecimal mfValueBefore,
                         BigDecimal mfValueAfter, int toBook, int alreadyBooked, int notBooked, BigDecimal mfValueAfterWithoutSips,
                         int attributedOnly, int unverifiedDebits, BigDecimal unverifiedAmount) { }

    /** Units a dry run would add or take, by holding and date, so later sizing sees what earlier rows would have booked. */
    private static final class Sim {
        private final Map<Long, List<Object[]>> moves = new LinkedHashMap<>();

        void add(Long holdingId, LocalDate date, BigDecimal units) {
            moves.computeIfAbsent(holdingId, k -> new ArrayList<>()).add(new Object[] {date, units});
        }

        BigDecimal net(Long holdingId, LocalDate upTo) {
            BigDecimal n = BigDecimal.ZERO;
            for (Object[] m : moves.getOrDefault(holdingId, List.of())) {
                if (!((LocalDate) m[0]).isAfter(upTo)) n = n.add((BigDecimal) m[1]);
            }
            return n;
        }
    }

    private static final Pattern FUND_HOUSE_DEBIT = Pattern.compile("(?i)mutual\\s*fund|\\bamc\\b");
    private static final int DUPLICATE_WINDOW_DAYS = 3;

    private final EmailFinancialEventRepository events;
    private final EmailReviewItemRepository reviewItems;
    private final HeldFundResolver heldFunds;
    private final MfRedemptionRequests requests;
    private final MfNavHistoryService navHistory;
    private final MfSchemeLinkService schemeLinks;
    private final PortfolioService portfolioService;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final com.marketai.mf.service.ConfirmedFolios confirmedFolios;
    private final com.marketai.income.repository.IncomeRepository incomes;
    private final SipMandateService mandates;
    private final ExcludedAccounts excluded;
    private final ObjectMapper mapper = new ObjectMapper();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DuplicateEventReplayService duplicateReplay;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.portfolio.repository.TransactionRepository transactionRepository;

    @Value("${app.mf.repair.allow-apply:false}")
    private boolean allowApply;
    @Value("${app.mf.redemption-overshoot-tolerance:0.10}")
    private BigDecimal overshoot = MfRedemptionPricing.DEFAULT_OVERSHOOT;

    @Transactional(readOnly = true)
    public Report dryRun(User user, Options options) {
        return run(user, options == null ? Options.none() : options, false);
    }

    @Transactional
    public Report apply(User user, Options options) {
        if (!allowApply) {
            throw new IllegalStateException("The mutual fund repair writes only when app.mf.repair.allow-apply=true. "
                + "Run the dry run, read it, then switch it on deliberately.");
        }
        Report report = run(user, options == null ? Options.none() : options, true);
        reconcileWholeHoldingRedemptionsForUser(user);
        return report;
    }

    /**
     * The normal importer / startup path: learns mandates from the alerts now stored, books attributed
     * mandate debits (dated on or after {@code since}, or all post-CAS-summary debits when {@code since}
     * is null), recomputes any whole-holding MF redemption whose pre-redemption SIPs were just added,
     * and keeps the unverified debits' one gap and review item current. Redemptions, allotments and
     * own-folio rows are never touched here, and {@code allow-apply} is not required.
     */
    @Transactional
    public Report bookRecentMandateDebits(User user, LocalDate since) {
        Report report = plan(user, new Options(since, false, true), true);
        reconcileWholeHoldingRedemptionsForUser(user);
        return report;
    }

    private void reconcileWholeHoldingRedemptionsForUser(User user) {
        if (user == null || user.getId() == null) return;
        for (com.marketai.portfolio.entity.Portfolio p : portfolioRepository.findByUserIdOrderByIdAsc(user.getId())) {
            for (Holding h : holdingRepository.findByPortfolioId(p.getId())) {
                if (h.getSymbol() != null && h.getSymbol().toUpperCase().endsWith(".MF")) {
                    portfolioService.reconcileWholeHoldingRedemptions(h.getId());
                }
            }
        }
    }

    /** True only when an actual BUY transaction for roughly {@code amount} exists on the holding near {@code date}. */
    private boolean hasPurchaseNear(Long holdingId, LocalDate date, BigDecimal amount) {
        if (holdingId == null || date == null || amount == null || amount.signum() <= 0) return false;
        if (transactionRepository == null) return true;
        BigDecimal tol = amount.multiply(new BigDecimal("0.02")).max(new BigDecimal("5.00"));
        for (com.marketai.portfolio.entity.Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId)) {
            if (!t.addsUnits() || t.getTransactionDate() == null || t.getQuantity() == null || t.getPrice() == null) continue;
            if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(t.getTransactionDate(), date)) > 5) continue;
            BigDecimal value = t.getQuantity().multiply(t.getPrice());
            if (value.subtract(amount).abs().compareTo(tol) <= 0) return true;
        }
        return false;
    }

    private Report run(User user, Options options, boolean write) {
        Report main = plan(user, options, write);
        if (write || options.skipSips()) return main;
        Report without = plan(user, new Options(options.sipFrom(), true, false), false);
        return new Report(main.dryRun(), main.actions(), main.funds(), main.mfValueBefore(), main.mfValueAfter(), main.toBook(),
            main.alreadyBooked(), main.notBooked(), without.mfValueAfter(), main.attributedOnly(), main.unverifiedDebits(),
            main.unverifiedAmount());
    }

    private Report plan(User user, Options options, boolean write) {
        Long uid = user.getId();
        List<Action> actions = new ArrayList<>();
        Map<Long, BigDecimal> unitsDelta = new LinkedHashMap<>();
        Sim sim = new Sim();
        ExcludedAccounts.Scope scope = excluded.scope(uid);
        Set<Long> consumedRequests = new HashSet<>();

        // Purchases first: a redemption of "all units" must see the units the SIP debits before it bought.
        if (!options.skipSips()) actions.addAll(sipDebits(uid, options, write, unitsDelta, sim, scope));
        List<EmailFinancialEvent> credits = options.sipsOnly() ? List.of()
            : new ArrayList<>(events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(uid, "MF/REDEMPTION"));
        credits = new ArrayList<>(credits);
        credits.sort(Comparator.comparing(EmailFinancialEvent::getEventDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EmailFinancialEvent::getId));
        for (EmailFinancialEvent e : credits) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0) continue;
            if (e.getState() == EventState.IMPORTED || e.getState() == EventState.DUPLICATE_OF_EXISTING) continue;
            actions.add(redemption(uid, e, write, unitsDelta, sim, scope, consumedRequests));
        }
        if (!options.sipsOnly()) {
            if (duplicateReplay != null) {
                actions.addAll(duplicateReplay.planOrApply(uid, write, unitsDelta));
            }
            actions.addAll(allotmentItems(uid, write, unitsDelta));
            actions.addAll(ownFolioRedemptions(uid, write, scope));
            actions.addAll(awaitingRequests(uid, scope, consumedRequests));
        }

        actions.sort(Comparator.comparing(Action::date, Comparator.nullsLast(Comparator.naturalOrder())));
        int toBook = (int) actions.stream().filter(a -> "BOOK".equals(a.status())).count();
        int already = (int) actions.stream().filter(a -> "ALREADY_BOOKED".equals(a.status())).count();
        int attributedOnly = (int) actions.stream().filter(a -> "ATTRIBUTED_ONLY".equals(a.status())).count();
        List<Action> unverified = actions.stream().filter(a -> "UNVERIFIED".equals(a.status())).toList();
        BigDecimal unverifiedAmount = unverified.stream().map(Action::amount).filter(java.util.Objects::nonNull)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        int notBooked = actions.size() - toBook - already - attributedOnly - unverified.size();
        Report r = totals(uid, actions, unitsDelta, !write, toBook, already, notBooked);
        return new Report(r.dryRun(), r.actions(), r.funds(), r.mfValueBefore(), r.mfValueAfter(), r.toBook(), r.alreadyBooked(),
            r.notBooked(), null, attributedOnly, unverified.size(), unverifiedAmount);
    }

    /** Requests for "all units" or a stated quantity whose proceeds have not been credited: nothing is invented for them. */
    private List<Action> awaitingRequests(Long uid, ExcludedAccounts.Scope scope, Set<Long> consumed) {
        List<Action> out = new ArrayList<>();
        for (EmailFinancialEvent e : requests.openRequests(uid)) {
            if (consumed.contains(e.getId()) || scope.covers(e)) continue;
            String all = MfRedemptionRequests.impliesAllUnits(e) ? "All units" : "Units";
            out.add(new Action("REDEMPTION_REQUEST", "AWAITING_PROCEEDS", e.getId(), itemId(uid, e), e.getEventDate(), e.getInstrument(), null,
                null, null, null, null, all + " of this scheme in folio ending " + tail(e.getAccount()) + " were requested on " + e.getEventDate()
                    + "; no amount, units or proceeds are stated yet. It is booked, sized from the credit, when the proceeds reach your bank."));
        }
        return out;
    }

    // --- redemption proceeds ------------------------------------------------------------------

    private static final Pattern DEBIT_WORDING = Pattern.compile("(?i)\\bdebited\\b");
    private static final Pattern CREDIT_WORDING = Pattern.compile("(?i)\\bcredited\\b|\\bcredit\\b|\\bredemption\\b|\\bproceeds\\b");

    private Action redemption(Long uid, EmailFinancialEvent e, boolean write, Map<Long, BigDecimal> unitsDelta, Sim sim,
                              ExcludedAccounts.Scope scope, Set<Long> consumedRequests) {
        String fund = e.getInstrument();
        if (scope.covers(e)) {
            return skipped("REDEMPTION", e, fund, null, "From an account you excluded (another person's), so it is never booked here.");
        }
        String text = e.getEvidence() == null ? "" : e.getEvidence();
        if (DEBIT_WORDING.matcher(text).find() && !CREDIT_WORDING.matcher(text).find()) {
            return skipped("REDEMPTION", e, fund, null, "This describes money leaving a bank account (a debit), not redemption proceeds arriving.");
        }
        Optional<HeldFundResolver.Held> held = heldFunds.find(uid, fund, null, null);
        if (held.isEmpty()) {
            return skipped("REDEMPTION", e, fund, null, "No fund you hold matches '" + fund + "', so there is no position to reduce.");
        }
        Holding h = held.get().holding();
        Optional<EmailFinancialEvent> request = requests.findOpenRequest(uid, h.getId(), e.getEventDate());
        LocalDate date = request.map(EmailFinancialEvent::getEventDate).orElse(e.getEventDate());
        request.ifPresent(r -> consumedRequests.add(r.getId()));
        boolean allUnits = request.map(MfRedemptionRequests::impliesAllUnits).orElse(false);
        Optional<MfNavHistory> nav = nav(h, date, write);
        if (nav.isEmpty()) {
            return skipped("REDEMPTION", e, fund, h.getSymbol(), "No published NAV for " + date + " is stored yet; retried when it is.");
        }
        BigDecimal heldOnDay = portfolioService.unitsHeldOn(h.getId(), date).add(write ? BigDecimal.ZERO : sim.net(h.getId(), date));
        MfRedemptionPricing.Priced sized = MfRedemptionPricing.price(e.getAmount(), nav.get().getNav(), heldOnDay, overshoot, allUnits);
        if (sized.kind() == MfRedemptionPricing.Kind.EXCEEDS_HOLDING) {
            return skipped("REDEMPTION", e, fund, h.getSymbol(), "₹" + plain(e.getAmount()) + " at the NAV of " + nav.get().getDate()
                + " is " + plain(sized.impliedUnits()) + " units, more than the " + plain(heldOnDay) + " held that day — a purchase is missing.");
        }
        if (portfolioService.isDuplicateFundRedemption(held.get().portfolio().getId(), h.getSymbol(), date, sized.units(), sized.price())) {
            return new Action("REDEMPTION", "ALREADY_BOOKED", e.getId(), itemId(uid, e), date, h.getName(), h.getSymbol(), e.getAmount(),
                nav.get().getNav(), sized.units(), sized.price(), "A sale of about these units is already on the ledger.");
        }
        String note = "Units estimated as the ₹" + plain(e.getAmount()) + " credited ÷ the AMFI NAV of " + nav.get().getDate()
            + " (₹" + plain(nav.get().getNav()) + ")" + (sized.kind() == MfRedemptionPricing.Kind.FULL ? (allUnits ? ", the whole holding, as the request asked for all units" : ", read as the whole holding being redeemed") : "")
            + (request.isPresent() ? "; redemption requested on " + date + " (event " + request.get().getId() + ")" : "") + ".";
        Action action = new Action("REDEMPTION", "BOOK", e.getId(), itemId(uid, e), date, h.getName(), h.getSymbol(), e.getAmount(),
            nav.get().getNav(), sized.units(), sized.price(), note);
        unitsDelta.merge(h.getId(), sized.units().negate(), BigDecimal::add);
        sim.add(h.getId(), date, sized.units().negate());
        if (write) {
            portfolioService.sellHolding(held.get().portfolio().getId(), h.getId(), uid, sized.units(), sized.price(), date,
                provenance(e), BigDecimal.ZERO, "REDEMPTION", null, null, note);
            requests.completeFor(uid, h.getId(), date, sized.units(), e.getAmount(), "the bank credit narrated as a redemption");
            settle(uid, e, "Booked as an MF redemption (a transfer from the fund to your bank, not income): " + plain(sized.units())
                + " units on " + date + ". " + note);
        }
        return action;
    }

    // --- SIP debits ----------------------------------------------------------------------------

    static final String INVESTMENT_MONEY_PREFIX = "Money paid to or received from a broker or fund house";

    private List<Action> sipDebits(Long uid, Options options, boolean write, Map<Long, BigDecimal> unitsDelta, Sim sim,
                                   ExcludedAccounts.Scope scope) {
        List<Action> out = new ArrayList<>();
        SipMandateService.Analysis analysis = write ? mandates.learn(uid) : mandates.plan(uid);
        Set<Long> handled = new HashSet<>();
        for (SipMandateService.Attribution a : analysis.attributions()) {
            handled.add(a.debit().getId());
            a.mirrors().forEach(m -> handled.add(m.getId()));
            if (options.sipFrom() != null && a.debit().getEventDate().isBefore(options.sipFrom())) continue;
            out.add(mandateDebit(uid, a, write, unitsDelta, sim));
        }
        if (write) mandates.syncUnverified(uid, analysis);

        List<EmailFinancialEvent> debits = new ArrayList<>();
        for (EmailFinancialEvent e : events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(uid, "BANK/DEBIT")) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0 || e.getEventDate() == null || handled.contains(e.getId())) continue;
            if (e.getState() != EventState.RESOLVED || e.getReason() == null
                    || !e.getReason().startsWith(INVESTMENT_MONEY_PREFIX) || scope.covers(e)) continue;
            String text = ((e.getMerchant() == null ? "" : e.getMerchant()) + " " + (e.getEvidence() == null ? "" : e.getEvidence()));
            if (!FUND_HOUSE_DEBIT.matcher(text).find() && heldFunds.find(uid, e.getMerchant(), null, null).isEmpty()) continue;
            debits.add(e);
        }
        // The alert email and the statement line of one debit are two events of one payment.
        Map<String, EmailFinancialEvent> byPayment = new LinkedHashMap<>();
        for (EmailFinancialEvent e : debits) {
            String key = e.getEventDate() + "|" + e.getAmount().stripTrailingZeros().toPlainString() + "|" + bankOf(e);
            EmailFinancialEvent kept = byPayment.get(key);
            if (kept == null || (kept.getAccount() == null && e.getAccount() != null)) byPayment.put(key, e);
        }
        for (EmailFinancialEvent e : byPayment.values()) {
            if (options.sipFrom() != null && e.getEventDate().isBefore(options.sipFrom())) continue;
            out.add(namedSipDebit(uid, e, write, unitsDelta, sim));
        }
        return out;
    }

    /** A mandate debit, by what the analysis could prove about the scheme it fed. */
    private Action mandateDebit(Long uid, SipMandateService.Attribution a, boolean write, Map<Long, BigDecimal> unitsDelta, Sim sim) {
        EmailFinancialEvent e = a.debit();
        String house = e.getMerchant() == null ? "Fund house" : e.getMerchant().trim().split("\\s+")[0].toUpperCase();
        if (a.kind() == SipMandateService.Kind.UNVERIFIED) {
            return new Action("SIP_DEBIT", "UNVERIFIED", e.getId(), null, e.getEventDate(), house + SipMandateService.UNVERIFIED_MARK, null,
                e.getAmount(), null, null, null, "Booked to no fund: " + a.note() + ". Counted as invested cash in transit; "
                    + "it is attributed when an alert, allotment or statement names the scheme.");
        }
        SipMandateService.Fund fund = a.fund();
        String how = a.kind() == SipMandateService.Kind.INFERRED ? "Inferred from the mandate, not from this debit's own alert (revocable)" : "Verified";
        if (fund.held() == null) {
            return skipped("SIP_DEBIT", e, fund.name(), null, how + " as " + fund.name() + ", but you hold no such fund, so nothing is booked.");
        }
        Holding h = fund.held().holding();
        // Only treat a debit as covered when a real BUY transaction actually exists on the ledger
        // near that date and amount — never solely because an alert event was marked imported/duplicate.
        boolean actuallyCovered = a.covered() && hasPurchaseNear(h.getId(), e.getEventDate(), e.getAmount());
        if (actuallyCovered) {
            if (write) mandates.settleAttributed(a, "its purchase is already imported from the fund house's own confirmation");
            return new Action("SIP_DEBIT", "ALREADY_BOOKED", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
                null, null, null, "The fund house's confirmation of this purchase is already imported; no units are estimated from the debit.");
        }
        Optional<LocalDate> summary = portfolioService.summaryDate(h.getId());
        if (summary.isPresent() && !e.getEventDate().isAfter(summary.get())) {
            if (write) mandates.settleAttributed(a, "dated on or before the CAS summary of " + summary.get() + ", whose units already include it; none added");
            return new Action("SIP_DEBIT", "ATTRIBUTED_ONLY", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
                null, null, null, how + " as " + h.getName() + " (" + a.note() + "). Dated on or before the CAS summary of " + summary.get()
                    + ", whose units already include it, so no units are added.");
        }
        Optional<MfNavHistory> nav = nav(h, e.getEventDate(), write);
        if (nav.isEmpty()) {
            return skipped("SIP_DEBIT", e, h.getName(), h.getSymbol(), "No published NAV for " + e.getEventDate() + " is stored yet; retried when it is.");
        }
        BigDecimal units = e.getAmount().divide(nav.get().getNav(), 4, RoundingMode.HALF_UP);
        if (portfolioService.isDuplicateFundPurchase(fund.held().portfolio().getId(), h.getSymbol(), e.getEventDate(), units, nav.get().getNav())) {
            if (write) mandates.settleAttributed(a, "a purchase of about these units is already on the ledger");
            return new Action("SIP_DEBIT", "ALREADY_BOOKED", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
                nav.get().getNav(), units, nav.get().getNav(), "A purchase of about these units is already on the ledger.");
        }
        String note = "Units estimated from the ₹" + plain(e.getAmount()) + " SIP debit ÷ the AMFI NAV of " + nav.get().getDate()
            + " (₹" + plain(nav.get().getNav()) + "), attributed to " + h.getName() + ": " + a.note() + " " + SipMandateService.purchaseMarker(a)
            + ". A later allotment or statement supersedes this estimate.";
        Action action = new Action("SIP_DEBIT", "BOOK", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
            nav.get().getNav(), units, nav.get().getNav(), how + ": " + a.note());
        unitsDelta.merge(h.getId(), units, BigDecimal::add);
        sim.add(h.getId(), e.getEventDate(), units);
        if (write) {
            addPurchase(uid, fund.held(), e.getEventDate(), units, nav.get().getNav(), note, provenance(e));
            mandates.settleAttributed(a, "purchase booked: " + plain(units) + " units on " + e.getEventDate());
            for (EmailFinancialEvent alert : a.evidence()) {
                if (alert.getState().unresolved()) settle(uid, alert, SipMandateService.MATCHED_ALERT_PREFIX + plain(e.getAmount()) + " bank debit of "
                    + e.getEventDate() + "; the purchase is booked from that debit ÷ NAV (" + plain(units) + " units).");
            }
        }
        return action;
    }

    /** A debit that names its own scheme and plan (rare: most name only the fund house). */
    private Action namedSipDebit(Long uid, EmailFinancialEvent e, boolean write, Map<Long, BigDecimal> unitsDelta, Sim sim) {
        String merchant = e.getMerchant();
        Optional<HeldFundResolver.Held> held = heldFunds.find(uid, merchant, null, null);
        if (held.isPresent() && !schemeLinks.statesPlan(merchant)) {
            return skipped("SIP_DEBIT", e, merchant, held.get().holding().getSymbol(), "The debit names '" + merchant
                + "' but not its plan, and Direct and Regular plans are separate schemes — not attributed.");
        }
        if (held.isEmpty()) {
            return skipped("SIP_DEBIT", e, merchant, null, "The debit names no scheme and no mandate rule or alert covers it, so it is not attributed.");
        }
        Optional<EmailFinancialEvent> confirmed = confirmationFor(uid, e, held.get().holding());
        if (confirmed.isPresent()) {
            return skipped("SIP_DEBIT", e, merchant, held.get().holding().getSymbol(),
                "Covered by the purchase confirmation of event " + confirmed.get().getId() + ".");
        }
        Holding h = held.get().holding();
        Optional<MfNavHistory> nav = nav(h, e.getEventDate(), write);
        if (nav.isEmpty()) {
            return skipped("SIP_DEBIT", e, merchant, h.getSymbol(), "No published NAV for " + e.getEventDate() + " is stored yet; retried when it is.");
        }
        BigDecimal units = e.getAmount().divide(nav.get().getNav(), 4, RoundingMode.HALF_UP);
        if (portfolioService.isDuplicateFundPurchase(held.get().portfolio().getId(), h.getSymbol(), e.getEventDate(), units, nav.get().getNav())) {
            return new Action("SIP_DEBIT", "ALREADY_BOOKED", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
                nav.get().getNav(), units, nav.get().getNav(), "A purchase of about these units is already on the ledger.");
        }
        String note = "Units estimated from the ₹" + plain(e.getAmount()) + " SIP debit ÷ the AMFI NAV of " + nav.get().getDate()
            + " (₹" + plain(nav.get().getNav()) + "); the allotment statement confirms them.";
        Action action = new Action("SIP_DEBIT", "BOOK", e.getId(), null, e.getEventDate(), h.getName(), h.getSymbol(), e.getAmount(),
            nav.get().getNav(), units, nav.get().getNav(), note);
        unitsDelta.merge(h.getId(), units, BigDecimal::add);
        sim.add(h.getId(), e.getEventDate(), units);
        if (write) {
            addPurchase(uid, held.get(), e.getEventDate(), units, nav.get().getNav(), note, provenance(e));
            settle(uid, e, "Purchase booked from the SIP debit: " + plain(units) + " units on " + e.getEventDate() + ". " + note);
        }
        return action;
    }

    /** A purchase the fund house confirmed and the importer booked; an alert still waiting for review does not count as one. */
    private Optional<EmailFinancialEvent> confirmationFor(Long uid, EmailFinancialEvent debit, Holding feeds) {
        for (String type : List.of("MF/SIP", "MF/PURCHASE")) {
            for (EmailFinancialEvent c : events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(
                    uid, type, debit.getEventDate().minusDays(DUPLICATE_WINDOW_DAYS), debit.getEventDate().plusDays(DUPLICATE_WINDOW_DAYS))) {
                if (c.getState() != EventState.IMPORTED && c.getState() != EventState.DUPLICATE_OF_EXISTING) continue;
                if (c.getAmount() == null || c.getAmount().subtract(debit.getAmount()).abs()
                        .compareTo(debit.getAmount().multiply(new BigDecimal("0.01"))) > 0) continue;
                if (c.getInstrument() != null && !c.getInstrument().isBlank()) {
                    Optional<HeldFundResolver.Held> other = heldFunds.find(uid, c.getInstrument(), null, null);
                    if (other.isEmpty() || !other.get().holding().getId().equals(feeds.getId())) continue;
                }
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }

    // --- allotments stated in full, parked in the queue ----------------------------------------

    private List<Action> allotmentItems(Long uid, boolean write, Map<Long, BigDecimal> unitsDelta) {
        List<Action> out = new ArrayList<>();
        for (EmailReviewItem item : reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(uid, ReviewStatus.PENDING)) {
            JsonNode f = fields(item);
            if (f == null || !"MF".equalsIgnoreCase(f.path("instrument_type").asText(""))) continue;
            String type = f.path("transaction_type").asText("");
            if (!List.of("SIP", "PURCHASE").contains(type.toUpperCase())) continue;
            BigDecimal units = decimal(f, "units");
            BigDecimal nav = decimal(f, "nav");
            LocalDate date = date(f.path("transaction_date").asText(null));
            String scheme = f.path("scheme_name").asText(null);
            if (units == null || nav == null || date == null || scheme == null || units.signum() <= 0 || nav.signum() <= 0) continue;
            Optional<HeldFundResolver.Held> held = heldFunds.find(uid, scheme, f.path("folio_number").asText(null),
                f.path("isin").asText(null), nav);
            if (held.isEmpty()) {
                out.add(new Action("ALLOTMENT", "NOT_BOOKED", null, item.getId(), date, scheme, null, decimal(f, "amount_inr"), nav, units, nav,
                    "No fund you hold matches '" + scheme + "'."));
                continue;
            }
            Holding h = held.get().holding();
            if (portfolioService.isDuplicateFundPurchase(held.get().portfolio().getId(), h.getSymbol(), date, units, nav)) {
                out.add(new Action("ALLOTMENT", "ALREADY_BOOKED", null, item.getId(), date, h.getName(), h.getSymbol(), decimal(f, "amount_inr"),
                    nav, units, nav, "A purchase of these units is already on the ledger."));
                continue;
            }
            String note = "Allotment of " + plain(units) + " units at NAV ₹" + plain(nav) + " as stated in the fund house's email.";
            out.add(new Action("ALLOTMENT", "BOOK", null, item.getId(), date, h.getName(), h.getSymbol(), decimal(f, "amount_inr"), nav, units, nav, note));
            unitsDelta.merge(h.getId(), units, BigDecimal::add);
            if (write) {
                addPurchase(uid, held.get(), date, units, nav, note, Provenance.builder().sourceEmailId(item.getGmailMessageId())
                    .sourceFingerprint(fingerprint("item:" + item.getId())).extractionMethod(Provenance.EMAIL_LLM).build());
                item.setStatus(ReviewStatus.ACCEPTED);
                item.setResolvedAt(LocalDateTime.now());
                item.setResolutionNote(truncate("Booked by the MF repair: " + note, 480));
                reviewItems.save(item);
            }
        }
        return out;
    }

    // --- redemptions from a folio the user confirmed is theirs ------------------------------------

    private static final Pattern BANK_TRANSFER = Pattern.compile("(?i)\\b(neft|rtgs|imps)\\b");
    private static final BigDecimal PROCEEDS_TOLERANCE = new BigDecimal("0.015");
    private static final int PROCEEDS_WINDOW_DAYS = 7;

    /**
     * A scheduled redemption of stated units from a folio that was never in an imported statement: an assumed
     * opening position for those units, the redemption at the published NAV, and the bank credit that is its
     * proceeds when the amounts reconcile (units × NAV within 1.5%).
     */
    private List<Action> ownFolioRedemptions(Long uid, boolean write, ExcludedAccounts.Scope scope) {
        List<Action> out = new ArrayList<>();
        if (confirmedFolios == null || !confirmedFolios.any()) return out;
        for (EmailReviewItem item : reviewItems.findByUserIdAndStatusOrderByCreatedAtDesc(uid, ReviewStatus.PENDING)) {
            JsonNode f = fields(item);
            if (f == null || !"MF".equalsIgnoreCase(f.path("instrument_type").asText(""))) continue;
            if (!"REDEMPTION".equalsIgnoreCase(f.path("transaction_type").asText(""))) continue;
            if (scope.coversSender(item.getSender())) continue;
            String folio = f.path("folio_number").asText(null);
            if (!confirmedFolios.matches(folio, f.path("scheme_name").asText(null))) continue;
            BigDecimal units = decimal(f, "units");
            LocalDate date = date(f.path("transaction_date").asText(null));
            String scheme = f.path("scheme_name").asText(null);
            if (units == null || units.signum() <= 0 || date == null || scheme == null || decimal(f, "amount_inr") != null) continue;
            out.addAll(ownFolioRedemption(uid, item, f, folio, scheme, units, date, write));
        }
        return out;
    }

    private List<Action> ownFolioRedemption(Long uid, EmailReviewItem item, JsonNode f, String folio, String scheme, BigDecimal units,
                                            LocalDate date, boolean write) {
        String full = EmailLLMParserService.withPlanAndOption(scheme, f.path("plan_type").asText(null), f.path("option_type").asText(null));
        Optional<HeldFundResolver.Held> held = heldFunds.find(uid, full, folio, f.path("isin").asText(null));
        Optional<String> code = held.map(x -> x.holding().getAmfiSchemeCode()).filter(c -> c != null)
            .or(() -> schemeLinks.resolveSameScheme(full));
        if (code.isEmpty()) {
            return List.of(ownFolioAction("OPENING", "NOT_BOOKED", item, date, full, null, units, null, null,
                "'" + scheme + "' is not a scheme AMFI lists under that exact name, and no fund you hold is that scheme — nothing is guessed."));
        }
        Optional<MfNavHistory> nav = write ? navHistory.navApplicableOn(code.get(), date, 5) : navHistory.storedNavApplicableOn(code.get(), date, 5);
        if (nav.isEmpty()) {
            return List.of(ownFolioAction("OPENING", "NOT_BOOKED", item, date, full, null, units, null, null,
                "No published NAV for " + date + " is stored yet; retried when it is."));
        }
        BigDecimal price = nav.get().getNav();
        String isin = held.map(x -> x.holding().getIsin()).filter(i -> i != null).or(() -> schemeLinks.isinOf(code.get())).orElse(null);
        var portfolio = held.map(HeldFundResolver.Held::portfolio)
            .orElseGet(() -> portfolioRepository.findByUserIdOrderByIdAsc(uid).stream().findFirst().orElse(null));
        if (portfolio == null) {
            return List.of(ownFolioAction("OPENING", "NOT_BOOKED", item, date, full, null, units, price, null, "No portfolio to book into."));
        }
        String name = held.map(x -> x.holding().getName()).orElse(full);
        String symbol = held.map(x -> x.holding().getSymbol()).orElseGet(() -> {
            String clean = name.toUpperCase().replaceAll("[^A-Z0-9]", "");
            return portfolioService.resolveFundSymbol(portfolio.getId(), clean.substring(0, Math.min(30, clean.length())) + ".MF", isin);
        });
        String folioTail = PortfolioService.folioTailOf(folio);
        String effectiveSymbol = symbol;
        if (held.isPresent() && !folioTail.isEmpty()) {
            String heldTail = PortfolioService.folioTailOf(held.get().holding().getFolio());
            if (!heldTail.isEmpty() && !heldTail.equalsIgnoreCase(folioTail)) {
                effectiveSymbol = PortfolioService.folioScopedSymbol(symbol, folioTail);
            }
        }
        String why = "folio ending " + tail(folio) + " is confirmed as yours but was not in any imported statement";
        List<Action> out = new ArrayList<>();
        boolean already = portfolioService.isDuplicateFundRedemption(portfolio.getId(), effectiveSymbol, date, units, price)
            || (!effectiveSymbol.equals(symbol) && held.isPresent()
                && portfolioService.isDuplicateFundRedemption(portfolio.getId(), symbol, date, units, price));
        if (already) {
            String bookedSymbol = portfolioService.isDuplicateFundRedemption(portfolio.getId(), effectiveSymbol, date, units, price)
                ? effectiveSymbol : symbol;
            out.add(ownFolioAction("REDEMPTION", "ALREADY_BOOKED", item, date, name, bookedSymbol, units, price, nav.get().getNav(),
                "A sale of these units is already on the ledger."));
            Long holdingId = portfolioService.findHoldingId(portfolio.getId(), bookedSymbol);
            Optional<com.marketai.portfolio.entity.Transaction> lot = holdingId == null ? Optional.empty()
                : portfolioService.assumedOpeningLot(holdingId, folio);
            if (lot.isPresent() && write
                    && portfolioService.linkSaleToAssumedLot(portfolio.getId(), holdingId, uid, lot.get().getId())) {
                out.add(ownFolioAction("LOT_LINK", "BOOK", item, date, name, bookedSymbol, units, price, price,
                    "The sale is tied to the lot assumed for folio ending " + tail(folio) + ", so it consumes those units and not another folio's."));
            }
            return out;
        }
        out.add(ownFolioAction("OPENING", "BOOK", item, date.minusDays(1), name, symbol, units, price, price,
            "Assumed opening of " + plain(units) + " units (acquisition date and cost unknown; cost taken as the NAV): " + why + "."));
        String note = "Redemption of " + plain(units) + " units valued at the AMFI NAV of " + nav.get().getDate() + " (₹" + plain(price)
            + "); the notice states units only.";
        out.add(ownFolioAction("REDEMPTION", "BOOK", item, date, name, symbol, units, price, price, note));

        BigDecimal expected = units.multiply(price).setScale(2, RoundingMode.HALF_UP);
        Optional<EmailFinancialEvent> credit = proceedsCredit(uid, name, date, expected);
        Optional<com.marketai.income.entity.Income> income = credit.flatMap(c -> bookedAsIncome(uid, c));
        if (credit.isEmpty()) {
            out.add(new Action("CREDIT_MATCH", "NOT_BOOKED", null, item.getId(), date, name, symbol, expected, price, units, price,
                "No bank transfer from the fund house within " + PROCEEDS_WINDOW_DAYS + " days is within 1.5% of ₹" + plain(expected)
                    + " (units × NAV); any credit stays an unmatched fund-house credit for the reconciliation check."));
        } else {
            EmailFinancialEvent c = credit.get();
            out.add(new Action("CREDIT_MATCH", "BOOK", c.getId(), item.getId(), c.getEventDate(), name, symbol, c.getAmount(), price, units, price,
                "The ₹" + plain(c.getAmount()) + " credit of " + c.getEventDate() + " reconciles with ₹" + plain(expected) + " (units × NAV)"
                    + income.map(i -> "; income #" + i.getId() + " booked it as income and is removed, since it is these proceeds").orElse("")
                    + "."));
        }

        if (write) {
            Long holdingId = portfolioService.addAssumedFolioOpening(portfolio.getId(), uid, symbol, name, isin, folio, units, price,
                date.minusDays(1), Provenance.builder().sourceEmailId(item.getGmailMessageId())
                    .sourceFingerprint(fingerprint("ownfolio:item:" + item.getId())).extractionMethod(Provenance.EMAIL_LLM).build());
            holdingRepository.findById(holdingId).ifPresent(opened -> {
                if (opened.getAmfiSchemeCode() == null && code.isPresent()) {
                    opened.setAmfiSchemeCode(code.get());
                    holdingRepository.save(opened);
                }
            });
            portfolioService.sellHolding(portfolio.getId(), holdingId, uid, units, price, date, Provenance.builder()
                    .sourceEmailId(item.getGmailMessageId()).sourceFingerprint(fingerprint("ownfolio:sell:" + item.getId()))
                    .extractionMethod(Provenance.EMAIL_LLM).build(), BigDecimal.ZERO, "REDEMPTION", null, null, note);
            portfolioService.assumedOpeningLot(holdingId, folio)
                .ifPresent(lot -> portfolioService.linkSaleToAssumedLot(portfolio.getId(), holdingId, uid, lot.getId()));
            requests.completeFor(uid, holdingId, date, units, credit.map(EmailFinancialEvent::getAmount).orElse(null),
                "a scheduled redemption of stated units");
            events.findByUserIdAndGmailMessageIdAndItemIndex(uid, item.getGmailMessageId(), item.getItemIndex())
                .forEach(e -> { if (e.getState().unresolved()) settle(uid, e, "Booked: " + note); });
            item.setStatus(ReviewStatus.ACCEPTED);
            item.setResolvedAt(LocalDateTime.now());
            item.setResolutionNote(truncate("Booked by the MF repair against an assumed opening position. " + note, 480));
            reviewItems.save(item);
            credit.ifPresent(c -> {
                c.setReason(truncate("Proceeds of the " + date + " redemption of " + name + " (units × NAV reconciles) — a transfer from the fund, not income.", 990));
                c.setLastSeenAt(LocalDateTime.now());
                events.save(c);
                income.ifPresent(incomes::delete);
            });
        }
        return out;
    }

    private Optional<EmailFinancialEvent> proceedsCredit(Long uid, String fund, LocalDate date, BigDecimal expected) {
        String house = fund.trim().split("\\s+")[0].toUpperCase();
        BigDecimal tolerance = expected.multiply(PROCEEDS_TOLERANCE);
        EmailFinancialEvent best = null;
        for (EmailFinancialEvent c : events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(
                uid, "BANK/CREDIT", date, date.plusDays(PROCEEDS_WINDOW_DAYS))) {
            if (c.getAmount() == null || c.getAmount().subtract(expected).abs().compareTo(tolerance) > 0) continue;
            String text = ((c.getEvidence() == null ? "" : c.getEvidence()) + " " + (c.getMerchant() == null ? "" : c.getMerchant()) + " "
                + (c.getReason() == null ? "" : c.getReason())).toUpperCase();
            if (!BANK_TRANSFER.matcher(text).find() || !text.contains(house)) continue;
            if (best == null || c.getAmount().subtract(expected).abs().compareTo(best.getAmount().subtract(expected).abs()) < 0) best = c;
        }
        return Optional.ofNullable(best);
    }

    private Optional<com.marketai.income.entity.Income> bookedAsIncome(Long uid, EmailFinancialEvent credit) {
        return incomes.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(uid, credit.getEventDate(), credit.getEventDate()).stream()
            .filter(i -> i.getAmount() != null && i.getAmount().compareTo(credit.getAmount()) == 0)
            .filter(i -> i.getSource() == com.marketai.income.entity.IncomeSource.OTHER)
            .findFirst();
    }

    private Action ownFolioAction(String kind, String status, EmailReviewItem item, LocalDate date, String fund, String symbol,
                                  BigDecimal units, BigDecimal price, BigDecimal nav, String note) {
        return new Action(kind, status, null, item.getId(), date, fund, symbol, null, nav, units, price, note);
    }

    private static String tail(String folio) {
        String f = folio == null ? "" : folio.replaceAll("[^0-9A-Za-z]", "");
        return f.length() > 4 ? f.substring(f.length() - 4) : f;
    }

    // --- shared ----------------------------------------------------------------------------------

    private void addPurchase(Long uid, HeldFundResolver.Held held, LocalDate date, BigDecimal units, BigDecimal nav, String note,
                             Provenance provenance) {
        Holding h = held.holding();
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol(h.getSymbol());
        req.setName(h.getName());
        req.setQuantity(units);
        req.setPrice(nav);
        req.setTransactionDate(date);
        req.setCharges(BigDecimal.ZERO);
        req.setFolio(h.getFolio());
        req.setIsin(h.getIsin());
        req.setNotes(truncate(note, 480));
        req.setProvenance(provenance);
        portfolioService.addHolding(held.portfolio().getId(), uid, req);
    }

    private Optional<MfNavHistory> nav(Holding h, LocalDate date, boolean write) {
        String code = h.getAmfiSchemeCode() != null ? h.getAmfiSchemeCode()
            : schemeLinks.resolveSchemeCodeByFundName(h.getName()).orElse(null);
        if (code == null) return Optional.empty();
        return write ? navHistory.navApplicableOn(code, date, 5) : navHistory.storedNavApplicableOn(code, date, 5);
    }

    private void settle(Long uid, EmailFinancialEvent e, String reason) {
        e.setState(EventState.IMPORTED);
        e.setReason(truncate(reason, 990));
        e.setLastSeenAt(LocalDateTime.now());
        events.save(e);
        if (e.getGmailMessageId() == null || e.getItemIndex() == null) return;
        reviewItems.findByUserIdAndGmailMessageIdAndItemIndex(uid, e.getGmailMessageId(), e.getItemIndex())
            .filter(i -> i.getStatus() == ReviewStatus.PENDING).ifPresent(i -> {
                i.setStatus(ReviewStatus.ACCEPTED);
                i.setResolvedAt(LocalDateTime.now());
                i.setResolutionNote(truncate("Booked by the MF repair. " + reason, 480));
                reviewItems.save(i);
            });
    }

    private Long itemId(Long uid, EmailFinancialEvent e) {
        if (e.getGmailMessageId() == null || e.getItemIndex() == null) return null;
        return reviewItems.findByUserIdAndGmailMessageIdAndItemIndex(uid, e.getGmailMessageId(), e.getItemIndex())
            .map(EmailReviewItem::getId).orElse(null);
    }

    private Report totals(Long uid, List<Action> actions, Map<Long, BigDecimal> unitsDelta, boolean dryRun, int toBook,
                          int already, int notBooked) {
        List<FundTotals> funds = new ArrayList<>();
        BigDecimal before = BigDecimal.ZERO;
        BigDecimal after = BigDecimal.ZERO;
        for (var p : portfolioRepository.findByUserIdOrderByIdAsc(uid)) {
            for (Holding h : holdingRepository.findByPortfolioId(p.getId())) {
                if (h.getSymbol() == null || !h.getSymbol().endsWith(".MF")) continue;
                BigDecimal price = h.getCurrentPrice() != null && h.getCurrentPrice().signum() > 0 ? h.getCurrentPrice() : h.getAverageCost();
                BigDecimal units = h.getQuantity() == null ? BigDecimal.ZERO : h.getQuantity();
                BigDecimal delta = unitsDelta.getOrDefault(h.getId(), BigDecimal.ZERO);
                // After a write the holding already carries the change; the dry run adds it.
                BigDecimal unitsAfter = dryRun ? units.add(delta) : units;
                BigDecimal unitsBefore = dryRun ? units : units.subtract(delta);
                BigDecimal vBefore = unitsBefore.multiply(price).setScale(2, RoundingMode.HALF_UP);
                BigDecimal vAfter = unitsAfter.multiply(price).setScale(2, RoundingMode.HALF_UP);
                before = before.add(vBefore);
                after = after.add(vAfter);
                if (delta.signum() != 0) funds.add(new FundTotals(h.getSymbol(), h.getName(), unitsBefore, unitsAfter, vBefore, vAfter));
            }
        }
        return new Report(dryRun, actions, funds, before, after, toBook, already, notBooked, null, 0, 0, BigDecimal.ZERO);
    }

    private Action skipped(String kind, EmailFinancialEvent e, String fund, String symbol, String why) {
        return new Action(kind, "NOT_BOOKED", e.getId(), null, e.getEventDate(), fund, symbol, e.getAmount(), null, null, null, why);
    }

    private Provenance provenance(EmailFinancialEvent e) {
        return Provenance.builder().sourceEmailId(e.getGmailMessageId()).sourceFingerprint(fingerprint("event:" + e.getId()))
            .extractionMethod(e.getExtractionMethod() != null ? e.getExtractionMethod() : Provenance.EMAIL_LLM).build();
    }

    static String fingerprint(String seed) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(("mfflow:" + seed).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String bankOf(EmailFinancialEvent e) {
        if (e.getStatementProvider() != null) return e.getStatementProvider();
        return e.getAccount() == null ? "" : e.getAccount().replaceAll("[^A-Za-z]", "").toLowerCase();
    }

    private static boolean sameFundHouse(String merchant, String schemeName) {
        if (merchant == null || schemeName == null) return false;
        String a = merchant.trim().split("\\s+")[0].toLowerCase();
        String b = schemeName.trim().split("\\s+")[0].toLowerCase();
        return !a.isEmpty() && a.equals(b);
    }

    private JsonNode fields(EmailReviewItem item) {
        if (item.getExtractedFields() == null || item.getExtractedFields().isBlank()) return null;
        try {
            return mapper.readTree(item.getExtractedFields());
        } catch (Exception ex) {
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode n, String key) {
        JsonNode v = n.path(key);
        return v.isNumber() ? v.decimalValue() : null;
    }

    private static LocalDate date(String s) {
        try {
            return s == null ? null : LocalDate.parse(s);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String plain(BigDecimal v) { return v == null ? "" : v.stripTrailingZeros().toPlainString(); }

    private static String truncate(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
}
