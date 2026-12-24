package com.marketai.gmail.service;

import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.model.Message;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.dto.GmailSyncResult;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates a Gmail sync. Every fetched email — with or without a PDF attachment — is handed
 * to {@link EmailLLMParserService}, the single LLM-based replacement for what used to be an
 * 18-parser regex cascade plus two separate AI fallbacks
 * ({@code EmailIntelAgent}/{@code AiEmailExtractor}). This class owns only the things that are
 * genuinely about *syncing* — fetching, dedup/retry bookkeeping, exclusion filters, PDF
 * attachment queueing — and delegates every parsing/extraction/import decision to that service.
 */
@Service
@RequiredArgsConstructor
public class GmailSyncService {

    private static final Logger log = LoggerFactory.getLogger(GmailSyncService.class);
    /** Returned when the user's mailbox is already being synced; the job runner requeues on it
     *  rather than counting it as a failed attempt. */
    public static final String SYNC_IN_PROGRESS = "A sync is already in progress. Please wait for it to complete.";
    /** Returned when the application began shutting down mid-batch; nothing unprocessed was
     *  touched, so the job runner requeues it rather than counting a failed attempt. */
    public static final String SYNC_INTERRUPTED = "Sync interrupted by application shutdown.";

    private final GmailTokenRepository tokenRepo;
    private final ProcessedEmailRepository processedRepo;
    private final GmailClientService gmailClient;
    private final UserRepository userRepo;
    private final PendingPdfRepository pendingPdfRepo;
    private final ExcludedSenderRepository excludedSenderRepo;
    private final PdfImportService pdfImportService;
    private final com.marketai.ai.review.service.EmailReviewService emailReviewService;
    private final com.marketai.ai.review.service.ReviewRuleService reviewRuleService;
    private final FinancialSenderService financialSenderService;
    private final EmailLLMParserService emailLlmParserService;
    private final com.marketai.document.classify.SubjectPatternStage subjectPatternStage;
    private final com.marketai.sync.service.SyncLockService syncLockService;
    private final com.marketai.gmail.ledger.FinancialEventLedger ledger;
    private final com.marketai.gmail.ledger.EmailManifestService manifestService;
    private com.marketai.ai.llm.LlmService llmService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.sync.service.ShutdownSignal shutdown;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DepositoryMovementService depositoryMovements;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.gmail.holder.LockedStatementHolderService statementHolders;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.document.service.DocumentLifecycleRecorder documentLifecycle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLlmService(com.marketai.ai.llm.LlmService llmService) { this.llmService = llmService; }

    private ReviewReevaluationService reviewReevaluation;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReviewReevaluation(ReviewReevaluationService reviewReevaluation) { this.reviewReevaluation = reviewReevaluation; }

    private com.marketai.ai.client.GeminiClient geminiClient;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGeminiClient(com.marketai.ai.client.GeminiClient geminiClient) { this.geminiClient = geminiClient; }

    /**
     * Re-reading an email already on record is only worth it with the model it was queued for.
     * With Gemini's daily quota spent, every retry fell back to the local model and re-made the
     * same uncertain reading — hundreds of slow calls that changed nothing. Those wait for the reset.
     */
    private boolean holdRetriesForGemini() {
        if (geminiClient == null || llmService == null) return false;
        // Held only while every Gemini model the extraction can use (Flash, then Flash-Lite) is spent.
        java.util.List<String> models = llmService.geminiModelsFor(com.marketai.ai.llm.LlmTask.EMAIL_EXTRACTION);
        return !models.isEmpty() && models.stream().allMatch(geminiClient::dailyQuotaSpent);
    }

    /** Beyond this a text attachment is not sent to the extractor (25 extraction calls); it is flagged instead. */
    static final int MAX_TEXT_ATTACHMENT_CHARS = 200_000;

    // Sender domain, e.g. "no-reply@mstock.com" -> "mstock.com" — the key used to save/reuse
    // a statement password, since a given institution's statements always come from the same
    // domain regardless of which specific account they belong to.
    private static String providerKeyOf(String from) {
        if (from == null) return null;
        int at = from.lastIndexOf('@');
        if (at < 0) return null;
        String domain = from.substring(at + 1).replaceAll("[>\\s]", "").toLowerCase();
        return domain.isEmpty() ? null : domain;
    }

    private static final String EXCLUDED_BY = "Matches the excluded sender/pattern \"";
    private static final String UNKNOWN_SENDER = "Not a bank, broker or fund house this app reads";

    /**
     * Gives a second attachment with the same name ("statement.pdf" twice) a name of its own,
     * "statement (2).pdf". PDFs are kept per (email, name), so the second was taken for the first,
     * logged as already processed and never read.
     */
    static List<GmailClientService.PdfAttachmentRef> distinctNames(List<GmailClientService.PdfAttachmentRef> refs) {
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        List<GmailClientService.PdfAttachmentRef> out = new ArrayList<>();
        for (GmailClientService.PdfAttachmentRef r : refs) {
            String name = r.filename == null ? "attachment" : r.filename;
            int n = seen.merge(name.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
            if (n == 1) { out.add(r); continue; }
            int dot = name.lastIndexOf('.');
            String renamed = dot > 0 ? name.substring(0, dot) + " (" + n + ")" + name.substring(dot) : name + " (" + n + ")";
            out.add(new GmailClientService.PdfAttachmentRef(r.attachmentId, renamed));
        }
        return out;
    }

    /** The first exclusion pattern the text contains, or null. */
    private static String firstMatch(String text, List<String> patterns) {
        if (text == null) return null;
        String lower = text.toLowerCase();
        for (String p : patterns) if (p != null && !p.isBlank() && lower.contains(p.toLowerCase())) return p;
        return null;
    }

    /**
     * An excluded email stays excluded while the pattern that excluded it is still set; once it's
     * removed the email is read on the next sync. Rows recorded before the pattern was kept stay
     * excluded while any pattern is set.
     */
    static boolean stillExcluded(ProcessedEmail e, List<String> patterns) {
        String s = e.getResultSummary();
        if (s != null && s.startsWith(EXCLUDED_BY) && s.endsWith("\"")) {
            String p = s.substring(EXCLUDED_BY.length(), s.length() - 1);
            return patterns.stream().anyMatch(x -> x != null && x.equalsIgnoreCase(p));
        }
        return !patterns.isEmpty();
    }

    /** Skipped only because its sender wasn't one read — read again once the sender is added. */
    static boolean skippedAsUnknownSender(ProcessedEmail e) {
        return e.getResultSummary() != null && e.getResultSummary().startsWith(UNKNOWN_SENDER);
    }

    public GmailSyncResult syncForUser(Long userId) {
        return syncForUser(userId, "14d");
    }

    public GmailSyncResult syncForUser(Long userId, String lookbackPeriod) {
        return syncForUser(userId, lookbackPeriod, null);
    }

    /**
     * @param beforeSync bookkeeping reset to run once the lock is held (see
     *                   {@link GmailResyncResetService}) — never before, or a re-sync refused
     *                   because another sync is running would still have wiped state
     */
    public GmailSyncResult syncForUser(Long userId, String lookbackPeriod, Runnable beforeSync) {
        var lock = syncLockService.tryAcquire(userId);
        if (lock.isEmpty()) {
            log.warn("Sync already in progress for user {} — skipping", userId);
            return emptyResult(SYNC_IN_PROGRESS);
        }
        try (var held = lock.get()) {
            if (beforeSync != null) beforeSync.run();
            return doSyncForUser(userId, lookbackPeriod, null);
        }
    }

    /**
     * Processes an explicit set of message ids instead of re-scanning a date window — the
     * incremental path, where Gmail's history API has already told us exactly what is new.
     *
     * Everything downstream (extraction, dedup, review queue) is identical; only how the message
     * list is obtained differs.
     */
    public GmailSyncResult syncSpecificMessages(Long userId, List<String> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return emptyResult(null);
        }
        var lock = syncLockService.tryAcquire(userId);
        if (lock.isEmpty()) {
            log.warn("Sync already in progress for user {} — skipping", userId);
            return emptyResult(SYNC_IN_PROGRESS);
        }
        try (var held = lock.get()) {
            return doSyncForUser(userId, null, messageIds);
        }
    }

