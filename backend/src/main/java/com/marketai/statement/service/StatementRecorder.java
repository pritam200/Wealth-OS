package com.marketai.statement.service;

import com.marketai.statement.domain.*;
import com.marketai.statement.repo.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The single door every statement walks through, whichever way it arrived. It stores the original
 * bytes, makes sure there is exactly one {@link Statement} per distinct file, and records the
 * arrival so a duplicate adds provenance instead of vanishing.
 *
 * <p>Runs in its own transaction: recording a statement must never be rolled back by, nor roll back,
 * the import that surrounds it. Callers should still treat a failure as non-fatal — the original is
 * a convenience for the user, the import is the job.
 */
@Service
@Slf4j
public class StatementRecorder {

    public static final int MAX_BYTES = 25_000_000;

    /** What a caller knows about an arrival. Only {@code userId}, {@code bytes} and {@code source} are required. */
    public record Request(Long userId, byte[] bytes, String filename, StatementSourceKind source,
                          String gmailMessageId, String sender, String subject, Instant receivedAt,
                          String externalRef, StatementType typeHint, String institutionHint, String accountHint,
                          String text) {

        public static Request gmail(Long userId, byte[] bytes, String filename, String messageId, String sender,
                                    String subject, Instant receivedAt) {
            return new Request(userId, bytes, filename, StatementSourceKind.GMAIL, messageId, sender, subject,
                receivedAt, null, null, null, null, null);
        }

        public static Request upload(Long userId, byte[] bytes, String filename) {
            return new Request(userId, bytes, filename, StatementSourceKind.MANUAL_UPLOAD, null, null, null,
                Instant.now(), null, null, null, null, null);
        }

        public Request withHints(StatementType type, String institution, String account) {
            return new Request(userId, bytes, filename, source, gmailMessageId, sender, subject, receivedAt,
                externalRef, type, institution, account, text);
        }

        public Request withText(String t) {
            return new Request(userId, bytes, filename, source, gmailMessageId, sender, subject, receivedAt,
                externalRef, typeHint, institutionHint, accountHint, t);
        }
    }

    public record Recorded(Statement statement, boolean newStatement, boolean newArrival, boolean exactDuplicate) {}

    private final StatementStore store;
    private final StatementRepository statements;
    private final StatementArrivalRepository arrivals;
    private final StatementFailedRowRepository failedRows;
    private final StatementTransactionLinkRepository links;
    private final DocumentReader reader;
    private final TransactionTemplate tx;

