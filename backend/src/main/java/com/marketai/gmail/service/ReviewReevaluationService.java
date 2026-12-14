package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewGroup;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.gmail.parser.NonTransactionalMail;
import com.marketai.gmail.parser.ParsedEmail;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Looks again at what is already waiting in the review queue, under the rules as they are now.
 * It runs on every sync (and so on "Retry failed", which is a sync), and does nothing once the
 * queue holds only questions that need a person, so it is safe to run as often as the sync does.
 *
 * <p>Three kinds of item are closed without a person:
 * <ul>
 *   <li>mail that is plainly not a transaction (promotions, job alerts, sign-in notices,
 *       delivery notices with no amount, listed-company notices, dispute threads);</li>
 *   <li>a figure the extractor invented, when nothing in the email states any amount;</li>
 *   <li>a credit card bill payment shown as a credit on the card.</li>
 * </ul>
 * Items a failed auto-save left behind are booked again. Everything else that a better reader could
 * settle (a missing date, a scheme name, a sender check) is handed back to the sync to read from
 * Gmail again: {@link #pendingRereadIds}. Duplicate suspicions and missing-history items are real
 * decisions and are never touched here.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReviewReevaluationService {

    /** Emails re-read per sync, so a long queue does not spend a whole day's model quota at once. */
    static final int MAX_REREADS_PER_SYNC = 80;

    /**
     * Days after an incoming own-account transfer's date past which an unpaired credit is closed:
     * the outgoing leg's alert would have arrived and paired it by then. The credit books nothing
     * either way, so closing it loses no record.
     */
    static final int UNPAIRED_TRANSFER_DAYS = 7;

    private static final Set<ParsedEmail.Type> INVESTMENT_TYPES = Set.of(
        ParsedEmail.Type.TRADE_BUY, ParsedEmail.Type.TRADE_SELL, ParsedEmail.Type.MF_SIP, ParsedEmail.Type.MF_REDEEM,
        ParsedEmail.Type.FD_OPEN, ParsedEmail.Type.RD_OPEN, ParsedEmail.Type.CORPORATE_ACTION);

    private final EmailReviewItemRepository itemRepo;
    private final EmailReviewService reviewService;
    private final StoredEmailRereader storedRereader;

    /** Folios the user confirmed are theirs; their redemptions are never closed as "not your holding". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.mf.service.ConfirmedFolios confirmedFolios;

    /** Family accounts, excluded senders, and disowned family folios (never booked or reopened). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ExcludedAccounts excludedAccounts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.LockedStatementHolderService statementHolders;

    /** What the person has taught the importer: a learned "not a transaction" closes mail like it, and can be taken back. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.DocKindRuleService docKindRules;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.ParserGapService parserGaps;

    /** Learns bank mandates from fund-house alerts and books the recent debits they attribute. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfFlowRepairService mfRepair;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MfRedemptionBackfillService redemptionBackfill;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.statement.repo.StatementRepository statementRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.expense.repository.ExpenseRepository expenseRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.income.repository.IncomeRepository incomeRepo;

    /** Mandate debits older than this many days are left to the explicit repair, not booked on a sync. */
    static final int AUTO_BOOK_SIP_DAYS = 14;

    /** Emails already re-read by this process: each is read again once per start, not on every sync. */
    private final Set<String> rereadThisRun = ConcurrentHashMap.newKeySet();

    /** Emails already replayed from the audit trail by this process. */
    private final Set<String> storedThisRun = ConcurrentHashMap.newKeySet();

    /** Users whose queue is being re-evaluated right now: a second request waits for the next pass. */
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    private final java.util.Map<Long, Report> lastReport = new ConcurrentHashMap<>();

    /** Messages replayed from stored data per pass, so a long queue does not hold up a sync. */
    static final int MAX_STORED_MESSAGES = 80;

    /** Days a payment-less "extractor was unavailable" item is retried before it is closed with a reason. */
    static final int RETRY_LIFETIME_DAYS = 7;

    /** Days a held sale / payout waits for its purchase or deposit before an assumed opening is booked. */
    static final int ASSUME_AFTER_DAYS = 3;

    /** Days a suspected duplicate waits for a statement to confirm it before it is closed as a duplicate. */
    static final int DUPLICATE_GRACE_DAYS = 2;

    public record Result(int ignored, int booked, int stillWaiting) {
        public int resolved() { return ignored + booked; }
    }

    /** What one full re-evaluation did, for the status endpoint and the log. */
    public record Report(java.time.LocalDateTime at, int open, int storedMessagesRead, int storedMessagesSkipped,
                         java.util.Map<String, Integer> autoResolved, int stillOpen,
                         java.util.Map<String, Integer> remainingByGroup, List<String> remaining, boolean skipped) {
        public int resolvedTotal() { return autoResolved.values().stream().mapToInt(Integer::intValue).sum(); }
    }

    public java.util.Optional<Report> lastReport(Long userId) {
        return java.util.Optional.ofNullable(lastReport.get(userId));
    }

    /**
     * Runs every open item through today's readers and policies without waiting for new mail: first a replay
     * of each queued email from what the audit trail kept of it (no Gmail call, no model call), then the
     * queue policies. Safe to repeat — closed items are never reopened, an email is replayed once per start
     * unless {@code force}, and at most {@link #MAX_STORED_MESSAGES} emails are replayed per pass.
     */
    public Report reevaluate(User user, boolean force) {
        if (!running.add(user.getId())) {
            return lastReport.getOrDefault(user.getId(), emptyReport(true));
        }
        try {
            reopenConfirmedFolioClosures(user);
            reopenWithdrawnClosures(user);
            List<EmailReviewItem> before = itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING);
            java.util.Map<Long, ReviewGroup> groupBefore = new java.util.HashMap<>();
            for (EmailReviewItem i : before) groupBefore.put(i.getId(), ReviewGroup.of(i.getReviewReason()));

            var replayable = before.stream()
                .filter(i -> {
                    ReviewGroup g = groupBefore.get(i.getId());
                    return g != ReviewGroup.DUPLICATE_SUSPECT && g != ReviewGroup.MISSING_HISTORY && !isHeldForLaterEvidence(i)
                        && !isMandateGapItem(i);
                }).toList();
            java.util.Set<String> skip = force ? null : storedThisRun;
            StoredEmailRereader.Pass pass;
            try {
                pass = storedRereader.reread(user, replayable, MAX_STORED_MESSAGES,
                    skip == null ? null : skip.stream().filter(k -> k.startsWith(user.getId() + ":"))
                        .map(k -> k.substring(k.indexOf(':') + 1)).collect(java.util.stream.Collectors.toSet()));
            } catch (RuntimeException e) {
                log.warn("Stored re-read for user {} failed: {}", user.getId(), e.toString());
                pass = new StoredEmailRereader.Pass(0, 0, java.util.Set.of());
            }
            for (String id : pass.attempted()) storedThisRun.add(key(user.getId(), id));

            run(user);
            bookMandateDebits(user);
            backfillRedemptions(user);

            java.util.Map<String, Integer> resolved = new java.util.TreeMap<>();
            java.util.Map<String, Integer> remainingByGroup = new java.util.TreeMap<>();
            List<String> remaining = new ArrayList<>();
            java.util.Map<Long, EmailReviewItem> after = new java.util.HashMap<>();
            for (EmailReviewItem i : itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)) after.put(i.getId(), i);
            for (EmailReviewItem i : before) {
                String g = groupBefore.get(i.getId()).name();
                EmailReviewItem now = after.get(i.getId());
                if (now == null) {
                    EmailReviewItem fresh = itemRepo.findById(i.getId()).orElse(null);
                    String how = fresh == null ? "cleared by re-read"
                        : fresh.getStatus() == ReviewStatus.ACCEPTED ? "booked" : "closed with a reason";
                    resolved.merge(g + " → " + how, 1, Integer::sum);
                } else {
                    remainingByGroup.merge(g, 1, Integer::sum);
                    remaining.add("#" + now.getId() + " [" + g + "] " + abbreviate(now.getReviewReason()));
                }
            }
            for (EmailReviewItem i : after.values()) {
                if (!groupBefore.containsKey(i.getId())) {
                    remainingByGroup.merge(ReviewGroup.of(i.getReviewReason()).name(), 1, Integer::sum);
                    remaining.add("#" + i.getId() + " [new] " + abbreviate(i.getReviewReason()));
                }
            }
            Report report = new Report(java.time.LocalDateTime.now(), before.size(), pass.messagesRead(), pass.messagesSkipped(),
                resolved, after.size(), remainingByGroup, remaining, false);
            lastReport.put(user.getId(), report);
            log.info("Review re-evaluation for user {}: {} open, {} emails replayed from stored data, {} auto-resolved {}, {} remaining {}",
                user.getId(), report.open(), report.storedMessagesRead(), report.resolvedTotal(), resolved, report.stillOpen(), remainingByGroup);
            return report;
        } finally {
            running.remove(user.getId());
        }
    }

    private static Report emptyReport(boolean skipped) {
        return new Report(java.time.LocalDateTime.now(), 0, 0, 0, java.util.Map.of(), 0, java.util.Map.of(), List.of(), skipped);
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        return s.length() > 140 ? s.substring(0, 140) + "…" : s;
    }

    /** Closes or books what can be settled from the queue alone. */
    public Result run(User user) {
        int ignored = 0, booked = 0;
        reopenConfirmedFolioClosures(user);
        reopenWithdrawnClosures(user);
        List<EmailReviewItem> pending = itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING);
        for (EmailReviewItem item : pending) {
            try {
                if (isMandateGapItem(item)) continue;
                Optional<String> family = familyMemberReason(item);
                if (family.isPresent()) {
                    if (reviewService.autoIgnore(item, family.get())) ignored++;
                    continue;
                }
                ReviewGroup group = ReviewGroup.of(item.getReviewReason());
                if (group == ReviewGroup.DUPLICATE_SUSPECT) {
                    Optional<String> noise = duplicateIgnoreReason(item);
                    if (noise.isPresent() && reviewService.autoIgnore(item, noise.get())) ignored++;
                    continue;
                }
                if (group == ReviewGroup.MISSING_HISTORY || isHeldForLaterEvidence(item)) continue;

                Optional<String> why = autoIgnoreReason(item);
                if (why.isEmpty()) why = policyCloseReason(item, group);
                if (why.isEmpty()) why = alreadyImportedStatementRow(user, item);
                if (why.isPresent()) {
                    if (reviewService.autoIgnore(item, why.get())) ignored++;
                    continue;
                }
                if ((group == ReviewGroup.RETRY_PENDING || isRetryableRefund(item)) && item.getParsedPayload() != null) {
                    var result = reviewService.retryBooking(user, item);
                    if (result == EmailReviewService.RetryResult.BOOKED || result == EmailReviewService.RetryResult.ALREADY_RECORDED) booked++;
                }
            } catch (RuntimeException e) {
                log.warn("Review item {} could not be re-evaluated: {}", item.getId(), e.toString());
            }
        }
        Result held = retryHeld(user);
        ignored += held.ignored();
        booked += held.booked();
        int waiting = (int) itemRepo.countByUserIdAndStatus(user.getId(), ReviewStatus.PENDING);
        if (ignored + booked > 0) {
            log.info("Review re-evaluation for user {}: {} closed as not transactions, {} booked on retry, {} still waiting",
                user.getId(), ignored, booked, waiting);
        }
        return new Result(ignored, booked, waiting);
    }


    /**
     * Books again, oldest first, what was held for a record that may have arrived since: a sale held
     * for a missing purchase (the purchase's contract note may have been read in this very sync), a
     * fixed-deposit payout held for its deposit, and an own-account credit held for its outgoing leg.
     * It is the importer's own check that decides, exactly as on the first attempt — a sale is
     * booked only when the units are now there, never forced. A credit still unpaired a week after
     * its date is closed, since it books nothing either way.
     */
    public Result retryHeld(User user) {
        int ignored = 0, booked = 0;
        List<EmailReviewItem> held = new ArrayList<>();
        for (EmailReviewItem item : itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.PENDING)) {
            if (item.getParsedPayload() == null) continue;
            if (ReviewGroup.of(item.getReviewReason()) == ReviewGroup.MISSING_HISTORY || isHeldForLaterEvidence(item)) held.add(item);
        }
        held.sort(java.util.Comparator
            .comparing((EmailReviewItem i) -> i.getTransactionDate(), java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
            .thenComparing(EmailReviewItem::getId));
        for (EmailReviewItem item : held) {
            try {
                Optional<String> family = familyMemberReason(item);
                if (family.isPresent()) {
                    if (reviewService.autoIgnore(item, family.get())) ignored++;
                    continue;
                }
                var result = reviewService.retryBooking(user, item);
                if (result == EmailReviewService.RetryResult.BOOKED || result == EmailReviewService.RetryResult.ALREADY_RECORDED) {
                    booked++;
                } else if (result == EmailReviewService.RetryResult.STILL_HELD && unpairedLongEnough(item)
                        && reviewService.autoIgnore(item, "an own-account transfer received with no outgoing leg recorded after "
                            + UNPAIRED_TRANSFER_DAYS + " days — the credit is not income and books nothing, so there is nothing to add.")) {
                    ignored++;
                } else if (result == EmailReviewService.RetryResult.STILL_HELD
                        && (assumable(item) || isImmediateContractNoteAssumable(user, item))) {
                    // Every source has had its days, or an official broker contract note has only a
                    // small shortfall and no locked/pending contract note is waiting to be unlocked.
                    var assumed = reviewService.retryBooking(user, item, true);
                    if (assumed == EmailReviewService.RetryResult.BOOKED || assumed == EmailReviewService.RetryResult.ALREADY_RECORDED) booked++;
                }
            } catch (RuntimeException e) {
                log.warn("Held review item {} could not be retried: {}", item.getId(), e.toString());
            }
        }
        return new Result(ignored, booked, 0);
    }

    /** The one synthetic item that stands for a bank mandate's unverified SIP debits; it closes itself, nothing re-reads it. */
    static boolean isMandateGapItem(EmailReviewItem item) {
        return item.getGmailMessageId() != null && item.getGmailMessageId().startsWith(SipMandateService.GAP_MESSAGE_PREFIX);
    }

    /** Books redemption confirmations read on an earlier sync, so an "All Free Units" request does not wait for a restart. */
    private void backfillRedemptions(User user) {
        if (redemptionBackfill == null) return;
        try {
            redemptionBackfill.backfillForUser(user);
        } catch (RuntimeException e) {
            log.warn("Redemption backfill for user {} could not run: {}", user.getId(), e.toString());
        }
    }

    private void bookMandateDebits(User user) {
        if (mfRepair == null) return;
        try {
            // Book all evidence-proven mandate debits (after each holding's CAS summary date)
            // automatically and idempotently, without restricting to an arbitrary recency window
            // or requiring app.mf.repair.allow-apply.
            mfRepair.bookRecentMandateDebits(user, null);
        } catch (RuntimeException e) {
            log.warn("Mandate debits for user {} could not be processed: {}", user.getId(), e.toString());
        }
    }

    private static final java.util.regex.Pattern LATER_EVIDENCE = java.util.regex.Pattern.compile(
        "matching outgoing transfer isn't recorded|no open fixed deposit at that bank matches");

    /** An item waiting on a record that a later email or statement may supply, rather than on a person. */
    static boolean isHeldForLaterEvidence(EmailReviewItem item) {
        return item.getParsedPayload() != null && item.getReviewReason() != null && LATER_EVIDENCE.matcher(item.getReviewReason()).find();
    }

    /**
     * A sale short of units, or a deposit payout with no deposit, that has waited {@link #ASSUME_AFTER_DAYS}
     * days for the record it needs. Booked then against a flagged assumed opening position, never silently.
     */
    static boolean assumable(EmailReviewItem item) {
        if (item.getCreatedAt() == null || item.getParsedPayload() == null || item.getReviewReason() == null) return false;
        if (item.getCreatedAt().isAfter(java.time.LocalDateTime.now().minusDays(ASSUME_AFTER_DAYS))) return false;
        ParsedEmail.Type type = payloadType(item);
        String reason = item.getReviewReason().toLowerCase(Locale.ROOT);
        boolean shortSale = (type == ParsedEmail.Type.TRADE_SELL || type == ParsedEmail.Type.MF_REDEEM)
            && ReviewGroup.of(item.getReviewReason()) == ReviewGroup.MISSING_HISTORY && !reason.contains("no holding found")
            && !reason.contains("no matching holding");
        boolean untrackedFd = type == ParsedEmail.Type.DEPOSIT_CLOSE && reason.contains("no open fixed deposit at that bank matches");
        return shortSale || untrackedFd;
    }

    private static final java.util.regex.Pattern BROKER_FIELD = java.util.regex.Pattern.compile("\"broker\"\\s*:\\s*\"([^\"]+)\"");
    private static final java.util.regex.Pattern VERSION_FIELD = java.util.regex.Pattern.compile("\"extractionVersion\"\\s*:\\s*\"([^\"]+)\"");
    private static final java.util.regex.Pattern CONFIDENCE_FIELD = java.util.regex.Pattern.compile("\"extractionConfidence\"\\s*:\\s*([0-9.]+)");

    /**
     * An official broker contract note with only a small shortfall against an existing holding and
     * no locked or unprocessed contract note from that broker waiting to be unlocked: book the
     * assumed opening for the shortfall immediately rather than holding the sale in review.
     */
    boolean isImmediateContractNoteAssumable(User user, EmailReviewItem item) {
        if (item == null || item.getParsedPayload() == null || item.getReviewReason() == null) return false;
        if (payloadType(item) != ParsedEmail.Type.TRADE_SELL) return false;
        if (ReviewGroup.of(item.getReviewReason()) != ReviewGroup.MISSING_HISTORY) return false;
        if (!ParsedEmailImporter.isSmallShortfall(item.getReviewReason())) return false;

        String payload = item.getParsedPayload();
        java.util.regex.Matcher vm = VERSION_FIELD.matcher(payload);
        boolean deterministic = vm.find() && vm.group(1).startsWith("rules:");
        java.util.regex.Matcher bm = BROKER_FIELD.matcher(payload);
        String broker = bm.find() ? bm.group(1) : null;
        java.util.regex.Matcher cm = CONFIDENCE_FIELD.matcher(payload);
        double conf = cm.find() ? Double.parseDouble(cm.group(1)) : 0.0;
        boolean contractSubject = item.getSubject() != null
            && item.getSubject().toLowerCase(Locale.ROOT).contains("contract note");
        boolean officialContractNote = deterministic || (conf >= 0.99 && contractSubject && broker != null && !broker.isBlank());
        if (!officialContractNote) return false;

        return !ParsedEmailImporter.hasPendingBrokerStatement(statementRepo, user.getId(), broker);
    }

    private static final java.util.regex.Pattern FOLIO_FIELD = java.util.regex.Pattern.compile("\"folio(?:_number)?\"\\s*:\\s*\"([^\"]+)\"");

    private static boolean isRetryableRefund(EmailReviewItem item) {
        return item.getParsedPayload() != null && payloadType(item) == ParsedEmail.Type.REFUND
            && item.getReviewReason() != null && item.getReviewReason().toLowerCase(Locale.ROOT).contains("matches no purchase");
    }

    /**
     * A stale statement row whose amount-not-in-line error came from an earlier chunked read, while
     * the row's own printed amount and date are already imported from the same email (e.g. after
     * StatementRowRepair succeeded on another pass whose sibling chunk was incomplete).
     */
    private Optional<String> alreadyImportedStatementRow(User user, EmailReviewItem item) {
        if (item.getGmailMessageId() == null || !isStatementItem(item) || item.getReviewReason() == null) return Optional.empty();
        String r = item.getReviewReason().toLowerCase(Locale.ROOT);
        boolean rowFigureError = r.contains("does not appear in the line it was read from")
            || (r.contains("figures for") && r.contains("could not be found in the email text"));
        if (!rowFigureError) return Optional.empty();
        var rowOpt = com.marketai.gmail.parser.StatementRowRepair.extractRowFigures(item.getEvidence());
        if (rowOpt.isEmpty() || rowOpt.get().date() == null) return Optional.empty();
        var row = rowOpt.get();
        if (expenseRepo != null) {
            for (var e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
                    user.getId(), row.date().minusDays(1), row.date().plusDays(1))) {
                if (item.getGmailMessageId().equals(e.getSourceEmailId())
                        && e.getAmount() != null && e.getAmount().abs().compareTo(row.amount()) == 0) {
                    return Optional.of("already imported from this statement as expense #" + e.getId()
                        + " (₹" + row.amount().stripTrailingZeros().toPlainString() + " on " + e.getExpenseDate() + ").");
                }
            }
        }
        if (incomeRepo != null) {
            for (var i : incomeRepo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(
                    user.getId(), row.date().minusDays(1), row.date().plusDays(1))) {
                if (item.getGmailMessageId().equals(i.getSourceEmailId())
                        && i.getAmount() != null && i.getAmount().abs().compareTo(row.amount()) == 0) {
                    return Optional.of("already imported from this statement as income #" + i.getId()
                        + " (₹" + row.amount().stripTrailingZeros().toPlainString() + " on " + i.getIncomeDate() + ").");
                }
            }
        }
        return Optional.empty();
    }
    private static final java.util.regex.Pattern SCHEME_FIELD = java.util.regex.Pattern.compile("\"(?:scheme_name|fundName)\"\\s*:\\s*\"([^\"]+)\"");
    static final String NOT_YOUR_HOLDING = EmailReviewService.AUTO_IGNORED + "not your holding";

    private static final java.util.regex.Pattern ACCOUNT_FIELD = java.util.regex.Pattern.compile(
        "\"(?:account|account_number|paymentMethod|cardLast4)\"\\s*:\\s*\"([^\"]+)\"");

    /**
     * Whether a review item belongs to a family member (keyed strictly on sender, holder, folio,
     * or bank account — never on scheme name). Family items are closed and never reopened or booked.
     */
    Optional<String> familyMemberReason(EmailReviewItem item) {
        if (item == null || item.getUserId() == null) return Optional.empty();
        String folio = firstMatch(FOLIO_FIELD, item.getExtractedFields(), item.getParsedPayload());
        String account = firstMatch(ACCOUNT_FIELD, item.getExtractedFields(), item.getParsedPayload());
        String body = item.getEvidence();
        if (statementHolders != null) {
            if (item.getGmailMessageId() != null) {
                body = statementHolders.storedBody(item.getUserId(), item.getGmailMessageId()).orElse(body);
            }
            return statementHolders.familyHolderReason(
                item.getUserId(), item.getSender(), item.getSubject(), null, body, folio, account);
        }
        if (excludedAccounts != null) {
            ExcludedAccounts.Scope scope = excludedAccounts.scope(item.getUserId());
            if (scope.coversSender(item.getSender())) {
                return Optional.of("Sent from an excluded family sender — not imported into your portfolio.");
            }
            if (scope.coversTail(folio)) {
                return Optional.of("Folio ending " + ExcludedAccounts.last4Of(folio)
                    + " belongs to a family member — not imported into your portfolio.");
            }
            if (scope.coversTail(account)) {
                return Optional.of("Account ending " + ExcludedAccounts.last4Of(account)
                    + " belongs to a family member — not imported into your portfolio.");
            }
            if (scope.coversText(item.getSubject()) || scope.coversText(body)) {
                String tail = ExcludedAccounts.tailInText(item.getSubject());
                if (tail == null) tail = ExcludedAccounts.tailInText(body);
                return Optional.of("References family account or folio ending " + tail
                    + " — not imported into your portfolio.");
            }
        }
        return Optional.empty();
    }

    private static String firstMatch(java.util.regex.Pattern pattern, String... texts) {
        for (String text : texts) {
            if (text == null) continue;
            java.util.regex.Matcher m = pattern.matcher(text);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    /** Whether the item concerns a folio the user confirmed is theirs. */
    private boolean isConfirmedFolio(EmailReviewItem item) {
        if (confirmedFolios == null || !confirmedFolios.any()) return false;
        if (familyMemberReason(item).isPresent()) return false;
        for (String text : new String[] {item.getExtractedFields(), item.getParsedPayload()}) {
            if (text == null) continue;
            java.util.regex.Matcher scheme = SCHEME_FIELD.matcher(text);
            String fund = scheme.find() ? scheme.group(1) : null;
            java.util.regex.Matcher m = FOLIO_FIELD.matcher(text);
            while (m.find()) if (confirmedFolios.matches(m.group(1), fund)) return true;
        }
        return false;
    }

    /**
     * Items the "not your holding" policy closed for a folio the user has since confirmed are theirs go back in the
     * queue, to be read again and booked against an assumed opening position. Only system closures are reopened.
     */
    int reopenConfirmedFolioClosures(User user) {
        if (confirmedFolios == null || !confirmedFolios.any()) return 0;
        int reopened = 0;
        for (EmailReviewItem item : itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), ReviewStatus.REJECTED)) {
            if (item.getResolutionNote() == null || !item.getResolutionNote().startsWith(NOT_YOUR_HOLDING)) continue;
            if (!isConfirmedFolio(item)) continue;
            if (reviewService.reopenAutoClosed(item, "you confirmed this folio is yours, so its redemption is booked against "
                    + "an assumed opening position instead of being closed as not your holding.")) {
                reopened++;
                storedThisRun.remove(key(user.getId(), item.getGmailMessageId()));
            }
        }
        return reopened;
    }

    private static final java.util.regex.Pattern NO_HOLDING = java.util.regex.Pattern.compile("has no matching holding");
    private static final java.util.regex.Pattern PENDING_PAYMENT = java.util.regex.Pattern.compile(
        "is still pending — accept it once it has gone through");
    private static final java.util.regex.Pattern RATELESS_DEPOSIT = java.util.regex.Pattern.compile(
        "deposit at .* was found but its interest rate could not be read");

    /**
     * Policies that settle an item from its own reason, when nothing more can be learned by reading
     * the email again. Each ends in a closed item with the reason shown, never a question.
     */
    Optional<String> policyCloseReason(EmailReviewItem item, ReviewGroup group) {
        String reason = item.getReviewReason() == null ? "" : item.getReviewReason();
        if (NO_HOLDING.matcher(reason).find() && !isConfirmedFolio(item)) {
            return Optional.of("not your holding — no position in this scheme is held in any of your portfolios (the folio may "
                + "belong to someone else), so there is nothing to reduce. If the folio is yours, import its statement; the fund "
                + "house's statement of account then books the redemption.");
        }
        if (PENDING_PAYMENT.matcher(reason).find()) {
            return Optional.of("a payment that was still pending when the alert was sent — nothing was booked; the bank's debit "
                + "alert or statement books it once it goes through.");
        }
        if (RATELESS_DEPOSIT.matcher(reason).find()) {
            return Optional.of("a deposit listed without its interest rate (statements keep rates in a separate table) — "
                + "informational; the deposit advice, which states the rate, creates the deposit.");
        }
        if (group == ReviewGroup.UNVERIFIED_SENDER && item.getGmailMessageId() != null
                && (storedThisRun.contains(key(item.getUserId(), item.getGmailMessageId()))
                    || rereadThisRun.contains(key(item.getUserId(), item.getGmailMessageId())))) {
            return Optional.of("unverified sender, not imported — the sending domain is not a known bank, broker or registrar, "
                + "and re-reading the email under today's sender list did not change that. Nothing from it was booked.");
        }
        if (group == ReviewGroup.RETRY_PENDING && item.getParsedPayload() == null && item.getCreatedAt() != null
                && item.getCreatedAt().isBefore(java.time.LocalDateTime.now().minusDays(RETRY_LIFETIME_DAYS))
                && "EXTRACTOR_UNAVAILABLE".equals(com.marketai.ai.review.service.ReviewReasonCode.knownCode(reason).orElse(null))) {
            return Optional.of("the extractor could not read this email for " + RETRY_LIFETIME_DAYS + " days of retries, so it "
                + "was closed. \"Retry failed\" reads it again if the reader has changed.");
        }
        return Optional.empty();
    }

    private static boolean unpairedLongEnough(EmailReviewItem item) {
        return item.getReviewReason() != null && item.getReviewReason().contains("matching outgoing transfer isn't recorded")
            && item.getTransactionDate() != null
            && item.getTransactionDate().isBefore(java.time.LocalDate.now().minusDays(UNPAIRED_TRANSFER_DAYS));
    }

    private static final java.util.regex.Pattern STATEMENT_SUBJECT = java.util.regex.Pattern.compile(
        "(?i)\\b(?:e-?)?statement\\b");

    static boolean isStatementItem(EmailReviewItem item) {
        if (item == null) return false;
        if (item.getItemIndex() >= StoredEmailRereader.BODY_INDEX_LIMIT) return true;
        return item.getSubject() != null && STATEMENT_SUBJECT.matcher(item.getSubject()).find();
    }

    /**
     * Why a "may be a duplicate" item is not worth a person's time: a complaint or dispute thread,
     * a tax invoice for a charge that is already recorded, or a monthly bank/card statement row
     * repeating a transaction already captured from an alert or earlier source.
     */
    Optional<String> duplicateIgnoreReason(EmailReviewItem item) {
        if (item.getSubject() != null && NonTransactionalMail.isDisputeThreadSubject(item.getSubject())) {
            return Optional.of("Not a transaction — a complaint, escalation or dispute thread; no payment is stated in it.");
        }
        if (NonTransactionalMail.isInvoiceSubject(item.getSubject())) {
            return Optional.of("a tax invoice for a charge that is already recorded — the invoice moves no money of its own.");
        }
        Optional<String> stmtDup = statementDuplicate(item);
        if (stmtDup.isPresent()) return stmtDup;
        Optional<String> diffModelDup = differentModelDuplicate(item);
        if (diffModelDup.isPresent()) return diffModelDup;
        return strongDuplicate(item);
    }

    /**
     * A re-read by a different model or prompt whose amount and date (±2 days) already match a
     * recorded transaction of the same direction: harmless wording drift, not a new transaction.
     */
    private Optional<String> differentModelDuplicate(EmailReviewItem item) {
        if (item == null || item.getReviewReason() == null) return Optional.empty();
        if (!item.getReviewReason().toLowerCase(Locale.ROOT).contains("was read before by a different model")) {
            return Optional.empty();
        }
        return matchExistingByAmountAndDate(item, "re-read by a different model/prompt matches a record already on file");
    }

    private Optional<String> matchExistingByAmountAndDate(EmailReviewItem item, String suffix) {
        if (item.getAmount() == null || item.getTransactionDate() == null || item.getUserId() == null) {
            return Optional.empty();
        }
        java.time.LocalDate from = item.getTransactionDate().minusDays(ParsedEmailImporter.STATEMENT_DUPLICATE_WINDOW_DAYS);
        java.time.LocalDate to = item.getTransactionDate().plusDays(ParsedEmailImporter.STATEMENT_DUPLICATE_WINDOW_DAYS);
        String type = item.getProposedType() == null ? "" : item.getProposedType().toUpperCase(Locale.ROOT);
        boolean incomeLike = type.contains("INCOME") || type.contains("DIVIDEND") || type.contains("INTEREST")
            || type.contains("SALARY") || type.contains("RENTAL");
        if (!incomeLike && expenseRepo != null) {
            for (var e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(item.getUserId(), from, to)) {
                if (e.getAmount() != null && e.getAmount().abs().compareTo(item.getAmount().abs()) == 0) {
                    return Optional.of("reconciled with expense #" + e.getId() + " — " + suffix + ".");
                }
            }
        }
        if (incomeLike && incomeRepo != null) {
            for (var i : incomeRepo.findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(item.getUserId(), from, to)) {
                if (i.getAmount() != null && i.getAmount().abs().compareTo(item.getAmount().abs()) == 0) {
                    return Optional.of("reconciled with income #" + i.getId() + " — " + suffix + ".");
                }
            }
        }
        return Optional.empty();
    }

    private static final java.util.regex.Pattern RECORD_ID = java.util.regex.Pattern.compile("\\((expense|income) #(\\d+)\\)");
    private static final java.util.regex.Pattern IDENTICAL = java.util.regex.Pattern.compile("identical transaction \\(([^)]{3,160})\\)");

    /**
     * Monthly bank and credit-card statements naturally repeat transactions already captured from
     * daily alerts. When a statement-sourced duplicate suspect matches an already-recorded
     * transaction (either explicitly identified in the importer's reason or present in the ledger
     * within ±2 days with the same amount and compatible direction), close it immediately.
     */
    private Optional<String> statementDuplicate(EmailReviewItem item) {
        if (!isStatementItem(item) || item.getReviewReason() == null) return Optional.empty();
        java.util.regex.Matcher id = RECORD_ID.matcher(item.getReviewReason());
        if (id.find()) {
            return Optional.of("reconciled with " + id.group(1) + " #" + id.group(2)
                + " — monthly statement repeats a transaction already recorded from another source.");
        }
        java.util.regex.Matcher same = IDENTICAL.matcher(item.getReviewReason());
        if (same.find()) {
            return Optional.of("reconciled with an identical transaction (" + same.group(1)
                + ") — monthly statement repeats a transaction already recorded from another email.");
        }
        return matchExistingByAmountAndDate(item, "monthly statement repeats a transaction already recorded within ±2 days");
    }

    /**
     * A duplicate the importer itself flagged — same amount, same day, same counterparty or reference as a
     * record from another email — is closed as a duplicate of that record once a statement has had
     * {@link #DUPLICATE_GRACE_DAYS} days to say otherwise. Nothing is lost: the record it duplicates stays,
     * the item says which, and a genuinely separate payment can still be added by hand.
     */
    private Optional<String> strongDuplicate(EmailReviewItem item) {
        if (item.getReviewReason() == null || item.getCreatedAt() == null) return Optional.empty();
        if (item.getCreatedAt().isAfter(java.time.LocalDateTime.now().minusDays(DUPLICATE_GRACE_DAYS))) return Optional.empty();
        java.util.regex.Matcher id = RECORD_ID.matcher(item.getReviewReason());
        java.util.regex.Matcher same = IDENTICAL.matcher(item.getReviewReason());
        String of = id.find() ? id.group(1) + " #" + id.group(2)
            : same.find() ? "an identical transaction (" + same.group(1) + ")" : "a record already on file";
        return Optional.of("duplicate of " + of + " — same amount, day and counterparty as a record from another source, "
            + "and no statement showed it to be a separate payment. If it was separate, add it by hand.");
    }

    private static final java.util.regex.Pattern DOC_RULE_NOTE = java.util.regex.Pattern.compile("document rule #(\\d+)\\)");

    /**
     * Puts back what a learned rule or a parser-gap grouping had closed, once the rule is forgotten or the gap is
     * settled, so those items are read again under what is known now.
     */
    int reopenWithdrawnClosures(User user) {
        int reopened = 0;
        try {
            if (docKindRules != null) {
                for (EmailReviewItem item : itemRepo.findByUserIdAndStatusAndResolutionNoteContaining(user.getId(), ReviewStatus.REJECTED, "document rule #")) {
                    java.util.regex.Matcher m = DOC_RULE_NOTE.matcher(item.getResolutionNote());
                    if (m.find() && !docKindRules.stillApplies(user.getId(), Long.valueOf(m.group(1)))
                            && reviewService.reopenAutoClosed(item, "the rule that closed it was forgotten")) {
                        storedThisRun.remove(key(user.getId(), item.getGmailMessageId()));
                        reopened++;
                    }
                }
            }
            if (parserGaps != null) {
                for (EmailReviewItem item : itemRepo.findByUserIdAndStatusAndResolutionNoteContaining(user.getId(), ReviewStatus.REJECTED,
                        com.marketai.learning.ParserGapService.NOTE_MARK)) {
                    if (parserGaps.isSettled(user.getId(), item.getResolutionNote())
                            && reviewService.reopenAutoClosed(item, "the item it was grouped under has been decided")) {
                        storedThisRun.remove(key(user.getId(), item.getGmailMessageId()));
                        reopened++;
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("Closed items could not be reopened for user {}: {}", user.getId(), e.toString());
        }
        return reopened;
    }

    /** Why this pending item is not a transaction, when the rules now say it is not. */
    Optional<String> autoIgnoreReason(EmailReviewItem item) {
        if (docKindRules != null) {
            Optional<String> learned = docKindRules.reasonFor(item.getUserId(), item.getSender(), item.getSubject());
            if (learned.isPresent()) return learned;
        }
        ParsedEmail.Type type = payloadType(item);
        boolean investment = type != null && INVESTMENT_TYPES.contains(type);
        String reason = item.getReviewReason() == null ? "" : item.getReviewReason();
        String evidence = item.getEvidence() == null ? "" : item.getEvidence();

        if (!investment) {
            String body = evidence + (item.getAmount() != null ? " Rs " + item.getAmount().toPlainString() : "");
            Optional<String> notTxn = NonTransactionalMail.reasonFor(item.getSender(), item.getSubject(), body);
            if (notTxn.isPresent()) return notTxn;
        }
        String r = reason.toLowerCase(Locale.ROOT);
        boolean inventedAmount = r.contains("does not appear in the line it was read from")
            || (r.contains("figures for") && r.contains("could not be found in the email text"));
        if (inventedAmount && !EmailLLMParserService.statesAnyAmount(evidence)) {
            return Optional.of("the extractor reported an amount that no line of the email states, and the email states no "
                + "other amount — nothing usable to book.");
        }
        if (r.contains("a credit card bill payment received on the card")) {
            String line = ((item.getCounterparty() == null ? "" : item.getCounterparty() + " ") + evidence).toLowerCase(Locale.ROOT);
            if (EmailLLMParserService.isCardBillPaymentCredit(line)) {
                return Optional.of("a credit card bill payment received on the card — a transfer between your accounts, not income.");
            }
        }
        if (r.contains("a refund of an earlier purchase")) {
            if (EmailLLMParserService.isTaxRefund(evidence)) {
                return Optional.of("an income tax refund — return of excess tax paid, not new taxable income or a merchant purchase refund.");
            }
            Optional<String> matchedPurchase = matchedPurchaseForUnclassifiedRefund(item, reason, evidence);
            if (matchedPurchase.isPresent()) return matchedPurchase;
        }
        return Optional.empty();
    }

    private static final java.util.regex.Pattern REFUND_REASON_AMOUNT = java.util.regex.Pattern.compile("₹\\s*([\\d,]+(?:\\.\\d+)?)");

    /**
     * For a legacy "A refund of an earlier purchase — not income. (₹X)" review item with no payload:
     * if the user already has a matching purchase in {@code expenses} within the prior 120 days of
     * at least that amount (matching party name when one is present), close it as reconciled.
     */
    private Optional<String> matchedPurchaseForUnclassifiedRefund(EmailReviewItem item, String reason, String evidence) {
        if (expenseRepo == null || item.getUserId() == null) return Optional.empty();
        java.math.BigDecimal amount = item.getAmount();
        if (amount == null) {
            java.util.regex.Matcher m = REFUND_REASON_AMOUNT.matcher(reason);
            if (m.find()) {
                try { amount = new java.math.BigDecimal(m.group(1).replace(",", "")); } catch (NumberFormatException ignored) { }
            }
        }
        if (amount == null || amount.signum() <= 0) return Optional.empty();
        java.time.LocalDate date = item.getTransactionDate();
        if (date == null) {
            var row = com.marketai.gmail.parser.StatementRowRepair.extractRowFigures(evidence);
            if (row.isPresent()) date = row.get().date();
        }
        if (date == null) return Optional.empty();
        String party = item.getCounterparty();
        for (var e : expenseRepo.findByUserIdAndExpenseDateBetweenOrderByExpenseDateDesc(
                item.getUserId(), date.minusDays(ParsedEmailImporter.REFUND_LOOKBACK_DAYS), date)) {
            if (e.getAmount() == null || e.getAmount().signum() <= 0 || e.getRefundOfExpenseId() != null) continue;
            if (e.getCategory() == com.marketai.expense.entity.ExpenseCategory.ACCOUNT_TRANSFER) continue;
            if (e.getAmount().compareTo(amount) < 0) continue;
            if (party != null && !party.isBlank() && !com.marketai.common.ledger.PartyNames.anySame(
                    new String[]{party}, new String[]{e.getMerchant(), e.getDescription()})) continue;
            if (party == null || party.isBlank()) {
                if (e.getAmount().compareTo(amount) != 0) continue;
            }
            return Optional.of("reconciled with existing purchase expense #" + e.getId()
                + " (₹" + e.getAmount().stripTrailingZeros().toPlainString() + " on " + e.getExpenseDate() + ").");
        }
        return Optional.empty();
    }

    private static ParsedEmail.Type payloadType(EmailReviewItem item) {
        String payload = item.getParsedPayload();
        if (payload == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"type\"\\s*:\\s*\"([A-Z_]+)\"").matcher(payload);
        if (!m.find()) return null;
        try {
            return ParsedEmail.Type.valueOf(m.group(1));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Emails whose waiting items a better reader might now settle. The sync reads these again
     * from Gmail even though they were handled before — an email that booked some of its lines
     * and queued the rest would otherwise never be read twice.
     */
    public List<String> pendingRereadIds(Long userId) {
        List<String> ids = new ArrayList<>();
        for (EmailReviewItem item : itemRepo.findByUserIdAndStatusOrderByCreatedAtDesc(userId, ReviewStatus.PENDING)) {
            if (item.getGmailMessageId() == null || ids.size() >= MAX_REREADS_PER_SYNC) continue;
            ReviewGroup group = ReviewGroup.of(item.getReviewReason());
            if (group == ReviewGroup.DUPLICATE_SUSPECT || group == ReviewGroup.MISSING_HISTORY
                    || isHeldForLaterEvidence(item) || isMandateGapItem(item)) continue;
            if (rereadThisRun.contains(key(userId, item.getGmailMessageId())) || ids.contains(item.getGmailMessageId())) continue;
            ids.add(item.getGmailMessageId());
        }
        return ids;
    }

    /** Records that the sync has read this email again, so it is not read again until the next start. */
    public void markReread(Long userId, String gmailMessageId) {
        if (userId != null && gmailMessageId != null) rereadThisRun.add(key(userId, gmailMessageId));
    }

    private static String key(Long userId, String gmailMessageId) {
        return userId + ":" + gmailMessageId;
    }
}