    /** Card statement emails: Gmail matches these subject words in any order. */
    public static final String CARD_STATEMENT_QUERY = "subject:(credit card statement)";
    /** Two statement cycles and a little more. */
    public static final String CARD_STATEMENT_WINDOW = "75d";

    /**
     * Fetches the credit card statement emails of the last {@code lookbackPeriod} — the regular
     * sync looks back only 14 days, so statements from before the first sync were never read.
     * Emails already handled are recognised by id and not read again.
     */
    public GmailSyncResult backfillCardStatements(Long userId, String lookbackPeriod) {
        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        if (token == null) return emptyResult("Gmail not connected — please connect your Gmail account first.");
        List<String> ids;
        try {
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken(),
                (newAccessToken, newRefreshToken, expiresIn) -> {
                    token.setAccessToken(newAccessToken);
                    if (newRefreshToken != null) token.setRefreshToken(newRefreshToken);
                    token.setExpiresAt(LocalDateTime.now().plusSeconds(expiresIn != null ? expiresIn : 3600));
                    tokenRepo.save(token);
                });
            ids = gmailClient.listMessageIds(gmail, lookbackPeriod, CARD_STATEMENT_QUERY).ids();
        } catch (Exception e) {
            log.warn("Card statement search failed for user {}: {}", userId, e.getMessage());
            return emptyResult("Could not search Gmail for card statements: " + e.getMessage());
        }
        log.info("Card statement backfill for user {}: {} email(s) in the last {}", userId, ids.size(), lookbackPeriod);
        if (ids.isEmpty()) {
            GmailSyncResult none = emptyResult(null);
            none.getSummaries().add("No credit card statement emails in the last " + lookbackPeriod + ".");
            return none;
        }
        return syncSpecificMessages(userId, ids);
    }

    /**
     * @param explicitMessageIds when non-null, exactly these messages are processed and the
     *                           date-window scan is skipped entirely.
     */
    /** ProcessedEmail.type for an email that was read in full and holds nothing to book. */
    static final String NO_TRANSACTION = "NO_TRANSACTION";

    private GmailSyncResult doSyncForUser(Long userId, String lookbackPeriod, List<String> explicitMessageIds) {
        GmailToken token = tokenRepo.findByUserId(userId).orElse(null);
        if (token == null) return emptyResult("Gmail not connected — please connect your Gmail account first.");

        User user = userRepo.findById(userId).orElse(null);
        if (user == null) return emptyResult("User account not found.");

        int imported = 0, skipped = 0, failed = 0;
        int totalEmails = 0, totalAttachments = 0, totalTransactionsFound = 0, duplicatesSkipped = 0;
        int queuedForReview = 0, conflicts = 0, deferredRetries = 0;
        BOOKKEEPING_FAILURES.get()[0] = 0;
        com.marketai.gmail.ledger.FinancialEventLedger.resetFailures();
        LocalDateTime runStart = LocalDateTime.now();
        List<String> summaries = new ArrayList<>();
        List<GmailSyncResult.SyncLogEntry> logEntries = new ArrayList<>();
        List<String> actionItems = new ArrayList<>();
        String syncError = null;

        try {
            Gmail gmail = gmailClient.buildGmailService(token.getAccessToken(), token.getRefreshToken(),
                (newAccessToken, newRefreshToken, expiresIn) -> {
                    log.info("Google auto-refreshed access token for user {} — persisting to DB", userId);
                    token.setAccessToken(newAccessToken);
                    if (newRefreshToken != null) token.setRefreshToken(newRefreshToken);
                    token.setExpiresAt(LocalDateTime.now().plusSeconds(expiresIn != null ? expiresIn : 3600));
                    tokenRepo.save(token);
                });

            // Ids first, bodies later: a message already fully handled is recognised from its id
            // alone and never downloaded again, so a large backfill costs one fetch per new email.
            // What is already waiting in the review queue is looked at again under today's rules:
            // what is plainly not a transaction is closed, failed auto-saves are booked again, and
            // the emails behind what remains are read again below.
            java.util.Set<String> rereadForReview = new java.util.LinkedHashSet<>();
            if (reviewReevaluation != null) {
                try {
                    ReviewReevaluationService.Report rechecked = reviewReevaluation.reevaluate(user, false);
                    if (rechecked.resolvedTotal() > 0) {
                        summaries.add(rechecked.resolvedTotal() + " review item(s) settled automatically ("
                            + rechecked.autoResolved() + "), " + rechecked.stillOpen() + " still open");
                    }
                    if (explicitMessageIds == null) rereadForReview.addAll(reviewReevaluation.pendingRereadIds(userId));
                } catch (Exception e) {
                    log.warn("Review re-evaluation failed for user {}: {}", userId, e.getMessage());
                }
            }

            List<String> messageIds;
            try {
                if (explicitMessageIds != null) {
                    // Incremental path: Gmail's history API already told us precisely what is new.
                    messageIds = explicitMessageIds;
                } else {
                    GmailClientService.MessageIdList listed = gmailClient.listMessageIds(gmail, lookbackPeriod,
                        financialSenderService.gmailFromClause(userId));
                    messageIds = listed.ids();
                    if (listed.truncated()) {
                        actionItems.add("More than " + GmailClientService.MESSAGE_ID_SAFETY_CAP
                            + " emails in the last " + lookbackPeriod + " — the oldest were not scanned. "
                            + "Sync a shorter window first, then extend it.");
                    }
                }
            } catch (com.google.api.client.http.HttpResponseException httpEx) {
                // An expired or revoked refresh token surfaces as a 400 invalid_grant from Google's
                // token endpoint, not a 401 — the same "reconnect" case, and retrying cannot help.
                boolean invalidGrant = httpEx.getStatusCode() == 400
                    && String.valueOf(httpEx.getContent()).contains("invalid_grant");
                if (httpEx.getStatusCode() == 401 || invalidGrant) {
                    return emptyResult("Gmail token expired. Please disconnect and reconnect your Gmail account.");
                }
                throw httpEx;
            }
            // Card statements come once a month, so a 14-day window (or one history page) misses
            // most of them. Every sync also takes in the statement emails of the last 75 days;
            // those already handled are recognised by id below and cost nothing more.
            try {
                java.util.LinkedHashSet<String> withStatements = new java.util.LinkedHashSet<>(messageIds);
                withStatements.addAll(gmailClient.listMessageIds(gmail, CARD_STATEMENT_WINDOW, CARD_STATEMENT_QUERY).ids());
                messageIds = new ArrayList<>(withStatements);
            } catch (Exception e) {
                log.warn("Card statement search skipped for user {}: {}", userId, e.getMessage());
            }

            if (!rereadForReview.isEmpty()) {
                java.util.LinkedHashSet<String> withReview = new java.util.LinkedHashSet<>(messageIds);
                withReview.addAll(rereadForReview);
                messageIds = new ArrayList<>(withReview);
            }

            List<String> excludedPatterns = new ArrayList<>();
            for (ExcludedSender es : excludedSenderRepo.findByUserIdOrderByCreatedAtDesc(userId)) {
                excludedPatterns.add(es.getPattern());
            }

            boolean interrupted = false;
            for (String msgId : messageIds) {
                if (shutdownInProgress(null)) {
                    interrupted = true;
                    break;
                }
                totalEmails++;
                // Every message below is independent. A bug or unexpected exception on ONE
                // email (a malformed attachment, an LLM response the router couldn't parse,
                // etc.) must not abort the rest of this sync run and leave every message after
                // it in the batch unprocessed until the next scheduled/manual sync — this catch
                // is the backstop for exactly that. Known, expected failure points already have
                // their own inner try/catch (PDF auto-unlock, bulk unlock) and are unaffected.
                try {
                emailReviewService.beginReread();
                com.marketai.ai.llm.LlmService.beginTrace();
                ProcessedEmail existing = processedRepo.findByUserIdAndGmailMessageId(userId, msgId).orElse(null);
                if (existing != null) {
                    // Only two outcomes are genuinely terminal: a completed import, and a sender
                    // the user deliberately excluded. Everything else — FAILED (transient error),
                    // SKIPPED/UNKNOWN (nothing extracted at the time — an improved model or a
                    // recovered LLM should get another chance), and REVIEW/REVIEW_REQUIRED
                    // (sender-trust hold-back or low-confidence classification — re-running is
                    // safe because EmailReviewService.enqueue() is a no-op once the user has
                    // resolved the item) must be retried on every sync, or the underlying
                    // transaction is silently and permanently dropped. A PDF already queued for
                    // password resolution keeps its own retry lifecycle in PendingPdf, so it is
                    // not re-queued here.
                    // A SKIPPED row created when this email was queued for human review stays
                    // SKIPPED forever even after the review item is resolved — decide() only
                    // updates EmailReviewItem, never this row (see EmailReviewService.decide()).
                    // Without checking the review queue directly, an already-judged email would
                    // be re-fetched and re-parsed on every sync indefinitely.
                    // NO_TRANSACTION is a completed read that found nothing to book — repeating the
                    // same LLM calls on every sync would only cost time on a full-mailbox backfill.
                    // A depository notice read before its movements were kept is read once more,
                    // by rules alone, so the reconciliation can check the trades against it.
                    boolean depositoryUnkept = depositoryMovements != null && !"IMPORTED".equals(existing.getStatus())
                        && EmailLLMParserService.isDepositoryMovementNotice(
                            com.marketai.document.classify.ClassificationCandidate.email(existing.getSender(), existing.getSubject(), null).senderDomain(),
                            existing.getSubject())
                        && !depositoryMovements.recorded(userId, msgId);
                    boolean permanentlyResolved = !depositoryUnkept && ("IMPORTED".equals(existing.getStatus())
                        || "GONE".equals(existing.getStatus())
                        || "DELETED".equals(existing.getType())
                        || ("EXCLUDED".equals(existing.getType()) && stillExcluded(existing, excludedPatterns))
                        || (NO_TRANSACTION.equals(existing.getType()) && !worthRereading(existing)
                            && !(skippedAsUnknownSender(existing) && financialSenderService.allows(userId, existing.getSender())))
                        || "PendingPdf".equals(existing.getMatchedParser())
                        || ("SKIPPED".equals(existing.getStatus()) && emailReviewService.isFullyResolved(userId, msgId)));
                    // An email that booked some lines and queued the rest is complete as far as the
                    // sync is concerned; one the review queue still asks about is read once more.
                    boolean readAgainForReview = rereadForReview.contains(msgId) && !"EXCLUDED".equals(existing.getType())
                        && !"GONE".equals(existing.getStatus()) && !"DELETED".equals(existing.getType())
                        && !"PendingPdf".equals(existing.getMatchedParser());
                    if (permanentlyResolved && !readAgainForReview) {
                        skipped++;
                        duplicatesSkipped++;
                        continue;
                    }
                    if (!depositoryUnkept && holdRetriesForGemini()) {
                        deferredRetries++;
                        skipped++;
                        continue;
                    }
                    // saveProcessed() below updates this same row rather than inserting a new one
                    // (the (user_id, gmail_message_id) unique constraint would otherwise reject it).
                    log.info("Retrying previously unresolved email {} for user {} (status={})",
                        msgId, userId, existing.getStatus());
                }
                // A forwarded/resent email gets a NEW Gmail message id, so this check alone
                // won't catch it — but ParsedEmailImporter's own content-keyed checks
                // (isDuplicateTrade/isDuplicateIncome/isDuplicateExpense, FD/RD bank+amount+date)
                // still refuse to double-book the actual financial record regardless of message
                // id, which is what actually matters for correctness.

                // A fetch failure (message deleted meanwhile, transient API error) lands in the
                // per-message catch below and is recorded as FAILED, so it is retried next sync
                // rather than silently skipped as before.
                Message message = gmailClient.getMessage(gmail, msgId);
                if (reviewReevaluation != null && rereadForReview.contains(msgId)) reviewReevaluation.markReread(userId, msgId);
                String from    = gmailClient.getFrom(message);
                String subject = gmailClient.getSubject(message);
                String body    = gmailClient.getBodyText(message);
                List<String> steps = new ArrayList<>();
                steps.add("Fetched email from Gmail");

                String excludedBy = firstMatch(from + " " + subject + " " + body, excludedPatterns);
                if (excludedBy != null) {
                    steps.add("Matched excluded sender/pattern filter — skipped");
                    saveProcessed(userId, msgId, "EXCLUDED", "SKIPPED", EXCLUDED_BY + excludedBy + "\"", from, null);
                    logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                        .gmailMessageId(msgId).sender(from).subject(subject)
                        .status("EXCLUDED").detail("Matches excluded sender filter")
                        .pipelineSteps(steps).build());
                    skipped++;
                    continue;
                }

                // Only banks, brokers, depositories, registrars and fund houses are read. The Gmail
                // search already asks for just those; this also covers the incremental path, which
                // is handed every new message id.
                if (!financialSenderService.allows(userId, from)) {
                    String summary = UNKNOWN_SENDER + " — skipped: " + subject;
                    steps.add(summary);
                    saveProcessed(userId, msgId, NO_TRANSACTION, "SKIPPED", summary, from, RULES, subject, null);
                    logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                        .gmailMessageId(msgId).sender(from).subject(subject)
                        .status("SKIPPED").detail(summary).pipelineSteps(steps).build());
                    skipped++;
                    continue;
                }

                if (isNonFinancialSender(from) && gmailClient.findPdfAttachments(message).isEmpty()) {
                    String summary = "Social, job or course notification — not read for transactions: " + subject;
                    steps.add(summary);
                    saveProcessed(userId, msgId, NO_TRANSACTION, "SKIPPED", summary, from, RULES, subject, null);
                    logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                        .gmailMessageId(msgId).sender(from).subject(subject)
                        .status("SKIPPED").detail(summary).pipelineSteps(steps).build());
                    skipped++;
                    continue;
                }

                // Check for PDF attachments — even when body extraction may succeed on its own,
                // also try PDFs if the email has them (contract notes/statements often carry
                // detail only present in the PDF, not the email body summary).
                List<GmailClientService.PdfAttachmentRef> pdfRefs = distinctNames(gmailClient.findPdfAttachments(message));
                boolean queuedPdf = false;
                // Classified once per email: it serves both the password hint and the body's sender check.
                EmailLLMParserService.Classification bodyClassification = null;
                if (!pdfRefs.isEmpty()) {
                    totalAttachments += pdfRefs.size();
                    steps.add("Found " + pdfRefs.size() + " document attachment(s)");
                    for (GmailClientService.PdfAttachmentRef pdf : pdfRefs) {
                        // Look up by filename, not attachmentId — Gmail can return a different
                        // attachmentId for the same physical attachment on repeated fetches,
                        // which previously defeated this dedup check entirely and spawned a
                        // fresh PendingPdf (and a fresh import attempt) on every resync.
                        PendingPdf existingPdf = pendingPdfRepo.findByUserIdAndGmailMessageIdAndFilename(userId, msgId, pdf.filename).orElse(null);
                        if (existingPdf != null) {
                            // A scan parked as unreadable is retried only once an image-capable model
                            // is configured — otherwise it would be downloaded again every sync.
                            boolean retryScan = "NEEDS_OCR".equals(existingPdf.getStatus()) && pdfImportService.canReadScans();
                            // A contract note the model read is read once more by its fixed parser:
                            // the fills the model could not confirm are booked, the ones it booked
                            // are recognised, and its review questions are cleared.
                            boolean rereadByRules = PdfImportService.dueRereadByRules(existingPdf);
                            if (retryScan || rereadByRules || "NEEDS_PASSWORD".equals(existingPdf.getStatus()) || "PASSWORD_FAILED".equals(existingPdf.getStatus()) || ("FAILED".equals(existingPdf.getStatus()) && PdfImportService.dueRetry(existingPdf))) {
                                steps.add("PDF " + pdf.filename + " — retrying (" + existingPdf.getStatus() + ")");
                                try {
                                    pdfImportService.tryAutoUnlock(userId, existingPdf);
                                    PendingPdf refreshed = pendingPdfRepo.findById(existingPdf.getId()).orElse(existingPdf);
                                    if ("IMPORTED".equals(refreshed.getStatus())) {
                                        steps.add("Auto-unlocked on retry: " + refreshed.getResultSummary());
                                    } else if ("IN_REVIEW".equals(refreshed.getStatus())) {
                                        steps.add("Read on retry, held for review: " + refreshed.getResultSummary());
                                    } else {
                                        steps.add("Still locked — no matching saved password found");
                                    }
                                } catch (Exception e) {
                                    steps.add("Auto-unlock retry failed: " + e.getMessage());
                                    actionItems.add("Statement " + pdf.filename + " could not be opened on retry: " + e.getMessage());
                                }
                            } else {
                                steps.add("PDF " + pdf.filename + " already processed — skipping");
                            }
                            queuedPdf = true; // keeps the email tied to its PDF's own lifecycle
                            continue;
                        }
                        String providerKey = providerKeyOf(from);

                        // Classify once (subject/body only — the attachment is still encrypted)
                        // to learn which PasswordStrategy this issuer's statements use. The model
                        // never sees or produces PAN/DOB/a password — only the strategy name,
                        // which PdfImportService later resolves deterministically against the
                        // user's stored identity. A hint that doesn't map to a known strategy
                        // (see EmailLLMParserService#mapPasswordHint) is stored as null — fail
                        // safe, no password guess.
                        if (bodyClassification == null) {
                            bodyClassification = emailLlmParserService.classify(userId, msgId, from, subject, body);
                        }
                        EmailLLMParserService.Classification cls = bodyClassification;
                        String hint = cls.passwordHintType() != null ? cls.passwordHintType().name()
                            : pdfImportService.findKnownHint(userId, providerKey);

                        // Best-effort subject-line classification, so password learning can
                        // tell a card statement apart from a bank statement from the same
                        // sender domain instead of assuming one password fits every statement
                        // kind that institution ever sends.
                        String documentType = subjectPatternStage
                            .classify(com.marketai.document.classify.ClassificationCandidate.email(from, subject, null))
                            .map(com.marketai.document.classify.DocumentClassification::docType)
                            .orElse(null);
                        PendingPdf queued = PendingPdf.builder()
                            .userId(userId).gmailMessageId(msgId).attachmentId(pdf.attachmentId)
                            .filename(pdf.filename).sender(from).subject(subject)
                            .providerKey(providerKey)
                            .documentType(documentType)
                            .passwordHint(hint)
                            .build();
                        if (statementHolders != null) {
                            try { statementHolders.annotateNew(userId, queued, body); }
                            catch (Exception e) { log.debug("Holder detection skipped for {}: {}", pdf.filename, e.getMessage()); }
                        }
                        PendingPdf savedPdf = pendingPdfRepo.save(queued);
                        log.info("NEW PendingPdf created: id={}, file={}, provider={}, hint={}", savedPdf.getId(), pdf.filename, providerKey, hint);
                        steps.add("Queued PDF: " + pdf.filename + " (provider: " + providerKey + ", hint: " + (hint != null ? hint : "unknown") + ")");
                        try {
                            pdfImportService.tryAutoUnlock(userId, savedPdf);
                            // Reload to check if auto-unlock succeeded
                            PendingPdf refreshed = pendingPdfRepo.findById(savedPdf.getId()).orElse(savedPdf);
                            if ("IMPORTED".equals(refreshed.getStatus())) {
                                steps.add("Auto-unlocked and imported: " + refreshed.getResultSummary());
                            } else if ("IN_REVIEW".equals(refreshed.getStatus())) {
                                steps.add("Auto-unlocked, held for review: " + refreshed.getResultSummary());
                            } else if ("PASSWORD_FAILED".equals(refreshed.getStatus())) {
                                steps.add("Auto-unlock failed: saved password did not work — " + refreshed.getResultSummary());
                            } else {
                                steps.add("No saved password found — queued for manual unlock");
                            }
                        } catch (Exception e) {
                            steps.add("Auto-unlock error: " + e.getMessage());
                            log.warn("Auto-unlock attempt errored for pending {}: {}", savedPdf.getId(), e.getMessage());
                            actionItems.add("Statement " + pdf.filename + " could not be opened: " + e.getMessage());
                        }
                        queuedPdf = true;
                    }
                }

                // Single unconditional LLM extraction call for the email body — replaces the
                // former 18-parser cascade plus the EmailIntelAgent/AiEmailExtractor fallbacks.
                // Classified only when the model will read it: an alert a fixed parser or a learned
                // wording reads, or a notice recorded as read, needs no model call at all.
                if (bodyClassification == null && !emailLlmParserService.readsWithoutModel(userId, user, from, subject, body)) {
                    bodyClassification = emailLlmParserService.classify(userId, msgId, from, subject, body);
                }
                EmailLLMParserService.Result result = emailLlmParserService.processBody(
                    userId, user, from, subject, body, msgId, bodyClassification,
                    GmailClientService.receivedDate(message));

                // Every attachment is accounted for: PDFs and images went to the statement queue
                // above; text attachments are read here like the body; anything else is named in
                // the manifest, and flagged for a person when the email is a financial one.
                List<GmailClientService.AttachmentInfo> attachments = gmailClient.listAttachments(message);
                List<String> attachmentNotes = new ArrayList<>();
                int attachmentsRead = pdfRefs.size();
                boolean financialEmail = result.getOutcome() != EmailLLMParserService.Outcome.NOT_FINANCIAL
                    || queuedPdf || emailLlmParserService.looksFinancial(from, subject, body);
                int images = 0;
                for (GmailClientService.AttachmentInfo att : attachments) {
                    String attKey = "att:" + att.filename();
                    switch (att.kind()) {
                        case TEXT -> {
                            try {
                                byte[] bytes = gmailClient.downloadAttachment(gmail, msgId, att.attachmentId());
                                String text = GmailClientService.attachmentText(bytes, att.filename(), att.mimeType());
                                if (text.isBlank()) {
                                    attachmentNotes.add(att.filename() + ": empty");
                                    continue;
                                }
                                if (text.length() > MAX_TEXT_ATTACHMENT_CHARS) {
                                    String why = att.filename() + " is too large to read automatically (" + text.length()
                                        + " characters). Open it and add any transactions it lists by hand, then mark this resolved.";
                                    attachmentNotes.add(att.filename() + ": too large to read automatically");
                                    if (financialEmail) recordAttachmentProblem(userId, msgId, att, attKey, why);
                                    continue;
                                }
                                EmailLLMParserService.Result read = emailLlmParserService.process(
                                    userId, user, from, subject, text, msgId, bodyClassification,
                                    EmailLLMParserService.attachmentItemIndexBase(att.filename()),
                                    new EmailLLMParserService.SourceDoc(att.attachmentId(), att.filename(),
                                        EmailLLMParserService.sha256(text), com.marketai.common.ledger.Provenance.ATTACHMENT_LLM,
                                        () -> GmailClientService.receivedDate(message)));
                                result = EmailLLMParserService.merge(result, read);
                                attachmentsRead++;
                                totalAttachments++;
                                ledger.resolveIfOpen(userId, msgId, attKey, "Read on a later sync.");
                                steps.add("Read attachment " + att.filename() + ": " + read.getExtracted() + " event(s)");
                            } catch (Exception e) {
                                // Retried with the email: marking the whole result incomplete keeps it open.
                                String why = att.filename() + " could not be downloaded (" + e.getMessage() + ") — it will be retried on the next sync.";
                                attachmentNotes.add(att.filename() + ": could not be downloaded");
                                recordAttachmentProblem(userId, msgId, att, attKey, why);
                                result = EmailLLMParserService.merge(result, EmailLLMParserService.Result.builder()
                                    .outcome(EmailLLMParserService.Outcome.REVIEW).incomplete(true).detail(why).build());
                            }
                        }
                        case UNSUPPORTED -> {
                            attachmentNotes.add(att.label() + ": not read automatically");
                            if (financialEmail) {
                                recordAttachmentProblem(userId, msgId, att, attKey, att.label() + " could not be read automatically. "
                                    + "Open it and add any transactions it lists by hand, then mark this resolved.");
                            }
                        }
                        case NOT_A_DOCUMENT -> {
                            if (att.mimeType() != null && att.mimeType().startsWith("image/")) images++;
                            else attachmentNotes.add(att.filename() + ": not a financial document");
                        }
                        case DOCUMENT, INLINE_TEXT -> { }
                    }
                }
                if (images > 0) attachmentNotes.add(images + " small or inline image(s) — logos and signatures, not documents");

                totalTransactionsFound += result.getExtracted();
                duplicatesSkipped += result.getDuplicates();
                conflicts += result.getConflicts();

                switch (result.getOutcome()) {
                    case IMPORTED -> {
                        imported += result.getImported();
                        queuedForReview += result.getQueuedForReview();
                        summaries.addAll(result.getSummaries());
                        steps.add("LLM extraction: " + result.getImported() + " transaction(s) imported"
                            + (result.getQueuedForReview() > 0 ? ", " + result.getQueuedForReview() + " queued for review" : ""));
                        saveProcessed(userId, msgId, "IMPORTED", "IMPORTED",
                            String.join("; ", result.getSummaries()), from, result.parserOr("EmailLLMParserService"),
                            subject, EmailLLMParserService.countsOf(result));
                        recordDocument(userId, msgId, importedOutcome(result.getImported(), result.getDuplicates(),
                            result.getQueuedForReview()), null);
                        logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                            .gmailMessageId(msgId).sender(from).subject(subject)
                            .matchedParser(result.parserOr("EmailLLMParserService")).status("IMPORTED")
                            .itemsImported(result.getImported())
                            .detail(String.join("; ", result.getSummaries()))
                            .pipelineSteps(steps).build());
                    }
                    case REVIEW, UNAVAILABLE -> {
                        // Lines that did import before part of the email failed still count.
                        imported += result.getImported();
                        summaries.addAll(result.getSummaries());
                        queuedForReview += result.getQueuedForReview();
                        steps.add("Sent to review queue: " + result.getDetail());
                        saveProcessed(userId, msgId, "UNKNOWN", "SKIPPED",
                            result.getDetail() != null ? result.getDetail() : "Queued for review", from, result.parserOr("EmailLLMParserService"),
                            subject, EmailLLMParserService.countsOf(result));
                        recordDocument(userId, msgId, result.getOutcome() == EmailLLMParserService.Outcome.UNAVAILABLE
                            ? com.marketai.document.entity.DocumentStatus.FAILED
                            : com.marketai.document.entity.DocumentStatus.REQUIRES_REVIEW, result.getDetail());
                        logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                            .gmailMessageId(msgId).sender(from).subject(subject)
                            .matchedParser(result.parserOr("EmailLLMParserService")).status("REVIEW_REQUIRED")
                            .detail(result.getDetail()).pipelineSteps(steps).build());
                        skipped++;
                    }
                    case NOT_FINANCIAL -> {
                        if (!queuedPdf) {
                            String summary = (result.getDetail() != null && !"Model found no transactions".equals(result.getDetail())
                                ? result.getDetail() : "Read in full; no financial transaction found") + ": " + subject;
                            steps.add(summary);
                            saveProcessed(userId, msgId, NO_TRANSACTION, "SKIPPED", summary, from, null,
                                subject, EmailLLMParserService.countsOf(result));
                            logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                                .gmailMessageId(msgId).sender(from).subject(subject)
                                .status("SKIPPED").detail(summary).pipelineSteps(steps).build());
                        } else {
                            String summary = "PDF queued for unlock: " + subject;
                            saveProcessed(userId, msgId, "UNKNOWN", "SKIPPED", summary, from, "PendingPdf", subject, null);
                            recordDocument(userId, msgId, com.marketai.document.entity.DocumentStatus.REQUIRES_REVIEW, summary);
                            logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                                .gmailMessageId(msgId).sender(from).subject(subject)
                                .matchedParser("PDF").status("PDF_QUEUED").detail(summary)
                                .pipelineSteps(steps).build());
                        }
                        skipped++;
                    }
                }
                // An email tied to a PDF already handled elsewhere is not judged here: that PDF's
                // own review items were not re-read in this pass.
                emailReviewService.finishReread(userId, msgId, !queuedPdf && !result.isIncomplete()
                    && result.getOutcome() != EmailLLMParserService.Outcome.UNAVAILABLE);
                manifestService.refresh(userId, msgId, attachments.size(), attachmentsRead, String.join("; ", attachmentNotes));
                } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
                    if (shutdownInProgress(e)) {
                        interrupted = true;
                        break;
                    }
                    if (e.getStatusCode() != 404) {
                        failed++;
                        log.error("Failed to process message {} for user {}: {}", msgId, userId, e.getMessage(), e);
                        saveProcessed(userId, msgId, "ERROR", "FAILED", "Sync error: " + e.getMessage(), null, null, null,
                            com.marketai.gmail.entity.DocumentCounts.builder().outcome(com.marketai.gmail.entity.DocumentCounts.FAILED).build());
                        recordDocument(userId, msgId, com.marketai.document.entity.DocumentStatus.FAILED, "Sync error: " + firstLine(e));
                        logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                            .gmailMessageId(msgId).status("FAILED").detail("Sync error: " + e.getMessage())
                            .build());
                    } else {
                        // Deleted (or permanently trashed) between the history event and the fetch:
                        // mark permanently GONE so backlog retries never fetch it again.
                        log.warn("Message {} for user {} no longer exists in Gmail — marking GONE", msgId, userId);
                        skipped++;
                        saveProcessed(userId, msgId, "DELETED", "GONE", "Message was deleted from Gmail before it could be read", null, null);
                        logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                            .gmailMessageId(msgId).status("GONE").detail("Deleted from Gmail before it could be read")
                            .build());
                    }
                } catch (Exception e) {
                    if (shutdownInProgress(e)) {
                        // Not this message's fault: it must neither be marked FAILED nor burn a
                        // retry, and every message after it would hit the same closed resources.
                        interrupted = true;
                        break;
                    }
                    if (isGoneFromGmail(e)) {
                        // Reached here wrapped rather than as GoogleJsonResponseException; mark
                        // permanently GONE so backlog retries never fetch it again.
                        log.warn("Message {} for user {} no longer exists in Gmail — marking GONE", msgId, userId);
                        skipped++;
                        saveProcessed(userId, msgId, "DELETED", "GONE", "Message was deleted from Gmail before it could be read", null, null);
                        logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                            .gmailMessageId(msgId).status("GONE").detail("Deleted from Gmail before it could be read")
                            .build());
                        continue;
                    }
                    log.error("Failed to process message {} for user {}: {}", msgId, userId, e.getMessage(), e);
                    failed++;
                    saveProcessed(userId, msgId, "ERROR", "FAILED", "Sync error: " + firstLine(e), null, null, null,
                        com.marketai.gmail.entity.DocumentCounts.builder().outcome(com.marketai.gmail.entity.DocumentCounts.FAILED).build());
                    recordDocument(userId, msgId, com.marketai.document.entity.DocumentStatus.FAILED, "Sync error: " + firstLine(e));
                    logEntries.add(GmailSyncResult.SyncLogEntry.builder()
                        .gmailMessageId(msgId).status("FAILED").detail("Sync error: " + firstLine(e))
                        .build());
                }
            }

            if (interrupted) {
                log.warn("Gmail sync for user {} stopped by shutdown after {} of {} message(s); the rest stay queued for the next start",
                    userId, totalEmails, messageIds.size());
                return emptyResult(SYNC_INTERRUPTED);
            }

            if (deferredRetries > 0) {
                actionItems.add(deferredRetries + " email(s) waiting to be re-read by Gemini: its daily quota is used up"
                    + (geminiClient.dailyQuotaResetsAt() != null ? " until " + geminiClient.dailyQuotaResetsAt()
                        .atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalTime().withSecond(0).withNano(0) + " IST" : "")
                    + ". They are picked up on the next sync after that.");
                log.info("Held {} re-read(s) for user {} until Gemini's daily quota resets", deferredRetries, userId);
            }

            // After processing all emails, try to auto-unlock any remaining locked PDFs
            // (covers PDFs from previous syncs that now have a saved password available)
            try {
                int bulkUnlocked = pdfImportService.bulkAutoUnlock(userId);
                if (bulkUnlocked > 0) {
                    // Statements, not transactions: their lines are counted on each PendingPdf.
                    summaries.add("Auto-unlocked " + bulkUnlocked + " previously locked statement(s) using saved passwords");
                }
            } catch (Exception e) {
                log.warn("Bulk auto-unlock failed: {}", e.getMessage());
                actionItems.add("Locked statements could not be retried this run: " + e.getMessage());
            }

            // Sales held for a purchase, and own-account credits held for their outgoing leg, are tried
            // again now that this sync's emails and documents have been read, oldest first.
            if (reviewReevaluation != null) {
                try {
                    var held = reviewReevaluation.retryHeld(user);
                    if (held.booked() + held.ignored() > 0) {
                        summaries.add(held.booked() + " held item(s) booked once their missing record arrived, "
                            + held.ignored() + " closed as books-nothing");
                    }
                } catch (Exception e) {
                    log.warn("Held review items could not be retried for user {}: {}", userId, e.getMessage());
                }
            }

            // Items of a kind the user has already accepted or rejected are decided the same way,
            // instead of asking the same question about every week's copy of the same email.
            try {
                int remembered = reviewRuleService.apply(user);
                if (remembered > 0) summaries.add(remembered + " review item(s) decided like earlier ones of the same kind");
            } catch (Exception e) {
                log.warn("Remembered review decisions could not be applied for user {}: {}", userId, e.getMessage());
            }

            token.setLastSyncAt(LocalDateTime.now());
            token.setImportedCount((token.getImportedCount() != null ? token.getImportedCount() : 0) + imported);
            tokenRepo.save(token);

        } catch (Exception e) {
            if (shutdownInProgress(e)) {
                log.warn("Gmail sync for user {} aborted by shutdown: {}", userId, e.getMessage());
                return emptyResult(SYNC_INTERRUPTED);
            }
            log.error("Gmail sync failed for user {}: {}", userId, e.getMessage(), e);
            syncError = e.getMessage();
        }

        int pendingPdfs = 0;
        try {
            pendingPdfs = pdfImportService.list(userId).size();
        } catch (Exception e) {
            log.warn("Could not count locked statements for user {}: {}", userId, e.getMessage());
            actionItems.add("Could not check for statements still waiting for a password: " + e.getMessage());
        }
        if (pendingPdfs > 0) {
            actionItems.add(pendingPdfs + " PDF attachment(s) still awaiting password unlock");
        }
        int unsaved = BOOKKEEPING_FAILURES.get()[0];
        if (unsaved > 0) {
            actionItems.add(unsaved + " email(s) could not be marked as processed and will be read again next sync");
        }
        if (conflicts > 0) {
            actionItems.add(conflicts + " transaction(s) quote a payment reference already recorded with different "
                + "details — see the Reconciliation Center");
        }
        if (queuedForReview > 0) {
            actionItems.add(queuedForReview + " item(s) waiting in the review queue");
        }

        // Coverage: every event read this run, and every one still open from before, must be
        // accounted for before the run can call itself complete.
        long eventsSeen = 0, unresolvedThisRun = 0, outstanding = 0;
        boolean coverageKnown = true;
        try {
            var seen = ledger.seenSince(userId, runStart);
            eventsSeen = seen.values().stream().mapToLong(Long::longValue).sum();
            unresolvedThisRun = com.marketai.gmail.ledger.FinancialEventLedger.unresolvedIn(seen);
            var coverage = ledger.coverage(userId);
            outstanding = coverage.unresolved();
            if (outstanding > 0) {
                actionItems.add(outstanding + " financial event(s) in " + coverage.emailsWithUnresolved()
                    + " email(s) are not yet accounted for — each is listed with its reason under "
                    + "Reconciliation Center → Unresolved email events");
            }
        } catch (Exception e) {
            coverageKnown = false;
            log.warn("Coverage check failed for user {}: {}", userId, e.getMessage());
            actionItems.add("Could not check that every financial event was accounted for: " + e.getMessage());
        }
        int ledgerFailures = com.marketai.gmail.ledger.FinancialEventLedger.failures();
        if (ledgerFailures > 0) {
            actionItems.add(ledgerFailures + " event record(s) could not be saved to the import ledger — the emails "
                + "concerned will be checked again next sync");
        }
        boolean complete = failed == 0 && syncError == null && actionItems.isEmpty() && coverageKnown && outstanding == 0;

        GmailSyncResult.ReconciliationReport reconciliation = GmailSyncResult.ReconciliationReport.builder()
            .emailsProcessed(totalEmails)
            .attachmentsProcessed(totalAttachments)
            .transactionsFound(totalTransactionsFound)
            .transactionsImported(imported)
            .duplicatesSkipped(duplicatesSkipped)
            .failedImports(failed)
            .pdfsPending(pendingPdfs)
            .status(complete ? "OK" : "ACTION_REQUIRED")
            .headline(syncError != null ? "⚠ Sync stopped before finishing"
                : complete ? "✓ Sync Complete" : "⚠ Sync completed with reconciliation required")
            .eventsSeen(eventsSeen)
            .eventsAccounted(eventsSeen - unresolvedThisRun)
            .eventsUnresolved(unresolvedThisRun)
            .outstandingUnresolved(outstanding)
            .actionItems(actionItems)
            .build();

        LocalDateTime lastSync = tokenRepo.findByUserId(userId).map(GmailToken::getLastSyncAt).orElse(null);

        return GmailSyncResult.builder()
                .imported(imported).skipped(skipped).failed(failed)
                .summaries(summaries).logEntries(logEntries)
                .error(syncError)
                .reconciliation(reconciliation)
                .stats(com.marketai.gmail.dto.GmailSyncSummaryDto.builder()
                    .lastSync(lastSync)
                    .scanned(totalEmails)
                    .newlyImported(imported)
                    .duplicatesSkipped(duplicatesSkipped)
                    .failed(failed)
                    .extractedTransactions(totalTransactionsFound)
                    .queuedForReview(queuedForReview)
                    .build())
                .build();
    }

    /** Whether the application is going down (or {@code cause} was caused by it) — see {@link ShutdownSignal}. */
    private boolean shutdownInProgress(Throwable cause) {
        if (shutdown != null) return shutdown.isShutdownFailure(cause);
        return Thread.currentThread().isInterrupted();
    }

    private GmailSyncResult emptyResult(String error) {
        return GmailSyncResult.builder()
            .imported(0).skipped(0).failed(0)
            .summaries(new ArrayList<>()).logEntries(new ArrayList<>())
            .error(error).build();
    }

    public void syncAllUsers() {
        tokenRepo.findAll().forEach(token -> {
            try { syncForUser(token.getUser().getId()); } catch (Exception e) {
                log.error("Scheduled sync failed for user {}: {}", token.getUser().getId(), e.getMessage());
            }
        });
    }

    private void recordAttachmentProblem(Long userId, String msgId, GmailClientService.AttachmentInfo att,
                                         String key, String reason) {
        ledger.record(com.marketai.gmail.ledger.EmailFinancialEvent.builder()
            .userId(userId).gmailMessageId(msgId).eventKey(key)
            .sourceKind(com.marketai.gmail.ledger.EmailFinancialEvent.EMAIL)
            .attachmentId(att.attachmentId()).attachmentName(att.filename())
            .eventType("ATTACHMENT").state(com.marketai.gmail.ledger.EventState.RECONCILIATION_REQUIRED)
            .reason(reason).validationStatus("NOT_CHECKED").dedupStatus("NOT_CHECKED")
            .extractedAt(LocalDateTime.now())
            .build());
    }

    // Upsert, not insert: a retried FAILED email already has a row, and (user_id,
    // gmail_message_id) is unique — a blind insert would throw and lose the new outcome.
    static final String RULES = "rules";

    /**
     * A "no transaction" verdict is final only when it came from the model that would read the
     * email now. The local fallback marked 259 bank, AMC and broker emails "nothing to book" and,
     * since that verdict was terminal, Gemini never saw them once it was configured.
     */
    private boolean worthRereading(ProcessedEmail e) {
        if (RULES.equals(e.getReadBy()) || llmService == null) return false;
        String now = llmService.preferredProvider(com.marketai.ai.llm.LlmTask.EMAIL_EXTRACTION);
        if (now == null || "ollama".equals(now)) return false;   // nothing better to read it with
        return e.getReadBy() == null || !e.getReadBy().contains(now);
    }

    // Mail from these senders is never a transaction: social, job, dating and course
    // notifications. Recognised without a model call, so a rate-limited Gemini quota goes to
    // bank, fund and broker mail instead of LinkedIn digests.
    private static final List<String> NON_FINANCIAL_DOMAINS = List.of(
        "linkedin.com", "github.com", "jeevansathi.com", "shaadi.com", "naukri.com", "instahyre.com",
        "freelancer.com", "nptel.iitm.ac.in", "crio.in", "quora.com", "medium.com", "youtube.com",
        "facebookmail.com", "instagram.com", "twitter.com", "x.com", "glassdoor.com", "indeed.com",
        "unstop.com", "coursera.org", "udemy.com", "stackoverflow.email", "discord.com", "reddit.com");

    static boolean isNonFinancialSender(String from) {
        if (from == null) return false;
        String f = from.toLowerCase(java.util.Locale.ROOT);
        int at = f.lastIndexOf('@');
        if (at < 0) return false;
        String domain = f.substring(at + 1).replaceAll("[>\\s]", "");
        for (String d : NON_FINANCIAL_DOMAINS) {
            if (domain.equals(d) || domain.endsWith("." + d)) return true;
        }
        return false;
    }

    /** Gmail's "not found" — the message was deleted — however deeply the client wrapped it. */
    static boolean isGoneFromGmail(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof com.google.api.client.http.HttpResponseException h && h.getStatusCode() == 404) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    /** First line of an error, without the response body Google appends to it. */
    private static String firstLine(Throwable e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        int nl = m.indexOf('\n');
        return nl > 0 ? m.substring(0, nl) : m;
    }

    private void recordDocument(Long userId, String msgId, com.marketai.document.entity.DocumentStatus outcome, String note) {
        if (documentLifecycle != null && outcome != null) {
            documentLifecycle.record(userId, com.marketai.document.entity.DocumentSource.GMAIL, msgId, outcome, note);
        }
    }

    /**
     * An email the extractor finished with: booked if any line was, already recorded if every
     * line was a duplicate, awaiting review if lines are queued. Null when nothing was booked,
     * duplicated or queued (e.g. a failed payment), which is not a ledger outcome.
     */
    static com.marketai.document.entity.DocumentStatus importedOutcome(int imported, int duplicates, int queued) {
        if (imported > 0) return com.marketai.document.entity.DocumentStatus.IMPORTED;
        if (queued > 0) return com.marketai.document.entity.DocumentStatus.REQUIRES_REVIEW;
        if (duplicates > 0) return com.marketai.document.entity.DocumentStatus.DUPLICATE;
        return null;
    }

    private void saveProcessed(Long userId, String msgId, String type, String status, String summary, String sender, String matchedParser) {
        saveProcessed(userId, msgId, type, status, summary, sender, matchedParser, null, null);
    }

    /**
     * @return false when the row could not be written — the email will simply be read again next
     *         time, but the caller records it so the run doesn't report a clean result
     */
    private boolean saveProcessed(Long userId, String msgId, String type, String status, String summary, String sender,
                                  String matchedParser, String subject, com.marketai.gmail.entity.DocumentCounts counts) {
        try {
            ProcessedEmail row = processedRepo.findByUserIdAndGmailMessageId(userId, msgId)
                .orElseGet(() -> ProcessedEmail.builder().userId(userId).gmailMessageId(msgId).build());
            row.setType(type);
            row.setStatus(status);
            row.setMatchedParser(matchedParser);
            row.setSender(sender != null && sender.length() > 320 ? sender.substring(0, 320) : sender);
            row.setResultSummary(summary != null && summary.length() > 900 ? summary.substring(0, 900) : summary);
            row.setProcessedAt(LocalDateTime.now());
            String readBy = "EXCLUDED".equals(type) || RULES.equals(matchedParser) ? RULES
                : com.marketai.ai.llm.LlmService.tracedProviders();
            // Screened out with no model call (no amount, account or financial sender in it):
            // a model would not change that, so it is not queued for a re-read.
            if (readBy == null && NO_TRANSACTION.equals(type)) readBy = RULES;
            if (readBy != null) row.setReadBy(readBy.length() > 40 ? readBy.substring(0, 40) : readBy);
            if (subject != null) row.setSubject(subject.length() > 500 ? subject.substring(0, 500) : subject);
            if (counts != null) row.setCounts(counts);
            if ("FAILED".equals(status)) {
                int nextAttempts = (row.getRetryCount() != null ? row.getRetryCount() : 0) + 1;
                row.setRetryCount(nextAttempts);
                row.setNextRetryAt(LocalDateTime.now().plusSeconds(retryBackoffSeconds(nextAttempts)));
            } else {
                row.setRetryCount(0);
                row.setNextRetryAt(null);
            }
            processedRepo.save(row);
            return true;
        } catch (Exception e) {
            log.warn("Failed to save ProcessedEmail for message {}: {}", msgId, e.getMessage());
            BOOKKEEPING_FAILURES.get()[0]++;
            return false;
        }
    }

    /**
     * Wait before a failed message is retried: 5 minutes after the first failure, 30 after the
     * second, then 6 hours. A message that fails the same way every time is parked, not hammered.
     */
    static long retryBackoffSeconds(int failedAttempts) {
        if (failedAttempts <= 1) return 5 * 60L;
        if (failedAttempts == 2) return 30 * 60L;
        return 6 * 60 * 60L;
    }

    /** ProcessedEmail writes that failed during the current run on this thread (a run is one
     *  thread from start to finish), reported as an action item. */
    private static final ThreadLocal<int[]> BOOKKEEPING_FAILURES = ThreadLocal.withInitial(() -> new int[1]);
}
