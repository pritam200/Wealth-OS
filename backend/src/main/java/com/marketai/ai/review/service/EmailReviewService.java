package com.marketai.ai.review.service;

import com.marketai.ai.intel.EmailIntelResult;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.auth.entity.User;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.service.ParsedEmailImporter;
import com.marketai.expense.entity.ExpenseCategory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The human-review queue for uncertain email extractions.
 *
 * Nothing here writes to a financial table directly — an accepted item is handed to
 * {@link ParsedEmailImporter}, so it passes the same SHA-256 fingerprint gate as any other
 * import and cannot double-book a transaction that already arrived another way.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EmailReviewService {

    private final EmailReviewItemRepository repo;
    private final ParsedEmailImporter importer;
    private final com.marketai.gmail.ledger.FinancialEventLedger ledger;

    /** Late-added and optional, so the queue works unchanged where learning is not wired in (and in older tests). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.ReviewLearningService learning;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.learning.ParserGapService parserGaps;

    private static final com.fasterxml.jackson.databind.ObjectMapper PAYLOAD_JSON =
        new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /**
     * Item index for a "this whole email could not be read" placeholder. Kept apart from the
     * per-transaction indexes (0, 1, …): sharing index 0 meant the first real transaction later
     * extracted from the same email overwrote — or, once judged, was blocked by — the placeholder.
     */
    public static final int WHOLE_EMAIL_ITEM_INDEX = -1;

    // Item indexes queued while one email is being re-read on the sync thread; null outside a re-read.
    private static final ThreadLocal<Set<Integer>> REREAD = new ThreadLocal<>();

    /** Starts tracking which items a re-read of one email queues again. */
    public void beginReread() {
        REREAD.set(new HashSet<>());
    }

    /**
     * Ends a re-read. When the email was read in full, items still pending from an earlier read
     * that this read did not queue again are dropped: the new read either imported them or found
     * nothing there. Without this, a better model re-reading an email imported its lines cleanly
     * but left every question from the first read in the queue, so the count never went down.
     */
    @Transactional
    public int finishReread(Long userId, String gmailMessageId, boolean readInFull) {
        Set<Integer> queued = REREAD.get();
        REREAD.remove();
        if (!readInFull || queued == null || gmailMessageId == null) return 0;
        List<EmailReviewItem> stale = repo.findByUserIdAndGmailMessageIdAndStatus(userId, gmailMessageId, ReviewStatus.PENDING)
            .stream().filter(i -> !queued.contains(i.getItemIndex())).toList();
        if (!stale.isEmpty()) {
            repo.deleteAll(stale);
            log.info("Re-read of {} cleared {} superseded review item(s) for user {}", gmailMessageId, stale.size(), userId);
        }
        return stale.size();
    }

    /**
     * Starts a re-read of one attachment, which may run inside the re-read of its email. Returns
     * the enclosing email's tracking set, to hand back to {@link #finishAttachmentReread}.
     */
    public Set<Integer> beginAttachmentReread() {
        Set<Integer> outer = REREAD.get();
        REREAD.set(new HashSet<>());
        return outer;
    }

    /**
     * Ends an attachment re-read. Like {@link #finishReread}, but only items in the attachment's
     * own index range [{@code fromIndex}, {@code toIndex}) are dropped — the email body and its
     * other attachments keep theirs — and the enclosing email's tracking is restored.
     */
    @Transactional
    public int finishAttachmentReread(Long userId, String gmailMessageId, int fromIndex, int toIndex,
                                      boolean readInFull, Set<Integer> outer) {
        Set<Integer> queued = REREAD.get();
        if (outer != null) {
            if (queued != null) outer.addAll(queued);
            REREAD.set(outer);
        } else {
            REREAD.remove();
        }
        if (!readInFull || queued == null || gmailMessageId == null) return 0;
        List<EmailReviewItem> stale = repo.findByUserIdAndGmailMessageIdAndStatus(userId, gmailMessageId, ReviewStatus.PENDING)
            .stream().filter(i -> i.getItemIndex() >= fromIndex && i.getItemIndex() < toIndex)
            .filter(i -> !queued.contains(i.getItemIndex())).toList();
        if (!stale.isEmpty()) {
            repo.deleteAll(stale);
            log.info("Re-read of an attachment of {} cleared {} superseded review item(s) for user {}",
                gmailMessageId, stale.size(), userId);
        }
        return stale.size();
    }

    /**
     * Clears a single superseded PENDING review item when a re-read imported, deduplicated or
     * resolved that exact item index — even when another chunk of a multi-part PDF was incomplete
     * so {@link #finishAttachmentReread} could not sweep the whole attachment.
     */
    @Transactional
    public void resolveSuperseded(Long userId, String gmailMessageId, int itemIndex) {
        if (userId == null || gmailMessageId == null) return;
        repo.findByUserIdAndGmailMessageIdAndItemIndex(userId, gmailMessageId, itemIndex)
            .filter(i -> i.getStatus() == ReviewStatus.PENDING)
            .ifPresent(stale -> {
                repo.delete(stale);
                log.info("Re-read of {} cleared superseded review item #{} (index {}) for user {}",
                    gmailMessageId, stale.getId(), itemIndex, userId);
            });
    }

    /** Queues a whole-email placeholder (the extractor could not read it). Idempotent per gmail
     *  message — a re-sync updates the existing pending row instead of adding another, and never
     *  resurrects a resolved one. */
    @Transactional
    public void enqueue(Long userId, String gmailMessageId, String sender, String subject,
                        EmailIntelResult result) {
        enqueue(userId, gmailMessageId, WHOLE_EMAIL_ITEM_INDEX, sender, subject, result);
    }

    /** Drops the still-pending items one attachment queued in [{@code fromIndex}, {@code toIndex})
     *  when a rule now settles that document without reading it again. */
    @Transactional
    public int clearAttachmentItems(Long userId, String gmailMessageId, int fromIndex, int toIndex) {
        List<EmailReviewItem> stale = pendingInRange(userId, gmailMessageId, fromIndex, toIndex);
        if (!stale.isEmpty()) {
            repo.deleteAll(stale);
            log.info("Settled an attachment of {} by rule: cleared {} review item(s) for user {}",
                gmailMessageId, stale.size(), userId);
        }
        return stale.size();
    }

    /** The pending items of one email whose index is in {@code [fromIndex, toIndex)}: one attachment's questions. */
    public List<EmailReviewItem> pendingInRange(Long userId, String gmailMessageId, int fromIndex, int toIndex) {
        if (gmailMessageId == null) return List.of();
        return repo.findByUserIdAndGmailMessageIdAndStatus(userId, gmailMessageId, ReviewStatus.PENDING)
            .stream().filter(i -> i.getItemIndex() >= fromIndex && i.getItemIndex() < toIndex).toList();
    }

    /** Drops a still-pending whole-email placeholder once a later sync has read the email in
     *  full, so the queue does not keep asking about an email that has since been processed. */
    @Transactional
    public void clearWholeEmailPlaceholder(Long userId, String gmailMessageId, int placeholderIndex) {
        if (gmailMessageId == null) return;
        repo.findByUserIdAndGmailMessageIdAndItemIndex(userId, gmailMessageId, placeholderIndex)
            .filter(i -> i.getStatus() == ReviewStatus.PENDING)
            .ifPresent(repo::delete);
    }

    /**
     * Queues an uncertain extraction. Idempotent per (email, item index) — a re-sync updates the
     * existing pending row instead of adding another, and never resurrects a resolved one.
     *
     * <p>{@code itemIndex} exists because one email can yield several extracted items — a
     * 5-trade contract note held back by the sender-trust check, for example. Keying only on
     * the gmail message id meant every item after the first silently overwrote the one before
     * it, so only the last trade in the email ever reached the queue.
     */
    @Transactional
    public void enqueue(Long userId, String gmailMessageId, int itemIndex, String sender, String subject,
                        EmailIntelResult result) {
        Set<Integer> rereadQueued = REREAD.get();
        if (rereadQueued != null) rereadQueued.add(itemIndex);
        EmailReviewItem existing = gmailMessageId == null ? null
            : repo.findByUserIdAndGmailMessageIdAndItemIndex(userId, gmailMessageId, itemIndex).orElse(null);

        if (existing != null && existing.getStatus() != ReviewStatus.PENDING) {
            // Already judged by the user — re-queueing would ask the same question twice.
            return;
        }

        EmailReviewItem item = existing != null ? existing : EmailReviewItem.builder()
            .userId(userId).gmailMessageId(gmailMessageId).itemIndex(itemIndex).build();

        item.setSender(trim(sender, 320));
        item.setSubject(trim(subject, 500));
        EmailIntelType proposed = result.getType() != null ? result.getType() : EmailIntelType.UNKNOWN;
        if (proposed == EmailIntelType.UNKNOWN) proposed = EmailIntelType.forParsed(result.getParsed());
        item.setProposedType(proposed.name());
        item.setParsedPayload(writePayload(result.getParsed()));
        item.setConfidence(result.getConfidence() != null ? BigDecimal.valueOf(result.getConfidence()) : null);
        item.setReviewReason(trim(result.getReviewReason(), 500));
        item.setReasoning(result.getReasoning());
        item.setEvidence(result.getEvidence());
        item.setExtractedFields(result.getExtractedFieldsJson());
        item.setStatus(ReviewStatus.PENDING);

        // Headline figures for the list view, read from the already-validated parsed payload
        // when present (never re-derived from the raw model text).
        if (result.getParsed() != null) {
            item.setAmount(result.getParsed().getAmount());
            item.setTransactionDate(result.getParsed().getTradeDate());
            item.setCounterparty(trim(result.getParsed().getMerchant(), 200));
        }
        EmailReviewItem saved = repo.save(item);
        groupRepeatedFailure(saved);
    }

    /**
     * The same failure from the same sender template, over and over, waits as one item: the first stays in the queue
     * and the others are closed as grouped under it, to be read again when it is decided or a rule is learned.
     */
    private void groupRepeatedFailure(EmailReviewItem saved) {
        if (parserGaps == null || saved.getStatus() != ReviewStatus.PENDING) return;
        parserGaps.observe(saved.getUserId(), saved.getGmailMessageId(), saved.getId(), saved.getSender(), saved.getSubject(),
            saved.getReviewReason(), saved.getEvidence(),
            id -> repo.findById(id).map(i -> i.getStatus() == ReviewStatus.PENDING).orElse(false))
            .ifPresent(g -> autoIgnoreGrouped(saved, g.note()));
    }

    private void autoIgnoreGrouped(EmailReviewItem item, String note) {
        item.setStatus(ReviewStatus.REJECTED);
        item.setResolvedAt(LocalDateTime.now());
        item.setResolutionNote(trim(AUTO_IGNORED + note, 500));
        repo.save(item);
        ledger.resolveItemRange(item.getUserId(), item.getGmailMessageId(), item.getItemIndex(), item.getItemIndex() + 1, AUTO_IGNORED + note);
    }

    public List<EmailReviewItem> listPending(Long userId) {
        return repo.findByUserIdAndStatusOrderByCreatedAtDesc(userId, ReviewStatus.PENDING);
    }

    public List<EmailReviewItem> listAll(Long userId) {
        return repo.findByUserIdOrderByCreatedAtDesc(userId);
    }

    public long pendingCount(Long userId) {
        return repo.countByUserIdAndStatus(userId, ReviewStatus.PENDING);
    }

    /**
     * Whether every item queued from this email has reached a final decision (ACCEPTED, EDITED
     * or REJECTED) — false if none were ever queued, or if any are still PENDING.
     *
     * <p>Used by {@code GmailSyncService}'s retry guard: {@code ProcessedEmail.status} is set to
     * {@code SKIPPED} the moment an item is queued here and is never revisited afterward, so
     * without this check a fully-judged email (accepted, edited, or rejected by a human) would
     * be re-fetched and re-run through the whole pipeline on every single sync, forever — safe
     * (this service's own idempotency guards prevent double-booking), but pure wasted work.
     */
    public boolean isFullyResolved(Long userId, String gmailMessageId) {
        return repo.existsByUserIdAndGmailMessageId(userId, gmailMessageId)
            && !repo.existsByUserIdAndGmailMessageIdAndStatus(userId, gmailMessageId, ReviewStatus.PENDING);
    }

    @Transactional
    public EmailReviewItem decide(User user, Long id, ReviewDecisionRequest req) {
        EmailReviewItem item = repo.findByIdAndUserId(id, user.getId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review item not found"));
        if (item.getStatus() != ReviewStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This item has already been resolved");
        }

        String decision = req.getDecision() == null ? "" : req.getDecision().trim().toUpperCase();
        com.marketai.learning.LearnedFieldRuleService.Before before = new com.marketai.learning.LearnedFieldRuleService.Before(
            EmailIntelType.fromLabel(item.getProposedType()), item.getAmount(), item.getTransactionDate(), item.getCounterparty());
        switch (decision) {
            case "REJECT":
                item.setStatus(ReviewStatus.REJECTED);
                break;
            case "ACCEPT":
                if (!importPayload(user, item, null, null, null, req.getCorrectedCategory())) {
                    importDecided(user, item, item.getProposedType(), item.getAmount(),
                        item.getTransactionDate(), item.getCounterparty(), req.getCorrectedCategory());
                }
                item.setStatus(ReviewStatus.ACCEPTED);
                break;
            case "EDIT":
                String type = req.getCorrectedType() != null ? req.getCorrectedType() : item.getProposedType();
                BigDecimal amount = req.getCorrectedAmount() != null ? req.getCorrectedAmount() : item.getAmount();
                LocalDate date = req.getCorrectedDate() != null ? req.getCorrectedDate() : item.getTransactionDate();
                String party = req.getCorrectedCounterparty() != null ? req.getCorrectedCounterparty() : item.getCounterparty();
                // Same classification: correct the extracted record in place, keeping every
                // field the form doesn't show (units, NAV, folio, bank, tenure...). A changed
                // classification is a different kind of record, rebuilt from the form.
                boolean sameType = EmailIntelType.fromLabel(type) == EmailIntelType.fromLabel(item.getProposedType());
                if (!sameType || !importPayload(user, item, req.getCorrectedAmount(), req.getCorrectedDate(),
                        req.getCorrectedCounterparty(), req.getCorrectedCategory())) {
                    importDecided(user, item, type, amount, date, party, req.getCorrectedCategory());
                }
                item.setProposedType(type);
                item.setAmount(amount);
                item.setTransactionDate(date);
                item.setCounterparty(trim(party, 200));
                item.setStatus(ReviewStatus.EDITED);
                break;
            default:
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "decision must be ACCEPT, EDIT or REJECT");
        }

        item.setResolvedAt(LocalDateTime.now());
        item.setResolutionNote(trim(req.getNote(), 500));
        EmailReviewItem saved = repo.save(item);
        // The events behind this item are now accounted for, by a person.
        ledger.onReviewDecision(user.getId(), item.getGmailMessageId(), item.getItemIndex(),
            item.getStatus() != ReviewStatus.REJECTED, req.getNote());
        if (learning != null) learning.afterDecision(user.getId(), saved, decision, req, before);
        return saved;
    }

    /**
     * Books the held-back record itself, with any corrections applied. Returns false when the
     * item has no stored record (older items, or a whole-email placeholder), so the caller
     * falls back to building one from the form.
     */
    private boolean importPayload(User user, EmailReviewItem item, BigDecimal amount, LocalDate date,
                                  String counterparty, String category) {
        ParsedEmail stored = readPayload(item.getParsedPayload());
        if (stored == null || stored.getType() == null || stored.getType() == ParsedEmail.Type.UNKNOWN) return false;
        if (!EmailIntelType.fromLabel(item.getProposedType()).isImportable()) {
            log.info("Review item {} accepted as {} — recorded as a judgement, no financial row created",
                item.getId(), item.getProposedType());
            return true;
        }
        ParsedEmail.ParsedEmailBuilder b = stored.toBuilder().userConfirmed(true);
        if (amount != null) b.amount(amount);
        if (date != null) {
            // The importer reads the date from the field its type uses: a deposit's start, a
            // card payment's payment date, everything else the transaction date.
            b.tradeDate(date);
            if (stored.getStartDate() != null) b.startDate(date);
            if (stored.getPaymentDate() != null) b.paymentDate(date);
        }
        if (counterparty != null) b.merchant(counterparty);
        if (category != null) b.category(ExpenseCategory.fromLabel(category).getLabel());
        runImport(user, item, b.build());
        return true;
    }

    /** Prefix of the note on an item the system closed itself, so it can be told from a person's decision. */
    public static final String AUTO_IGNORED = "Auto-ignored: ";

    /**
     * Closes a pending item the system can tell is nothing to book (promotion, security notice,
     * a figure the extractor invented, a bill payment on a card). The item is kept, as rejected,
     * with the reason in its note, so it can be audited but never waits for the user. No decision
     * is remembered as a rule: this is not the user's judgement.
     *
     * @return false when the item was no longer pending
     */
    @Transactional
    public boolean autoIgnore(EmailReviewItem item, String reason) {
        EmailReviewItem fresh = repo.findById(item.getId()).orElse(null);
        if (fresh == null || fresh.getStatus() != ReviewStatus.PENDING) return false;
        fresh.setStatus(ReviewStatus.REJECTED);
        fresh.setResolvedAt(LocalDateTime.now());
        fresh.setResolutionNote(trim(AUTO_IGNORED + reason, 500));
        repo.save(fresh);
        ledger.resolveItemRange(fresh.getUserId(), fresh.getGmailMessageId(), fresh.getItemIndex(), fresh.getItemIndex() + 1,
            AUTO_IGNORED + reason);
        log.info("Review item {} for user {} auto-ignored: {}", fresh.getId(), fresh.getUserId(), reason);
        return true;
    }

    /**
     * Puts back in the queue an item the system itself closed (never one a person decided), when the policy that
     * closed it has been withdrawn. The item is then read again like any waiting item.
     */
    @Transactional
    public boolean reopenAutoClosed(EmailReviewItem item, String why) {
        EmailReviewItem fresh = repo.findById(item.getId()).orElse(null);
        if (fresh == null || fresh.getStatus() != ReviewStatus.REJECTED || fresh.getResolutionNote() == null
                || !fresh.getResolutionNote().startsWith(AUTO_IGNORED)) return false;
        fresh.setStatus(ReviewStatus.PENDING);
        fresh.setResolvedAt(null);
        fresh.setResolutionNote(trim("Reopened: " + why, 500));
        repo.save(fresh);
        ledger.reopenItemRange(fresh.getUserId(), fresh.getGmailMessageId(), fresh.getItemIndex(), fresh.getItemIndex() + 1,
            "Reopened: " + why);
        log.info("Review item {} for user {} reopened: {}", fresh.getId(), fresh.getUserId(), why);
        return true;
    }

    public enum RetryResult { BOOKED, ALREADY_RECORDED, STILL_HELD, NO_RECORD }

    /**
     * Tries again to book the record a failed auto-save left in the queue — exactly the record the
     * extractor read, without a person's confirmation, so every check that held other items back
     * still applies. A line the importer now recognises as already recorded is closed; one it still
     * cannot book keeps waiting, with the importer's current reason.
     */
    public RetryResult retryBooking(User user, EmailReviewItem item) {
        return retryBooking(user, item, false);
    }

    /**
     * @param assumeOpening a sale whose history is still short after every source was tried: booked
     *        against a flagged, assumed opening position for the shortfall, which a later real purchase replaces
     */
    public RetryResult retryBooking(User user, EmailReviewItem item, boolean assumeOpening) {
        ParsedEmail stored = readPayload(item.getParsedPayload());
        if (stored == null || stored.getType() == null || stored.getType() == ParsedEmail.Type.UNKNOWN) return RetryResult.NO_RECORD;
        try {
            var outcome = importer.importParsedEmail(user.getId(), user,
                stored.toBuilder().userConfirmed(false).assumeOpening(assumeOpening).build(), item.getGmailMessageId());
            RetryResult result = markRetried(item.getId(), outcome == ParsedEmailImporter.ImportOutcome.IMPORTED
                ? RetryResult.BOOKED : RetryResult.ALREADY_RECORDED, null);
            if (assumeOpening && result == RetryResult.BOOKED) {
                repo.findById(item.getId()).ifPresent(fresh -> {
                    fresh.setResolutionNote(trim("Saved automatically: the purchase history was short after every source was "
                        + "tried, so the sale was booked against a flagged assumed opening position (cost assumed equal to the "
                        + "sale price). The real purchase replaces it when it is recorded.", 500));
                    repo.save(fresh);
                });
            }
            return result;
        } catch (com.marketai.gmail.service.ImportRejectedException e) {
            return markRetried(item.getId(), RetryResult.STILL_HELD, e.getMessage());
        } catch (Exception e) {
            log.info("Retry of review item {} failed again: {}", item.getId(), e.toString());
            return RetryResult.STILL_HELD;
        }
    }

    private RetryResult markRetried(Long itemId, RetryResult result, String newReason) {
        EmailReviewItem fresh = repo.findById(itemId).orElse(null);
        if (fresh == null || fresh.getStatus() != ReviewStatus.PENDING) return result;
        switch (result) {
            case BOOKED -> {
                fresh.setStatus(ReviewStatus.ACCEPTED);
                fresh.setResolutionNote("Saved automatically on retry.");
            }
            case ALREADY_RECORDED -> {
                fresh.setStatus(ReviewStatus.REJECTED);
                fresh.setResolutionNote(AUTO_IGNORED + "already recorded, so nothing more was added.");
            }
            case STILL_HELD -> {
                if (newReason != null) {
                    fresh.setReviewReason(trim(newReason, 500));
                    repo.save(fresh);
                }
                return result;
            }
            default -> {
                return result;
            }
        }
        fresh.setResolvedAt(LocalDateTime.now());
        repo.save(fresh);
        ledger.onReviewDecision(fresh.getUserId(), fresh.getGmailMessageId(), fresh.getItemIndex(),
            result == RetryResult.BOOKED, fresh.getResolutionNote());
        return result;
    }

    private static String writePayload(ParsedEmail pe) {
        if (pe == null) return null;
        try {
            return PAYLOAD_JSON.writeValueAsString(pe);
        } catch (Exception e) {
            // Not fatal to queueing — the item can still be approved through the form.
            log.warn("Could not store the extracted record for review: {}", e.getMessage());
            return null;
        }
    }

    private static ParsedEmail readPayload(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return PAYLOAD_JSON.readValue(json, ParsedEmail.class);
        } catch (Exception e) {
            log.warn("Stored review record could not be read: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Books a reviewed item through the normal importer. A classification with no bookable
     * target (transfer, MF switch, statement-only) is accepted as a *judgement* without
     * creating a financial record — confirming "this was a transfer" must not add income or
     * spending, which is the whole reason those types aren't auto-imported.
     */
    private void importDecided(User user, EmailReviewItem item, String typeName, BigDecimal amount,
                               LocalDate date, String counterparty, String category) {
        EmailIntelType type = EmailIntelType.fromLabel(typeName);
        if (type == EmailIntelType.UNKNOWN) {
            // Accepting "unknown" would record nothing and mark the email resolved — the loss the
            // queue exists to prevent. The person has to say what it is.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Say what this email is first — edit it and choose a type (or reject it if it isn't a transaction).");
        }
        if (!type.isImportable()) {
            log.info("Review item {} accepted as {} — recorded as a judgement, no financial row created",
                item.getId(), type);
            return;
        }
        if (amount == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "An amount is required to import this item — edit it and supply one.");
        }
        if (date == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "A transaction date is required to import this item — edit it and supply one.");
        }

        ParsedEmail pe = ParsedEmail.builder()
            .type(type.importAs())
            .amount(amount)
            .tradeDate(date)
            .merchant(counterparty)
            .category(category != null ? ExpenseCategory.fromLabel(category).getLabel() : null)
            .incomeSource(type == EmailIntelType.SALARY ? "Salary"
                        : type == EmailIntelType.INTEREST_CREDIT ? "Interest"
                        : type == EmailIntelType.RENTAL_INCOME ? "Rental" : null)
            .sourceDescription("Human-reviewed: " + type)
            .userConfirmed(true)
            .build();

        runImport(user, item, pe);
    }

    private void runImport(User user, EmailReviewItem item, ParsedEmail pe) {
        try {
            // Goes through the fingerprint gate like any other import, so accepting a review
            // item that already arrived via a parser cannot create a second record.
            var outcome = importer.importParsedEmail(user.getId(), user, pe, item.getGmailMessageId());
            if (outcome != com.marketai.gmail.service.ParsedEmailImporter.ImportOutcome.IMPORTED) {
                // Nothing was written; approving it must not read as though it was booked.
                throw new ResponseStatusException(HttpStatus.CONFLICT, outcome == com.marketai.gmail.service.ParsedEmailImporter.ImportOutcome.CONFLICT
                    ? "Nothing was added: a recorded transaction carries the same reference with different details. It has been flagged for you to check."
                    : "Nothing was added: this transaction is already recorded. Reject this item to clear it.");
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (com.marketai.gmail.service.ImportRejectedException e) {
            // The item still can't be booked as-is (e.g. no saved card for a bill yet). A 409
            // with the reason tells the person what to fix; it is not a server fault.
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                "Could not import this item: " + e.getMessage());
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }
}
