package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.common.ledger.Provenance;
import com.marketai.gmail.holder.LockedStatementHolderService;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.ledger.EventState;
import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.redemption.service.RedemptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles mutual fund redemptions in progress between the AMC/RTA confirmation email and the bank
 * settlement credit:
 *
 * <ol>
 *   <li>When an AMC/RTA confirms an "All Free Units" or unit-specified redemption request for the
 *       user's own folio, removes the units from the holding as of the request date via FIFO,
 *       values them at the applicable NAV under the 3:00 PM IST cut-off rule, and marks the
 *       {@link MfRedemption} as {@code IN_PROGRESS} so net worth carries the proceeds receivable.</li>
 *   <li>When the settlement bank credit arrives, trues up the sale proceeds and realised gain,
 *       replays FIFO lots, and settles the receivable ({@code proceedsStatus = SETTLED}) without
 *       creating a duplicate SELL or booking the proceeds as income.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RedemptionInProgressService {

    static final String IN_PROGRESS_PREFIX = "Redemption in progress";
    static final LocalTime CUTOFF_TIME = LocalTime.of(15, 0);
    private static final int SETTLEMENT_WINDOW_DAYS = 14;
    private static final BigDecimal SETTLEMENT_TOLERANCE = new BigDecimal("0.05");

    private static final Pattern AMC_CONFIRMATION = Pattern.compile(
        "(?i)(hdfcmfonline|hdfc\\s+mutual\\s+fund|mailer-mf\\.hdfcfund|camsonline|kfintech|sbimf|"
            + "mutual\\s+fund|redemption\\s+request|transaction\\s+initiated|folio\\s+no\\.?|all\\s+free\\s+units)");

    private static final String NUMBER = "((?>\\d+(?:,\\d+)*(?:\\.\\d+)?))";

    /**
     * Units a confirmation states: "Units: 132.008", the HDFC MFOnline table layout "Units\n1,200.803",
     * "No. of Units 2,494.112", "redemption of 132.008 units" or "2,494.112 units".
     */
    private static final List<Pattern> EXPLICIT_UNITS = List.of(
        Pattern.compile("(?i)(?:\\bno\\.?\\s+of\\s+)?\\bunits(?:\\s+(?:redeemed|switched\\s+out))?\\s*[:\\-]?\\s*" + NUMBER + "(?![\\d/\\-])"),
        Pattern.compile("(?i)redemption\\s+of\\s+" + NUMBER + "(?:\\s*units\\b)?"),
        // A bare "N units" must carry decimals: "Folio Number 23326883 Units: All Free Units" is not a count.
        Pattern.compile("(?i)(?<![\\d,.])((?>\\d+(?:,\\d+)*\\.\\d+))\\s*units\\b"));

    private static final Pattern STATED_NAV = Pattern.compile(
        "(?i)\\bNAV(?:\\s*\\((?:rs\\.?|inr|₹)\\))?(?:\\s+(?:applied|applicable|per\\s+unit))?\\s*[:\\-]?\\s*(?:rs\\.?|inr|₹)?\\s*" + NUMBER);

    private static final Pattern STATED_AMOUNT = Pattern.compile(
        "(?i)\\b(?:redemption\\s+)?amount(?:\\s*\\((?:rs\\.?|inr|₹)\\))?\\s*[:\\-]?\\s*(?:rs\\.?|inr|₹)?\\s*" + NUMBER + "(?![\\d/\\-])");

    /** "Ref UT0176069511", "Ref No: UT0175913999", "Cams Reference Number 3806767012", "Transaction Reference No. ...". */
    private static final Pattern REFERENCE = Pattern.compile(
        "(?i)\\b(?:cams\\s+reference\\s+(?:number|no\\.?)|(?:transaction\\s+)?reference\\s+(?:number|no\\.?)|"
            + "ref(?:erence)?\\.?(?:\\s*(?:no\\.?|number|#))?|transaction\\s+(?:id|no\\.?))\\s*[:\\-]?\\s*([A-Z]{0,4}\\d[A-Z0-9]{5,})\\b");

    private static final Pattern REDEMPTION_WORDING = Pattern.compile(
        "(?i)\\b(redemption|redeem(?:ed)?|switch[\\s-]*out|systematic\\s+withdrawal|swp)\\b");

    /** A bank's debit, SIP or mandate notice that an extractor misfiled as a redemption. */
    private static final Pattern DEBIT_WORDING = Pattern.compile(
        "(?i)\\b(debited|has\\s+been\\s+debited|towards\\s+hdfc\\s+mutual\\s+fund\\s+otm|umrn|mandate|sip\\s+instal+ment|purchase)\\b");

    /** The sender of a stored email: only a fund house or registrar confirms units, never a bank statement. */
    private static final Pattern AMC_OR_RTA_SENDER = Pattern.compile(
        "(?im)^from:.*(hdfcfund|hdfcmf|camsonline|kfintech|karvy|mfonline|sbimf|icicipruamc|axismf|mutual\\s*fund).*$");

    /** Tolerance for units the confirmation states above what the ledger holds on the day (rounding, a late SIP). */
    private static final BigDecimal UNITS_OVER_HOLDING_TOLERANCE = new BigDecimal("0.005");

    private static final Pattern TIME_12H = Pattern.compile(
        "(?i)\\b(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s*(AM|PM)\\b");

    private static final Pattern TIME_24H = Pattern.compile(
        "\\b([01]?\\d|2[0-3]):([0-5]\\d)(?::([0-5]\\d))?\\b");

    private static final Pattern BANK_TRANSFER = Pattern.compile(
        "(?i)\\b(neft|imps|rtgs|ach|ecs|credit(?:ed)?|redemption|mutual\\s*fund|amc|cams|kfin)\\b");

    private final EmailFinancialEventRepository events;
    private final MfRedemptionRequests requests;
    private final HeldFundResolver heldFunds;
    private final PortfolioService portfolioService;
    private final TransactionRepository transactionRepository;
    private final MfRedemptionRepository redemptionRepo;
    private final RedemptionService redemptionService;
    private final MfNavHistoryService navHistory;
    private final IncomeRepository incomeRepository;
    private final ExcludedAccounts excludedAccounts;

    @Autowired(required = false)
    private LockedStatementHolderService holders;

    void setHolders(LockedStatementHolderService holders) {
        this.holders = holders;
    }

    public record Result(int bookedInProgress, int alreadyCovered, int settled) {}

    /**
     * Runs both passes idempotently for a user: first books any AMC/RTA redemption confirmation
     * ("All Free Units", or a unit count with or without its NAV and amount) as an {@code IN_PROGRESS}
     * receivable, then settles any {@code IN_PROGRESS} receivables whose bank credit has already arrived.
     */
    @Transactional
    public Result processForUser(User user) {
        if (user == null || user.getId() == null) return new Result(0, 0, 0);
        int booked = 0;
        int already = 0;
        for (EmailFinancialEvent req : confirmationCandidates(user.getId())) {
            Outcome o = bookRequestIfEligible(user, req);
            if (o == Outcome.BOOKED) booked++;
            else if (o == Outcome.ALREADY_COVERED) already++;
        }
        int settled = settleArrivedCredits(user);
        return new Result(booked, already, settled);
    }

    public enum Outcome { BOOKED, ALREADY_COVERED, SKIPPED }

    private static final List<String> CONFIRMATION_TYPES = List.of("MF/REDEMPTION", "MF/SWITCH_OUT", "MF/SWP");

    private static final Set<EventState> RETRYABLE_STATES = Set.of(
        EventState.REQUIRES_REVIEW, EventState.RECONCILIATION_REQUIRED, EventState.FAILED_WITH_REASON);

    /**
     * Redemption confirmations not yet on the ledger, oldest first: requests still awaiting their
     * proceeds, and unit-stating confirmations whose import was held (no matching holding at the
     * time, a scheme spelling the matcher did not know). Bank credits, SIP debits and anything
     * already completed or reversed are left out.
     */
    public List<EmailFinancialEvent> confirmationCandidates(Long userId) {
        if (userId == null) return List.of();
        List<EmailFinancialEvent> out = new java.util.ArrayList<>();
        for (String type : CONFIRMATION_TYPES) {
            for (EmailFinancialEvent e : events.findByUserIdAndEventTypeOrderByEventDateDescIdDesc(userId, type)) {
                if (e.getEventDate() == null || e.getInstrument() == null || e.getInstrument().isBlank()) continue;
                if (MfRedemptionRequests.isPending(e)) {
                    out.add(e);
                } else if (RETRYABLE_STATES.contains(e.getState()) && !isSettledReason(e.getReason())) {
                    out.add(e);
                }
            }
        }
        out.sort(Comparator.comparing(EmailFinancialEvent::getEventDate).thenComparing(EmailFinancialEvent::getId,
            Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    private static boolean isSettledReason(String reason) {
        if (reason == null) return false;
        return reason.startsWith(MfRedemptionRequests.COMPLETED_PREFIX) || reason.startsWith(IN_PROGRESS_PREFIX)
            || reason.startsWith("Reversed");
    }

    /**
     * Books a single AMC/RTA redemption confirmation as an {@code IN_PROGRESS} redemption if it
     * specifies "All Free Units" or an explicit unit count for the user's own held folio.
     *
     * <p>Exactly one {@link MfRedemption} per confirmation: one already booked from the same email,
     * the same folio and reference, or a SELL already on the ledger for the same folio, date and
     * units is linked instead of booked again, so units are never removed (nor lots consumed) twice.
     */
    @Transactional
    public Outcome bookRequestIfEligible(User user, EmailFinancialEvent req) {
        if (user == null || req == null || req.getEventDate() == null || req.getInstrument() == null) {
            return Outcome.SKIPPED;
        }
        Long uid = user.getId();
        if (req.getId() != null && redemptionRepo.findByRequestEventId(req.getId()).isPresent()) {
            return Outcome.ALREADY_COVERED;
        }
        ExcludedAccounts.Scope scope = excludedAccounts != null ? excludedAccounts.scope(uid) : ExcludedAccounts.Scope.NONE;
        if (scope.covers(req)) {
            return Outcome.SKIPPED;
        }

        String body = storedBodyOf(uid, req.getGmailMessageId());
        if (!isAmcOrRtaConfirmation(req, body)) {
            return Outcome.SKIPPED;
        }
        if (body != null && scope.coversText(body)) {
            return Outcome.SKIPPED;
        }
        boolean pendingRequest = MfRedemptionRequests.isPending(req);
        if (!pendingRequest && !isUnitConfirmation(req, body)) {
            return Outcome.SKIPPED;
        }

        Optional<HeldFundResolver.Held> heldOpt = heldFunds.find(uid, req.getInstrument(), req.getAccount(), null);
        if (heldOpt.isEmpty()) {
            return Outcome.SKIPPED;
        }
        HeldFundResolver.Held held = heldOpt.get();
        Holding holding = held.holding();

        // Respect folio boundaries: if both request and holding state a folio tail, they must match.
        String reqFolioTail = PortfolioService.folioTailOf(req.getAccount());
        String heldFolioTail = PortfolioService.folioTailOf(holding.getFolio());
        if (!reqFolioTail.isEmpty() && !heldFolioTail.isEmpty() && !reqFolioTail.equalsIgnoreCase(heldFolioTail)) {
            return Outcome.SKIPPED;
        }
        Set<String> familyTails = excludedAccounts != null ? excludedAccounts.familyFolioSuffixes() : Set.of();
        if (familyTails.contains(reqFolioTail) || familyTails.contains(heldFolioTail)) {
            return Outcome.SKIPPED;
        }

        boolean allUnits = impliesAllUnits(req, body);
        BigDecimal explicitUnits = allUnits ? null : extractExplicitUnits(req, body);
        if (!allUnits && (explicitUnits == null || explicitUnits.signum() <= 0)) {
            return Outcome.SKIPPED;
        }

        LocalDate requestDate = req.getEventDate();
        String ref = referenceOf(req, body);
        String switchOut = req.getEventType() != null && req.getEventType().toUpperCase(Locale.ROOT).contains("SWITCH")
            ? "SWITCH_OUT" : "REDEMPTION";

        if (isAlreadyBooked(uid, req, ref, reqFolioTail.isEmpty() ? heldFolioTail : reqFolioTail,
                holding.getSymbol(), explicitUnits)) {
            markCompleted(req, "already booked from the same confirmation"
                + (ref != null ? " (reference " + ref + ")" : "") + " — not booked again.");
            return Outcome.ALREADY_COVERED;
        }

        // A sale already on the ledger for this fund, date and units (e.g. 6 Nov Flexi Cap txn #595, booked
        // from the bank credit) is this redemption: link it rather than removing the units a second time.
        Transaction existingSale = existingSaleNear(holding.getId(), requestDate, explicitUnits);
        if (existingSale != null) {
            linkExistingSale(uid, holding, existingSale, req, switchOut);
            markCompleted(req, "sale already recorded on the ledger on " + existingSale.getTransactionDate()
                + " (transaction #" + existingSale.getId() + ") — linked, not booked again.");
            return Outcome.ALREADY_COVERED;
        }

        BigDecimal availableOnDate = unitsHeldOn(holding.getId(), requestDate);
        if (availableOnDate.compareTo(new BigDecimal("0.001")) <= 0) {
            return Outcome.SKIPPED;
        }
        if (!allUnits && explicitUnits.compareTo(availableOnDate.multiply(BigDecimal.ONE.add(UNITS_OVER_HOLDING_TOLERANCE))) > 0) {
            // More units than this folio held: another holder's folio, or a purchase missing from the history.
            // Clamping would book a redemption that never happened in this folio.
            log.info("Redemption confirmation #{} states {} units of {} but only {} were held on {}; not booked",
                req.getId(), explicitUnits, holding.getSymbol(), availableOnDate, requestDate);
            return Outcome.SKIPPED;
        }
        BigDecimal unitsToSell = allUnits ? availableOnDate : explicitUnits.min(availableOnDate);
        unitsToSell = unitsToSell.setScale(4, RoundingMode.HALF_UP);

        LocalDate applicableNavDate = applicableNavDate(requestDate, req.getEvidence(), body);
        BigDecimal statedAmount = allUnits ? null : statedFigure(STATED_AMOUNT, req, body);
        if (statedAmount == null && !allUnits && req.getAmount() != null && req.getAmount().signum() > 0) {
            statedAmount = req.getAmount();
        }
        BigDecimal statedNav = allUnits ? null : statedFigure(STATED_NAV, req, body);
        BigDecimal nav;
        String navBasis;
        if (statedAmount != null && statedAmount.signum() > 0) {
            nav = statedAmount.divide(unitsToSell, 4, RoundingMode.HALF_UP);
            navBasis = "the confirmed amount ₹" + statedAmount.stripTrailingZeros().toPlainString();
        } else if (statedNav != null && statedNav.signum() > 0) {
            nav = statedNav;
            navBasis = "the confirmed NAV";
        } else {
            nav = resolveApplicableNav(holding, applicableNavDate);
            navBasis = "applicable NAV of " + applicableNavDate;
        }
        if (nav == null || nav.signum() <= 0) {
            log.debug("No applicable NAV available yet for {} on {}; leaving request #{} pending",
                holding.getSymbol(), applicableNavDate, req.getId());
            return Outcome.SKIPPED;
        }

        BigDecimal estimatedProceeds = statedAmount != null && statedAmount.signum() > 0
            ? statedAmount.setScale(2, RoundingMode.HALF_UP)
            : unitsToSell.multiply(nav).setScale(2, RoundingMode.HALF_UP);
        String basis = allUnits ? "All Free Units" : unitsToSell.stripTrailingZeros().toPlainString() + " units";
        String note = IN_PROGRESS_PREFIX + " (" + basis + " confirmed on " + requestDate
            + (ref != null ? ", ref " + ref : "")
            + "): valued at " + navBasis + " (₹" + nav.stripTrailingZeros().toPlainString()
            + "); estimated proceeds ₹" + estimatedProceeds.toPlainString() + " receivable pending bank credit.";

        Provenance provenance = Provenance.builder()
            .sourceEmailId(req.getGmailMessageId())
            .sourceReference("redemption-request:" + req.getId())
            .extractionMethod(Provenance.EMAIL_LLM)
            .build();

        portfolioService.sellHolding(
            held.portfolio().getId(),
            holding.getId(),
            uid,
            unitsToSell,
            nav,
            requestDate,
            provenance,
            BigDecimal.ZERO,
            switchOut,
            null,
            null,
            note);

        Transaction saleTxn = findJustBookedSale(holding.getId(), requestDate, unitsToSell, req.getGmailMessageId());
        if (saleTxn != null) {
            redemptionService.markProceedsInProgress(saleTxn.getId(), req.getId(), estimatedProceeds);
        }

        req.setReason(IN_PROGRESS_PREFIX + ": removed " + unitsToSell.stripTrailingZeros().toPlainString()
            + " units on " + requestDate + " at NAV ₹" + nav.stripTrailingZeros().toPlainString()
            + " — ₹" + estimatedProceeds.toPlainString() + " proceeds receivable pending bank credit."
            + (ref != null ? " Ref " + ref + "." : ""));
        req.setState(EventState.IMPORTED);
        req.setLastSeenAt(LocalDateTime.now());
        events.save(req);

        log.info("Booked redemption-in-progress for user {} holding #{} ({}): {} units on {} @ ₹{} = ₹{} receivable",
            uid, holding.getId(), holding.getSymbol(), unitsToSell, requestDate, nav, estimatedProceeds);
        return Outcome.BOOKED;
    }

    private void markCompleted(EmailFinancialEvent req, String how) {
        req.setReason(MfRedemptionRequests.COMPLETED_PREFIX + ": " + how);
        req.setState(EventState.RESOLVED);
        req.setLastSeenAt(LocalDateTime.now());
        events.save(req);
    }

    /**
     * Whether this confirmation is already behind a redemption: the same email and scheme, the same
     * folio and reference number, or the same folio, scheme, date and units (an "All Free Units" copy
     * for the same day) when the two references do not contradict each other.
     */
    private boolean isAlreadyBooked(Long uid, EmailFinancialEvent req, String ref, String folioTail,
                                    String symbol, BigDecimal explicitUnits) {
        for (MfRedemption r : redemptionRepo.findByUserIdOrderByRedemptionDateDesc(uid)) {
            if (r.getRequestEventId() == null || r.getRequestEventId().equals(req.getId())) continue;
            EmailFinancialEvent linked = events.findById(r.getRequestEventId()).orElse(null);
            if (linked == null) continue;
            String rTail = PortfolioService.folioTailOf(r.getFolio());
            boolean sameFolio = folioTail.isEmpty() || rTail.isEmpty() || folioTail.equalsIgnoreCase(rTail);
            if (!sameFolio) continue;
            if (req.getGmailMessageId() != null && req.getGmailMessageId().equals(linked.getGmailMessageId())
                    && req.getInstrument().equalsIgnoreCase(linked.getInstrument() == null ? "" : linked.getInstrument())) {
                return true;
            }
            String linkedRef = referenceOf(linked, storedBodyOf(uid, linked.getGmailMessageId()));
            if (ref != null && ref.equalsIgnoreCase(linkedRef)) return true;
            boolean refsAgree = ref == null || linkedRef == null;
            if (refsAgree && symbol != null && symbol.equals(r.getSymbol())
                    && req.getEventDate().equals(r.getRedemptionDate())
                    && (explicitUnits == null || r.getUnitsRedeemed() != null
                        && r.getUnitsRedeemed().subtract(explicitUnits).abs().compareTo(new BigDecimal("0.001")) <= 0)) {
                return true;
            }
        }
        return false;
    }

    /** Makes sure the SELL already on the ledger carries its {@link MfRedemption}, tied to this confirmation. */
    private void linkExistingSale(Long uid, Holding holding, Transaction sale, EmailFinancialEvent req, String type) {
        MfRedemption r = redemptionRepo.findBySaleTransactionId(sale.getId()).orElse(null);
        if (r == null && sale.getQuantity() != null && sale.getPrice() != null) {
            r = redemptionService.recordRedemption(uid, holding, sale.getQuantity(), sale.getPrice(), null,
                sale.getTransactionDate(), sale.getId(), type, null, null);
        }
        if (r != null && r.getRequestEventId() == null && req.getId() != null
                && redemptionRepo.findByRequestEventId(req.getId()).isEmpty()) {
            r.setRequestEventId(req.getId());
            redemptionRepo.save(r);
        }
    }

    /**
     * A confirmation that states units for a redemption, switch-out or withdrawal, from a fund house or
     * registrar — not a bank's debit or SIP notice that an extractor misfiled as a redemption.
     */
    static boolean isUnitConfirmation(EmailFinancialEvent req, String storedBody) {
        String evidence = req.getEvidence() == null ? "" : req.getEvidence();
        if (DEBIT_WORDING.matcher(evidence).find()) return false;
        String text = evidence + " " + (storedBody == null ? "" : storedBody);
        if (!REDEMPTION_WORDING.matcher(text).find() && !REDEMPTION_WORDING.matcher(
                req.getEventType() == null ? "" : req.getEventType().replace('_', ' ')).find()) {
            return false;
        }
        if (storedBody != null && !AMC_OR_RTA_SENDER.matcher(storedBody).find()) return false;
        return MfRedemptionRequests.impliesAllUnits(req) || MfRedemptionRequests.statesAllUnits(storedBody)
            || extractExplicitUnits(req, storedBody) != null;
    }

    /** The redemption's own reference number (RTA/AMC transaction ref), or null when none is stated. */
    static String referenceOf(EmailFinancialEvent e, String storedBody) {
        if (e == null) return null;
        String stated = e.getReference();
        if (stated != null && stated.trim().matches("(?i)[A-Z]{0,4}\\d[A-Z0-9]{5,}")) return stated.trim().toUpperCase(Locale.ROOT);
        for (String s : new String[]{e.getEvidence(), storedBody}) {
            if (s == null || s.isBlank()) continue;
            Matcher m = REFERENCE.matcher(s);
            if (m.find()) return m.group(1).toUpperCase(Locale.ROOT);
        }
        return null;
    }

    private static BigDecimal statedFigure(Pattern p, EmailFinancialEvent req, String storedBody) {
        for (String s : new String[]{req.getEvidence(), storedBody}) {
            if (s == null || s.isBlank()) continue;
            Matcher m = p.matcher(s);
            while (m.find()) {
                String g = m.group(1);
                if (g == null) continue;
                try {
                    BigDecimal v = new BigDecimal(g.replace(",", ""));
                    if (v.signum() > 0) return v;
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    /**
     * Scans arrived bank credits / AMC payout events for the user and settles any matching
     * {@code IN_PROGRESS} redemption receivables. Idempotent.
     */
    @Transactional
    public int settleArrivedCredits(User user) {
        if (user == null || user.getId() == null) return 0;
        Long uid = user.getId();
        List<MfRedemption> pending = redemptionRepo.findByUserIdAndProceedsStatus(uid, "IN_PROGRESS");
        if (pending.isEmpty()) return 0;

        Set<Long> usedCreditEventIds = new HashSet<>();
        for (MfRedemption existing : redemptionRepo.findByUserIdOrderByRedemptionDateDesc(uid)) {
            if (existing.getSettlementEventId() != null) {
                usedCreditEventIds.add(existing.getSettlementEventId());
            }
        }

        int settled = 0;
        for (MfRedemption r : pending) {
            if (r.getRedemptionDate() == null) continue;
            Optional<EmailFinancialEvent> credit = findMatchingCredit(uid, r, usedCreditEventIds);
            if (credit.isEmpty()) continue;
            EmailFinancialEvent c = credit.get();
            if (settlePendingWithCredit(uid, r, c)) {
                if (c.getId() != null) usedCreditEventIds.add(c.getId());
                settled++;
            }
        }
        return settled;
    }

    /**
     * Attempts to settle an open {@code IN_PROGRESS} redemption receivable with a newly imported
     * bank credit event. Returns the settled {@link MfRedemption} if matched, so the caller knows
     * NOT to book a duplicate SELL or Income row.
     */
    @Transactional
    public Optional<MfRedemption> trySettleIncomingCredit(Long userId, BigDecimal creditAmount,
                                                        LocalDate creditDate, String narration,
                                                        Long creditEventId) {
        if (userId == null || creditAmount == null || creditAmount.signum() <= 0 || creditDate == null) {
            return Optional.empty();
        }
        List<MfRedemption> pending = redemptionRepo.findByUserIdAndProceedsStatus(userId, "IN_PROGRESS");
        if (pending.isEmpty()) return Optional.empty();

        MfRedemption best = null;
        BigDecimal bestDiff = null;
        for (MfRedemption r : pending) {
            if (r.getRedemptionDate() == null) continue;
            if (creditDate.isBefore(r.getRedemptionDate())
                    || creditDate.isAfter(r.getRedemptionDate().plusDays(SETTLEMENT_WINDOW_DAYS))) {
                continue;
            }
            if (!matchesAmcText(r, narration)) continue;
            BigDecimal est = r.getPendingReceivableAmount();
            if (est.signum() <= 0) continue;
            BigDecimal diff = creditAmount.subtract(est).abs();
            if (diff.compareTo(est.multiply(SETTLEMENT_TOLERANCE)) > 0) continue;
            if (best == null || diff.compareTo(bestDiff) < 0) {
                best = r;
                bestDiff = diff;
            }
        }
        if (best == null) return Optional.empty();
        MfRedemption settled = settleCore(userId, best, creditAmount, creditDate, creditEventId);
        return Optional.ofNullable(settled);
    }

    private boolean settlePendingWithCredit(Long uid, MfRedemption r, EmailFinancialEvent c) {
        MfRedemption settled = settleCore(uid, r, c.getAmount(), c.getEventDate(), c.getId());
        if (settled == null || settled.isProceedsPending()) return false;

        // Remove any Income row that previously booked this bank credit as generic income.
        if (incomeRepository != null && c.getEventDate() != null && c.getAmount() != null) {
            incomeRepository.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(uid, c.getEventDate(), c.getEventDate())
                .stream()
                .filter(i -> i.getAmount() != null && i.getAmount().compareTo(c.getAmount()) == 0)
                .filter(i -> i.getSource() == IncomeSource.OTHER)
                .findFirst()
                .ifPresent(incomeRepository::delete);
        }

        c.setReason("Settled redemption proceeds of ₹" + c.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString()
            + " for " + (r.getFundName() != null ? r.getFundName() : r.getSymbol())
            + " (requested " + r.getRedemptionDate() + ") — trued up receivable, not income.");
        c.setState(EventState.RESOLVED);
        c.setLastSeenAt(LocalDateTime.now());
        events.save(c);
        return true;
    }

    private MfRedemption settleCore(Long uid, MfRedemption r, BigDecimal actualAmount,
                                    LocalDate creditDate, Long creditEventId) {
        MfRedemption settled = redemptionService.settleProceeds(r, actualAmount, creditDate, creditEventId);
        if (settled != null && settled.getSaleTransactionId() != null) {
            transactionRepository.findById(settled.getSaleTransactionId()).ifPresent(saleTxn -> {
                if (saleTxn.getHolding() != null && saleTxn.getHolding().getId() != null) {
                    portfolioService.recomputeHoldingLedger(saleTxn.getHolding().getId());
                }
            });
        }
        log.info("Settled redemption receivable #{} ({}) for user {}: estimated ₹{} -> actual ₹{} on {}",
            r.getId(), r.getSymbol(), uid, r.getEstimatedProceeds(), actualAmount, creditDate);
        return settled;
    }

    private Optional<EmailFinancialEvent> findMatchingCredit(Long uid, MfRedemption r, Set<Long> usedIds) {
        LocalDate from = r.getRedemptionDate();
        LocalDate to = from.plusDays(SETTLEMENT_WINDOW_DAYS);
        BigDecimal est = r.getPendingReceivableAmount();
        if (est.signum() <= 0) return Optional.empty();
        BigDecimal tol = est.multiply(SETTLEMENT_TOLERANCE);

        EmailFinancialEvent best = null;
        BigDecimal bestDiff = null;
        for (String type : List.of("BANK/CREDIT", "MF/REDEMPTION")) {
            for (EmailFinancialEvent c : events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(
                    uid, type, from, to)) {
                if (c.getId() != null && usedIds.contains(c.getId())) continue;
                if (c.getAmount() == null || c.getAmount().signum() <= 0) continue;
                if (excludedAccounts != null && excludedAccounts.scope(uid).covers(c)) continue;
                String text = combinedText(c);
                if (!BANK_TRANSFER.matcher(text).find() && !"MF/REDEMPTION".equals(type)) continue;
                if (!matchesAmcText(r, text)) continue;
                BigDecimal diff = c.getAmount().subtract(est).abs();
                if (diff.compareTo(tol) > 0) continue;
                if (best == null || diff.compareTo(bestDiff) < 0) {
                    best = c;
                    bestDiff = diff;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean matchesAmcText(MfRedemption r, String text) {
        if (text == null || text.isBlank()) return false;
        String upper = text.toUpperCase(Locale.ROOT);
        String name = r.getFundName() != null ? r.getFundName() : r.getSymbol();
        if (name == null || name.isBlank()) return false;
        String house = name.trim().split("\\s+")[0].replaceAll("[^A-Za-z]", "").toUpperCase(Locale.ROOT);
        if (house.length() >= 3 && upper.contains(house)) return true;
        String tail = PortfolioService.folioTailOf(r.getFolio());
        return !tail.isEmpty() && upper.contains(tail);
    }

    private static String combinedText(EmailFinancialEvent e) {
        return (e.getMerchant() == null ? "" : e.getMerchant()) + " "
            + (e.getInstrument() == null ? "" : e.getInstrument()) + " "
            + (e.getEvidence() == null ? "" : e.getEvidence()) + " "
            + (e.getReason() == null ? "" : e.getReason());
    }

    private String storedBodyOf(Long userId, String gmailMessageId) {
        if (holders == null || userId == null || gmailMessageId == null || gmailMessageId.isBlank()) return null;
        try {
            return holders.storedBody(userId, gmailMessageId).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isAmcOrRtaConfirmation(EmailFinancialEvent req, String storedBody) {
        String text = (req.getStatementProvider() == null ? "" : req.getStatementProvider()) + " "
            + (req.getMerchant() == null ? "" : req.getMerchant()) + " "
            + (req.getEvidence() == null ? "" : req.getEvidence()) + " "
            + (req.getReason() == null ? "" : req.getReason()) + " "
            + (storedBody == null ? "" : storedBody);
        return AMC_CONFIRMATION.matcher(text).find();
    }

    static boolean impliesAllUnits(EmailFinancialEvent req, String storedBody) {
        return MfRedemptionRequests.impliesAllUnits(req) || MfRedemptionRequests.statesAllUnits(storedBody);
    }

    static BigDecimal extractExplicitUnits(EmailFinancialEvent req, String storedBody) {
        for (String s : List.of(
                req.getEvidence() == null ? "" : req.getEvidence(),
                storedBody == null ? "" : storedBody)) {
            if (s.isBlank()) continue;
            for (Pattern p : EXPLICIT_UNITS) {
                Matcher m = p.matcher(s);
                while (m.find()) {
                    try {
                        BigDecimal val = new BigDecimal(m.group(1).replace(",", ""));
                        if (val.signum() > 0) return val;
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    /**
     * Applies Indian MF 3:00 PM IST cut-off rules when the confirmation carries a timestamp:
     * requests at or before 15:00 get the request date's NAV; requests after 15:00 get the next
     * business day's NAV. Weekend requests roll forward to Monday.
     */
    static LocalDate applicableNavDate(LocalDate requestDate, String evidence, String storedBody) {
        if (requestDate == null) return null;
        LocalTime t = extractTime(evidence);
        if (t == null) t = extractTime(storedBody);
        LocalDate navDate = requestDate;
        if (t != null && t.isAfter(CUTOFF_TIME)) {
            navDate = navDate.plusDays(1);
        }
        while (navDate.getDayOfWeek() == DayOfWeek.SATURDAY || navDate.getDayOfWeek() == DayOfWeek.SUNDAY) {
            navDate = navDate.plusDays(1);
        }
        return navDate;
    }

    static LocalTime extractTime(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m12 = TIME_12H.matcher(text);
        if (m12.find()) {
            int h = Integer.parseInt(m12.group(1));
            int min = Integer.parseInt(m12.group(2));
            int sec = m12.group(3) != null ? Integer.parseInt(m12.group(3)) : 0;
            String ampm = m12.group(4).toUpperCase(Locale.ROOT);
            if ("PM".equals(ampm) && h < 12) h += 12;
            if ("AM".equals(ampm) && h == 12) h = 0;
            if (h >= 0 && h <= 23 && min >= 0 && min <= 59) {
                return LocalTime.of(h, min, Math.min(sec, 59));
            }
        }
        Matcher m24 = TIME_24H.matcher(text);
        if (m24.find()) {
            int h = Integer.parseInt(m24.group(1));
            int min = Integer.parseInt(m24.group(2));
            int sec = m24.group(3) != null ? Integer.parseInt(m24.group(3)) : 0;
            return LocalTime.of(h, min, Math.min(sec, 59));
        }
        return null;
    }

    private BigDecimal resolveApplicableNav(Holding holding, LocalDate navDate) {
        String code = holding.getAmfiSchemeCode();
        if (code != null && !code.isBlank() && navHistory != null) {
            Optional<MfNavHistory> stored = navHistory.storedNavApplicableOn(code, navDate, 5);
            if (stored.isPresent() && stored.get().getNav() != null && stored.get().getNav().signum() > 0) {
                return stored.get().getNav();
            }
            Optional<MfNavHistory> fetched = navHistory.navApplicableOn(code, navDate, 5);
            if (fetched.isPresent() && fetched.get().getNav() != null && fetched.get().getNav().signum() > 0) {
                return fetched.get().getNav();
            }
        }
        return holding.getCurrentPrice() != null && holding.getCurrentPrice().signum() > 0
            ? holding.getCurrentPrice() : null;
    }

    /**
     * The SELL already on the ledger within five days of the request for the same units (any sale, for an
     * all-units request) that no other confirmation has claimed; manual position corrections never count.
     */
    private Transaction existingSaleNear(Long holdingId, LocalDate requestDate, BigDecimal explicitUnits) {
        Transaction best = null;
        long bestDays = Long.MAX_VALUE;
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId)) {
            if (t.getType() != Transaction.TransactionType.SELL || t.getTransactionDate() == null) continue;
            if (t.getNotes() != null && t.getNotes().startsWith("Manual correction")) continue;
            long days = Math.abs(java.time.temporal.ChronoUnit.DAYS.between(t.getTransactionDate(), requestDate));
            if (days > 5) continue;
            if (explicitUnits != null && (t.getQuantity() == null
                    || t.getQuantity().subtract(explicitUnits).abs().compareTo(explicitUnits.multiply(new BigDecimal("0.02")).max(new BigDecimal("0.01"))) > 0)) {
                continue;
            }
            if (t.getId() != null && redemptionRepo.findBySaleTransactionId(t.getId())
                    .map(r -> r.getRequestEventId() != null).orElse(false)) {
                continue;
            }
            if (days < bestDays) {
                best = t;
                bestDays = days;
            }
        }
        return best;
    }

    private BigDecimal unitsHeldOn(Long holdingId, LocalDate asOf) {
        BigDecimal held = BigDecimal.ZERO;
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId)) {
            if (t.getTransactionDate() == null || t.getTransactionDate().isAfter(asOf)) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null) held = held.multiply(m);
                continue;
            }
            if (t.getQuantity() == null) continue;
            if (t.addsUnits()) held = held.add(t.getQuantity());
            else if (t.getType() == Transaction.TransactionType.SELL
                    || t.getType() == Transaction.TransactionType.TRANSFER_OUT) {
                held = held.subtract(t.getQuantity());
            }
        }
        return held.max(BigDecimal.ZERO);
    }

    private Transaction findJustBookedSale(Long holdingId, LocalDate date, BigDecimal units, String gmailMessageId) {
        return transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.SELL && date.equals(t.getTransactionDate()))
            .filter(t -> t.getQuantity() != null && t.getQuantity().subtract(units).abs().compareTo(new BigDecimal("0.001")) <= 0)
            .filter(t -> gmailMessageId == null || (t.getProvenance() != null && gmailMessageId.equals(t.getProvenance().getSourceEmailId())))
            .max(Comparator.comparing(Transaction::getId))
            .orElse(null);
    }
}