    public StatementRecorder(StatementStore store, StatementRepository statements, StatementArrivalRepository arrivals,
                             StatementFailedRowRepository failedRows, StatementTransactionLinkRepository links,
                             DocumentReader reader, PlatformTransactionManager txManager) {
        this.store = store;
        this.statements = statements;
        this.arrivals = arrivals;
        this.failedRows = failedRows;
        this.links = links;
        this.reader = reader;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Records an arrival. Idempotent for a Gmail attachment seen again; a manual upload is always a new arrival. */
    public Recorded record(Request req) {
        validate(req);
        try {
            return tx.execute(s -> doRecord(req));
        } catch (DataIntegrityViolationException race) {
            // Two syncs stored the same file at once; the second pass finds what the first wrote.
            return tx.execute(s -> doRecord(req));
        }
    }

    private static void validate(Request req) {
        if (req.userId() == null) throw new IllegalArgumentException("userId is required");
        if (req.bytes() == null || req.bytes().length == 0) throw new IllegalArgumentException("The file is empty.");
        if (req.bytes().length > MAX_BYTES) throw new IllegalArgumentException("The file is too large.");
        if (req.source() == null) throw new IllegalArgumentException("source is required");
    }

    private Recorded doRecord(Request req) {
        Long userId = req.userId();
        StatementFormat format = StatementFormat.sniff(req.bytes(), StatementFormat.fromFilename(req.filename()));
        StatementFile file = store.store(userId, req.bytes(), format.contentType());

        Optional<Statement> existing = statements.findByUserIdAndFileId(userId, file.getId());
        boolean isNew = existing.isEmpty();
        Statement st = existing.orElseGet(() -> statements.saveAndFlush(newStatement(req, file, format)));
        if (!isNew) fillMissingMetadata(st, req, format);

        String ref = externalRef(req);
        boolean newArrival = true;
        if (ref != null && arrivals.findByStatementIdAndExternalRef(st.getId(), ref).isPresent()) newArrival = false;
        if (newArrival) {
            arrivals.save(StatementArrival.builder()
                .statementId(st.getId()).userId(userId).sourceKind(req.source()).externalRef(ref)
                .gmailMessageId(req.gmailMessageId()).originalFilename(cut(req.filename(), 255))
                .sender(cut(req.sender(), 255)).subject(cut(req.subject(), 500)).receivedAt(req.receivedAt())
                .build());
        }
        refreshProbableDuplicate(st);
        statements.save(st);
        return new Recorded(st, isNew, newArrival, !isNew);
    }

    private Statement newStatement(Request req, StatementFile file, StatementFormat format) {
        boolean locked = format == StatementFormat.PDF && reader.isEncryptedPdf(req.bytes());
        String text = req.text() != null ? req.text() : locked ? null : reader.headText(req.bytes(), format, null);
        StatementClassifier.Meta meta = StatementClassifier.classify(
            StatementClassifier.Hints.of(req.filename(), req.subject(), req.sender(), text));

        StatementType type = req.typeHint() != null ? req.typeHint() : meta.type();
        String institution = firstNonBlank(req.institutionHint(), meta.institution());
        String mask = req.accountHint() != null ? StatementClassifier.maskNumber(req.accountHint()) : null;
        if (mask == null) mask = meta.accountMask();

        return Statement.builder()
            .userId(req.userId()).fileId(file.getId()).statementType(type).fileFormat(format)
            .institution(cut(institution, 120)).accountMask(mask)
            .periodStart(meta.periodStart()).periodEnd(meta.periodEnd()).statementDate(meta.statementDate())
            .originalFilename(cut(req.filename(), 255)).sourceKind(req.source())
            .passwordProtected(locked)
            .processingStatus(locked ? ProcessingStatus.LOCKED : ProcessingStatus.RECEIVED)
            .processingNote(locked ? "Password-protected PDF — stored as received, not opened yet." : null)
            .build();
    }

    /** A second arrival of the same bytes can bring what the first did not (a subject line naming the month). */
    private void fillMissingMetadata(Statement st, Request req, StatementFormat format) {
        boolean needs = st.getInstitution() == null || st.getAccountMask() == null || st.getPeriodEnd() == null
            || st.getStatementType() == StatementType.OTHER;
        if (!needs) return;
        StatementClassifier.Meta meta = StatementClassifier.classify(
            StatementClassifier.Hints.of(req.filename(), req.subject(), req.sender(), req.text()));
        if (st.getStatementType() == StatementType.OTHER) {
            StatementType t = req.typeHint() != null ? req.typeHint() : meta.type();
            if (t != StatementType.OTHER) st.setStatementType(t);
        }
        if (st.getInstitution() == null) st.setInstitution(cut(firstNonBlank(req.institutionHint(), meta.institution()), 120));
        if (st.getAccountMask() == null) {
            String m = req.accountHint() != null ? StatementClassifier.maskNumber(req.accountHint()) : meta.accountMask();
            st.setAccountMask(m);
        }
        if (st.getPeriodEnd() == null && meta.periodEnd() != null) {
            st.setPeriodStart(meta.periodStart());
            st.setPeriodEnd(meta.periodEnd());
        }
        if (st.getStatementDate() == null) st.setStatementDate(meta.statementDate());
    }

    private static String externalRef(Request req) {
        if (req.externalRef() != null) return cut(req.externalRef(), 400);
        if (req.source() == StatementSourceKind.GMAIL && req.gmailMessageId() != null) {
            return cut(req.gmailMessageId() + "|" + (req.filename() == null ? "" : req.filename()), 400);
        }
        return null;
    }

    // ------------------------------------------------------------------ probable duplicates

    /** Same institution, account and kind, with an overlapping period, recorded earlier. */
    void refreshProbableDuplicate(Statement st) {
        st.setProbableDuplicateOfId(null);
        if (st.getId() == null || st.getInstitution() == null || st.getAccountMask() == null || st.getPeriodEnd() == null) return;
        LocalDate start = st.getPeriodStart() != null ? st.getPeriodStart() : st.getPeriodEnd();
        statements.findByUserIdAndInstitutionIgnoreCaseAndAccountMask(st.getUserId(), st.getInstitution(), st.getAccountMask())
            .stream()
            .filter(o -> !o.getId().equals(st.getId()) && o.getId() < st.getId())
            .filter(o -> o.getStatementType() == st.getStatementType())
            .filter(o -> overlaps(start, st.getPeriodEnd(), o))
            .map(Statement::getId).min(Long::compare)
            .ifPresent(st::setProbableDuplicateOfId);
    }

    public static boolean overlaps(LocalDate start, LocalDate end, Statement other) {
        if (other.getPeriodEnd() == null) return false;
        LocalDate os = other.getPeriodStart() != null ? other.getPeriodStart() : other.getPeriodEnd();
        return !start.isAfter(other.getPeriodEnd()) && !os.isAfter(end);
    }

    // ------------------------------------------------------------------ results

    public void markProcessing(Long userId, Long statementId) {
        tx.executeWithoutResult(s -> statements.findByIdAndUserId(statementId, userId).ifPresent(st -> {
            if (st.getProcessingStatus() == ProcessingStatus.PROCESSED || st.getProcessingStatus() == ProcessingStatus.PARTIAL) return;
            st.setProcessingStatus(ProcessingStatus.PROCESSING);
            statements.save(st);
        }));
    }

    /** Stores what reading the statement produced: status, counts, failed rows and links to its records. */
    public void complete(Long userId, Long statementId, ProcessingOutcome out) {
        tx.executeWithoutResult(s -> statements.findByIdAndUserId(statementId, userId).ifPresent(st -> {
            // A later arrival that could not be unlocked never undoes a successful earlier read of the same file.
            if (out.status() == ProcessingStatus.LOCKED
                && (st.getProcessingStatus() == ProcessingStatus.PROCESSED || st.getProcessingStatus() == ProcessingStatus.PARTIAL))
                return;
            st.setProcessingStatus(out.status());
            st.setReconciliationState(out.reconciliation());
            st.setExtractedCount(out.extracted());
            st.setImportedCount(out.imported());
            st.setDuplicateCount(out.duplicates());
            st.setFailedCount(Math.max(out.failed(), out.failedRows().size()));
            st.setProcessingNote(cut(out.note(), 1000));
            st.setLastProcessedAt(Instant.now());
            if (out.status() == ProcessingStatus.LOCKED) st.setPasswordProtected(true);
            if (out.type() != null && out.type() != StatementType.OTHER) st.setStatementType(out.type());
            if (out.institution() != null && !out.institution().isBlank()) st.setInstitution(cut(out.institution(), 120));
            if (out.periodEnd() != null) {
                st.setPeriodStart(out.periodStart());
                st.setPeriodEnd(out.periodEnd());
            }
            refreshProbableDuplicate(st);
            statements.save(st);

            if (out.status() != ProcessingStatus.LOCKED) {
                failedRows.deleteByStatementId(st.getId());
                int i = 0;
                for (ProcessingOutcome.FailedRow r : out.failedRows()) {
                    failedRows.save(StatementFailedRow.builder().statementId(st.getId()).userId(userId).rowIndex(++i)
                        .rawText(cut(r.rawText(), 2000)).reason(cut(r.reason(), 500)).build());
                }
            }
            for (ProcessingOutcome.LinkRef l : out.links()) addLink(userId, st.getId(), l.type(), l.id());
        }));
    }

    /** Idempotent: a record is linked to a statement once. */
    public void addLink(Long userId, Long statementId, LinkedEntityType type, Long entityId) {
        if (entityId == null || links.existsByStatementIdAndEntityTypeAndEntityId(statementId, type, entityId)) return;
        links.save(StatementTransactionLink.builder().statementId(statementId).userId(userId)
            .entityType(type).entityId(entityId).build());
    }

    /** Never throws: a failure to keep the original must not fail the import that is running. */
    public Optional<Recorded> recordQuietly(Request req) {
        try {
            return Optional.of(record(req));
        } catch (RuntimeException e) {
            log.warn("Could not store the original of {} for user {}: {}", req.filename(), req.userId(), e.getMessage());
            return Optional.empty();
        }
    }

    /** Statements for one user that match a stored file hash — used by backfill to skip what it already has. */
    List<Statement> forUser(Long userId) { return statements.findByUserIdOrderByImportedAtDesc(userId); }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
