package com.marketai.statement.service;

import com.marketai.cas.CasImportService;
import com.marketai.dataplatform.service.CsvImportService;
import com.marketai.gmail.entity.DocumentCounts;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.service.EmailLLMParserService;
import com.marketai.statement.repo.StatementArrivalRepository;
import com.marketai.statement.domain.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.*;
import java.util.function.Supplier;

/**
 * What the import paths call. Every method is safe to call from inside an import: it never throws,
 * and anything that reads the records an import just wrote waits until that import has committed,
 * because the statement's own transactions cannot see uncommitted rows.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StatementIntake {

    private final StatementRecorder recorder;
    private final StatementLinkService linkService;
    private final StatementArrivalRepository arrivalRepo;

    @PersistenceContext
    private EntityManager em;

    /** Stores the original and marks it as being read. Empty only if storing failed. */
    public Optional<Long> begin(StatementRecorder.Request req) {
        return recorder.recordQuietly(req).map(r -> {
            Statement st = r.statement();
            if (st.getProcessingStatus() != ProcessingStatus.LOCKED || !st.isPasswordProtected()) {
                try { recorder.markProcessing(req.userId(), st.getId()); }
                catch (RuntimeException e) { log.warn("Could not mark statement {} as processing: {}", st.getId(), e.getMessage()); }
            }
            return st.getId();
        });
    }

    /** Runs {@code outcome} once the surrounding transaction (if any) has committed; a rollback records a failure. */
    public void completeWhenCommitted(Long userId, Long statementId, Supplier<ProcessingOutcome> outcome) {
        if (statementId == null) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            completeNow(userId, statementId, outcome);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) completeNow(userId, statementId, outcome);
                else completeNow(userId, statementId, () ->
                    ProcessingOutcome.failed("The import was rolled back, so nothing from this statement was kept. The original is stored; reprocess it to try again."));
            }
        });
    }

    private void completeNow(Long userId, Long statementId, Supplier<ProcessingOutcome> outcome) {
        try {
            recorder.complete(userId, statementId, outcome.get());
        } catch (RuntimeException e) {
            log.warn("Could not record the outcome of statement {}: {}", statementId, e.getMessage());
        }
    }

    public void complete(Long userId, Long statementId, ProcessingOutcome outcome) {
        completeNow(userId, statementId, () -> outcome);
    }

    /** A wrong or missing password is a locked document, not a failed one. */
    public ProcessingOutcome failureOutcome(String reason) {
        String r = reason == null ? "Could not read this statement." : reason;
        return r.toLowerCase(Locale.ROOT).contains("password") ? ProcessingOutcome.locked(r) : ProcessingOutcome.failed(r);
    }

    // ------------------------------------------------------------------ outcomes

    public ProcessingOutcome casOutcome(Long userId, CasImportService.Summary s, Collection<Long> touched,
                                        List<String> unparsed, List<String> rejectedErrors) {
        List<ProcessingOutcome.FailedRow> rows = new ArrayList<>();
        for (String line : unparsed == null ? List.<String>of() : unparsed) {
            rows.add(new ProcessingOutcome.FailedRow(line, "Looked like a transaction line but could not be read"));
        }
        for (String e : rejectedErrors == null ? List.<String>of() : rejectedErrors) {
            rows.add(new ProcessingOutcome.FailedRow(null, "Rejected on import: " + e));
        }
        boolean unitsOff = s.warnings().stream().anyMatch(w -> w.contains("don't add up") || w.contains("doesn't match"));
        ReconciliationState recon = unitsOff ? ReconciliationState.DIFFERENCES
            : s.holdings().stream().allMatch(CasImportService.SchemeSummary::unitsReconcile) && !s.holdings().isEmpty()
                ? ReconciliationState.RECONCILED : ReconciliationState.NOT_RECONCILED;
        int failed = s.rejected() + (unparsed == null ? 0 : unparsed.size());
        String note = (s.kind() == CasImportService.Kind.DEMAT ? "Demat statement: " + s.schemes() + " holding(s)"
            : "Mutual-fund CAS: " + s.schemes() + " scheme(s)") + ", " + s.created() + " new record(s), "
            + s.duplicated() + " already recorded" + (s.warnings().isEmpty() ? "" : ". " + String.join(" ", s.warnings()));
        return new ProcessingOutcome(failed > 0 ? ProcessingStatus.PARTIAL : ProcessingStatus.PROCESSED, recon,
            s.rows(), s.created(), s.duplicated(), failed, note, rows,
            linkService.canonicalLinks(userId, touched == null ? Set.of() : touched),
            s.kind() == CasImportService.Kind.DEMAT ? StatementType.DEMAT : StatementType.MF_CAS,
            null, s.periodFrom(), s.periodTo());
    }

    public ProcessingOutcome csvOutcome(Long userId, CsvImportService.Summary s, Collection<Long> touched, StatementType type) {
        List<ProcessingOutcome.FailedRow> rows = new ArrayList<>();
        for (String e : s.errors()) rows.add(new ProcessingOutcome.FailedRow(null, e));
        if (s.rejected() > rows.size()) {
            rows.add(new ProcessingOutcome.FailedRow(null, (s.rejected() - rows.size()) + " more row(s) were rejected (only the first 25 reasons are kept)."));
        }
        return new ProcessingOutcome(s.rejected() > 0 ? ProcessingStatus.PARTIAL : ProcessingStatus.PROCESSED,
            ReconciliationState.NOT_RECONCILED, s.rows(), s.created(), s.duplicated(), s.rejected(),
            "File import: " + s.created() + " new, " + s.duplicated() + " already present"
                + (s.rejected() > 0 ? ", " + s.rejected() + " rejected" : ""),
            rows, linkService.canonicalLinks(userId, touched == null ? Set.of() : touched),
            type, null, s.earliest(), s.latest());
    }

    /** A broker holdings statement that was compared with the portfolio; the comparison is its reconciliation. */
    public ProcessingOutcome brokerOutcome(int rows, int differences, String summary, java.time.LocalDate asOf) {
        return new ProcessingOutcome(ProcessingStatus.PROCESSED,
            differences == 0 ? ReconciliationState.RECONCILED : ReconciliationState.DIFFERENCES,
            rows, 0, 0, 0, summary, List.of(), List.of(), StatementType.BROKER, null, null, asOf);
    }

    /** The outcome of the model-and-rules reader that handles bank, card and broker documents. */
    public ProcessingOutcome llmOutcome(Long userId, EmailLLMParserService.Result r, String gmailMessageId, int itemIndexBase) {
        int accounted = r.getImported() + r.getDuplicates() + r.getResolved();
        List<ProcessingOutcome.FailedRow> rows = reviewRows(userId, gmailMessageId, itemIndexBase);
        if (r.getRejected() > 0) {
            rows.add(new ProcessingOutcome.FailedRow(null, r.getRejected() + " line(s) were rejected by validation and not imported."));
        }
        if (r.isIncomplete()) {
            rows.add(new ProcessingOutcome.FailedRow(null, "Part of the document could not be read: " + (r.getDetail() == null ? "extraction was incomplete." : r.getDetail())));
        }
        int failed = rows.size() > 0 ? Math.max(rows.size(), r.getQueuedForReview() + r.getRejected()) : 0;

        ProcessingStatus status;
        if (r.isIncomplete()) status = accounted > 0 ? ProcessingStatus.PARTIAL : ProcessingStatus.FAILED;
        else if (r.getQueuedForReview() > 0 || r.getRejected() > 0) status = ProcessingStatus.PARTIAL;
        else status = ProcessingStatus.PROCESSED;

        ReconciliationState recon = "MATCHED".equals(r.getTotalsCheck()) ? ReconciliationState.RECONCILED
            : "MISMATCHED".equals(r.getTotalsCheck()) ? ReconciliationState.DIFFERENCES : ReconciliationState.NOT_RECONCILED;
        String note = r.getImported() + " imported, " + r.getDuplicates() + " already recorded"
            + (r.getQueuedForReview() > 0 ? ", " + r.getQueuedForReview() + " waiting for review" : "")
            + (r.getTotalsDetail() != null ? ". " + r.getTotalsDetail() : "")
            + (accounted == 0 && r.getQueuedForReview() == 0 && r.getDetail() != null ? ". " + r.getDetail() : "");
        return new ProcessingOutcome(status, recon, r.getExtracted(), r.getImported(), r.getDuplicates(), failed,
            note, rows, List.of(), null, null, null, null);
    }

    @SuppressWarnings("unchecked")
    private List<ProcessingOutcome.FailedRow> reviewRows(Long userId, String gmailMessageId, int itemIndexBase) {
        List<ProcessingOutcome.FailedRow> out = new ArrayList<>();
        if (gmailMessageId == null) return out;
        try {
            List<Object[]> rows = em.createQuery(
                "select r.counterparty, r.amount, r.transactionDate, r.reviewReason, r.evidence from EmailReviewItem r "
                    + "where r.userId = :u and r.gmailMessageId = :m and r.itemIndex between :a and :b "
                    + "and r.status = com.marketai.ai.review.entity.ReviewStatus.PENDING order by r.itemIndex")
                .setParameter("u", userId).setParameter("m", gmailMessageId)
                .setParameter("a", itemIndexBase - 1).setParameter("b", itemIndexBase + 999)
                .setMaxResults(200).getResultList();
            for (Object[] r : rows) {
                String raw = r[4] != null ? String.valueOf(r[4])
                    : (r[2] != null ? r[2] + " " : "") + (r[0] != null ? r[0] + " " : "") + (r[1] != null ? r[1] : "");
                out.add(new ProcessingOutcome.FailedRow(raw.isBlank() ? null : raw.trim(),
                    "Waiting for review: " + (r[3] != null ? r[3] : "needs a person to confirm")));
            }
        } catch (RuntimeException e) {
            log.debug("Review items unavailable for {}: {}", gmailMessageId, e.getMessage());
        }
        return out;
    }

    /** Completes a Gmail-delivered statement from what the reader reported, once the surrounding import commits. */
    public void completeGmail(Long userId, Long statementId, EmailLLMParserService.Result r, String gmailMessageId, int itemIndexBase) {
        completeWhenCommitted(userId, statementId, () -> {
            linkEmailRecords(userId, gmailMessageId);
            return llmOutcome(userId, r, gmailMessageId, itemIndexBase);
        });
    }

    /** After a Gmail statement completes: link it to the records booked from its message. */
    public void linkEmailRecords(Long userId, String gmailMessageId) {
        if (gmailMessageId == null) return;
        try {
            linkService.syncEmailLinks(userId, gmailMessageId);
        } catch (RuntimeException e) {
            log.warn("Could not link records of message {}: {}", gmailMessageId, e.getMessage());
        }
    }

    /** Stores an original that arrived by forwarded email, under the provenance reference the backfill also uses. */
    public Optional<Long> beginForwarded(Long userId, byte[] bytes, String filename, String sender, String subject,
                                         String sha256, java.time.LocalDateTime receivedAt) {
        if (bytes == null || bytes.length == 0) return Optional.empty();
        var req = new StatementRecorder.Request(userId, bytes, filename, StatementSourceKind.INTEGRATION, null, sender,
            subject, receivedAt == null ? null : receivedAt.atZone(java.time.ZoneId.systemDefault()).toInstant(),
            forwardedRef(sha256, receivedAt), StatementType.MF_CAS, null, null, null);
        return begin(req);
    }

    public static String forwardedRef(String sha256, java.time.LocalDateTime receivedAt) {
        return "inbound:" + sha256 + ":" + receivedAt;
    }

    public Optional<Long> statementIdForRef(Long userId, String ref) {
        return arrivalRepo.findFirstByUserIdAndExternalRefOrderByIdDesc(userId, ref).map(StatementArrival::getStatementId);
    }

    // ------------------------------------------------------------------ Gmail PDF hooks

    /**
     * Called by the PDF import right after it downloads an attachment: keeps the original exactly as
     * received (still locked, if it is) and records the arrival. Safe to call on every attempt — the
     * same message and file add nothing the second time.
     */
    public void keepGmailOriginal(Long userId, byte[] bytes, String filename, String gmailMessageId, String sender,
                                  String subject, java.time.LocalDateTime seenAt) {
        if (bytes == null || bytes.length == 0 || gmailMessageId == null) return;
        java.time.Instant seen = seenAt == null ? null : seenAt.atZone(java.time.ZoneId.systemDefault()).toInstant();
        recorder.recordQuietly(StatementRecorder.Request.gmail(userId, bytes, filename, gmailMessageId, sender, subject, seen));
    }

    /** Called when the PDF import has finished with an attachment: copies its outcome onto the statement. */
    public void settleGmailOriginal(Long userId, PendingPdf pdf) {
        if (pdf == null || pdf.getGmailMessageId() == null) return;
        try {
            String ref = pdf.getGmailMessageId() + "|" + (pdf.getFilename() == null ? "" : pdf.getFilename());
            arrivalRepo.findFirstByUserIdAndExternalRefOrderByIdDesc(userId, ref).ifPresent(a -> {
                recorder.complete(userId, a.getStatementId(), outcomeOf(pdf));
                linkEmailRecords(userId, pdf.getGmailMessageId());
            });
        } catch (RuntimeException e) {
            log.warn("Could not settle the statement for message {}: {}", pdf.getGmailMessageId(), e.getMessage());
        }
    }

    /** What the Gmail pipeline already recorded about a document, in the statement's terms. */
    public static ProcessingOutcome outcomeOf(PendingPdf p) {
        String status = p.getStatus() == null ? "" : p.getStatus();
        DocumentCounts c = p.getCounts();
        int extracted = c != null && c.getExtracted() != null ? c.getExtracted() : p.getTradesExtracted() == null ? 0 : p.getTradesExtracted();
        int imported = c != null && c.getImported() != null ? c.getImported() : p.getTradesImported() == null ? 0 : p.getTradesImported();
        int dups = c != null && c.getDuplicates() != null ? c.getDuplicates() : 0;
        int failed = c != null && c.getFailed() != null ? c.getFailed() : 0;
        int review = c != null && c.getNeedsReview() != null ? c.getNeedsReview() : 0;
        String note = p.getResultSummary();
        ReconciliationState recon = c == null ? ReconciliationState.NOT_RECONCILED
            : "MATCHED".equals(c.getTotalsCheck()) ? ReconciliationState.RECONCILED
            : "MISMATCHED".equals(c.getTotalsCheck()) ? ReconciliationState.DIFFERENCES : ReconciliationState.NOT_RECONCILED;
        ProcessingStatus ps = switch (status) {
            case "NEEDS_PASSWORD", "PASSWORD_FAILED" -> ProcessingStatus.LOCKED;
            case "IMPORTED", "NO_TRANSACTION", "DUPLICATE_DOCUMENT" -> failed + review > 0 ? ProcessingStatus.PARTIAL : ProcessingStatus.PROCESSED;
            case "IN_REVIEW" -> ProcessingStatus.PARTIAL;
            case "FAILED", "NEEDS_OCR" -> ProcessingStatus.FAILED;
            default -> ProcessingStatus.RECEIVED;
        };
        return new ProcessingOutcome(ps, recon, extracted, imported, dups, failed + review, note, List.of(), List.of(),
            null, null, null, null);
    }
}
