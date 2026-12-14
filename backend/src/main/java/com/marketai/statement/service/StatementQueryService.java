package com.marketai.statement.service;

import com.marketai.statement.api.StatementDtos.*;
import com.marketai.statement.domain.*;
import com.marketai.statement.repo.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Reads statements back for the user. Every method takes the caller's id and every query filters on
 * it; a statement that exists but belongs to someone else answers exactly like one that does not.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StatementQueryService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final int MAX_PAGE = 100;

    private final StatementRepository statements;
    private final StatementFileRepository files;
    private final StatementArrivalRepository arrivals;
    private final StatementTransactionLinkRepository links;
    private final StatementFailedRowRepository failedRows;
    private final StatementStore store;
    private final DocumentReader reader;
    private final StatementLinkService linkService;

    @PersistenceContext
    private EntityManager em;

    /** The filters of the list screen; any may be null. */
    public record Filter(String q, StatementType type, Integer year, String institution, String account,
                         LocalDate from, LocalDate to, ProcessingStatus status, String sort) {}

    public PageResponse<StatementSummary> list(Long userId, Filter f, int page, int size) {
        int safeSize = Math.max(1, Math.min(size, MAX_PAGE));
        Sort sort = "period".equalsIgnoreCase(f.sort())
            ? Sort.by(Sort.Order.desc("periodEnd").nullsLast(), Sort.Order.desc("importedAt"))
            : Sort.by(Sort.Order.desc("importedAt"), Sort.Order.desc("id"));
        Page<Statement> result = statements.findAll(spec(userId, f), PageRequest.of(Math.max(0, page), safeSize, sort));
        return new PageResponse<>(summaries(userId, result.getContent()), result.getNumber(), safeSize,
            result.getTotalElements(), result.getTotalPages());
    }

    static Specification<Statement> spec(Long userId, Filter f) {
        return (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.equal(root.get("userId"), userId));
            if (f.type() != null) p.add(cb.equal(root.get("statementType"), f.type()));
            if (f.status() != null) p.add(cb.equal(root.get("processingStatus"), f.status()));
            if (f.institution() != null && !f.institution().isBlank()) {
                p.add(cb.like(cb.lower(root.get("institution")), "%" + escape(f.institution().trim().toLowerCase(Locale.ROOT)) + "%", '\\'));
            }
            if (f.account() != null && !f.account().isBlank()) {
                p.add(cb.like(cb.lower(root.get("accountMask")), "%" + escape(f.account().trim().toLowerCase(Locale.ROOT)) + "%", '\\'));
            }
            if (f.q() != null && !f.q().isBlank()) {
                String like = "%" + escape(f.q().trim().toLowerCase(Locale.ROOT)) + "%";
                p.add(cb.or(
                    cb.like(cb.lower(root.get("institution")), like, '\\'),
                    cb.like(cb.lower(root.get("accountMask")), like, '\\'),
                    cb.like(cb.lower(root.get("originalFilename")), like, '\\')));
            }
            if (f.year() != null) {
                LocalDate start = LocalDate.of(f.year(), 1, 1), end = LocalDate.of(f.year(), 12, 31);
                p.add(overlapping(cb, root, start, end));
            }
            if (f.from() != null || f.to() != null) {
                LocalDate start = f.from() != null ? f.from() : LocalDate.of(1990, 1, 1);
                LocalDate end = f.to() != null ? f.to() : LocalDate.of(2999, 12, 31);
                p.add(overlapping(cb, root, start, end));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
    }

    /** Covers the statement's period; when it has none, its statement date; failing both, the day it was imported. */
    private static Predicate overlapping(jakarta.persistence.criteria.CriteriaBuilder cb,
                                         jakarta.persistence.criteria.Root<Statement> root, LocalDate start, LocalDate end) {
        Predicate hasPeriod = cb.isNotNull(root.get("periodEnd"));
        Predicate periodOverlaps = cb.and(
            cb.greaterThanOrEqualTo(root.<LocalDate>get("periodEnd"), start),
            cb.or(cb.isNull(root.get("periodStart")), cb.lessThanOrEqualTo(root.<LocalDate>get("periodStart"), end)));
        Predicate stmtDate = cb.and(cb.isNull(root.get("periodEnd")), cb.isNotNull(root.get("statementDate")),
            cb.between(root.<LocalDate>get("statementDate"), start, end));
        Predicate imported = cb.and(cb.isNull(root.get("periodEnd")), cb.isNull(root.get("statementDate")),
            cb.greaterThanOrEqualTo(root.<Instant>get("importedAt"), start.atStartOfDay(IST).toInstant()),
            cb.lessThan(root.<Instant>get("importedAt"), end.plusDays(1).atStartOfDay(IST).toInstant()));
        return cb.or(cb.and(hasPeriod, periodOverlaps), stmtDate, imported);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public Statement require(Long userId, Long id) {
        return statements.findByIdAndUserId(id, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Statement not found"));
    }

    public StatementDetail detail(Long userId, Long id) {
        Statement st = require(userId, id);
        StatementFile file = files.findByIdAndUserId(st.getFileId(), userId).orElse(null);
        List<StatementArrival> arr = arrivals.findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(id, userId);
        List<StatementTransactionLink> ls = links.findByStatementIdAndUserIdOrderByIdAsc(id, userId);
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (StatementTransactionLink l : ls) byType.merge(l.getEntityType().name(), 1, Integer::sum);
        return new StatementDetail(summary(st, arr.size(), file != null ? file.getSizeBytes() : 0), file != null ? file.getSha256() : null,
            arr.stream().map(StatementQueryService::arrival).toList(), duplicates(userId, st), ls.size(), byType);
    }

    /** Statements that repeat this one: earlier ones it probably duplicates, and later ones that probably duplicate it. */
    List<DuplicateRef> duplicates(Long userId, Statement st) {
        List<DuplicateRef> out = new ArrayList<>();
        if (st.getInstitution() == null || st.getAccountMask() == null || st.getPeriodEnd() == null) return out;
        LocalDate start = st.getPeriodStart() != null ? st.getPeriodStart() : st.getPeriodEnd();
        for (Statement o : statements.findByUserIdAndInstitutionIgnoreCaseAndAccountMask(userId, st.getInstitution(), st.getAccountMask())) {
            if (o.getId().equals(st.getId()) || o.getStatementType() != st.getStatementType()) continue;
            if (!StatementRecorder.overlaps(start, st.getPeriodEnd(), o)) continue;
            out.add(new DuplicateRef(o.getId(), o.getId() < st.getId() ? "EARLIER" : "LATER", o.getInstitution(), o.getAccountMask(),
                o.getPeriodStart(), o.getPeriodEnd(), o.getOriginalFilename(), o.getImportedAt()));
        }
        out.sort(Comparator.comparing(DuplicateRef::id));
        return out;
    }

    public List<FailedRowDto> failedRows(Long userId, Long id) {
        require(userId, id);
        return failedRows.findByStatementIdAndUserIdOrderByRowIndexAsc(id, userId).stream()
            .map(r -> new FailedRowDto(r.getRowIndex(), r.getRawText(), r.getReason())).toList();
    }

    public List<String> institutions(Long userId) {
        return statements.findByUserIdOrderByImportedAtDesc(userId).stream()
            .map(Statement::getInstitution).filter(Objects::nonNull).distinct().sorted().toList();
    }

    /** The original bytes and the name to offer them under. */
    public record Original(byte[] bytes, String contentType, String filename, StatementFormat format) {}

    public Original original(Long userId, Long id) {
        Statement st = require(userId, id);
        var stored = store.read(userId, st.getFileId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The stored original is missing"));
        String name = st.getOriginalFilename() != null ? st.getOriginalFilename() : "statement-" + id + extension(st.getFileFormat());
        return new Original(stored.bytes(), stored.file().getContentType(), name, st.getFileFormat());
    }

    public TablePreview preview(Long userId, Long id) {
        Original o = original(userId, id);
        if (o.format() == StatementFormat.PDF) return new TablePreview("PDF", List.of(), false);
        List<List<String>> rows = reader.previewTable(o.bytes(), o.format(), DocumentReader.PREVIEW_ROWS + 1);
        boolean truncated = rows.size() > DocumentReader.PREVIEW_ROWS;
        return new TablePreview(rows.isEmpty() ? "NONE" : "TABLE", truncated ? rows.subList(0, DocumentReader.PREVIEW_ROWS) : rows, truncated);
    }

    /** Re-evaluates a statement's reconciliation from the ledger's own state and stores a change. */
    @Transactional
    public void refreshReconciliation(Long userId, Long id) {
        Statement st = require(userId, id);
        linkService.evaluateReconciliation(userId, id).ifPresent(state -> {
            if (st.getReconciliationState() != state) {
                st.setReconciliationState(state);
                statements.save(st);
            }
        });
    }

    // ------------------------------------------------------------------ linked transactions

    @SuppressWarnings("unchecked")
    public TransactionsPage transactions(Long userId, Long id, int limit) {
        require(userId, id);
        List<StatementTransactionLink> ls = links.findByStatementIdAndUserIdOrderByIdAsc(id, userId);
        Map<LinkedEntityType, List<Long>> ids = new EnumMap<>(LinkedEntityType.class);
        for (StatementTransactionLink l : ls) ids.computeIfAbsent(l.getEntityType(), k -> new ArrayList<>()).add(l.getEntityId());

        List<LinkedTransaction> out = new ArrayList<>();
        ids.forEach((type, entityIds) -> {
            if (entityIds.isEmpty()) return;
            List<Long> some = entityIds.size() > 1000 ? entityIds.subList(0, 1000) : entityIds;
            switch (type) {
                case EXPENSE -> rows("select e.id, e.expenseDate, e.description, e.amount from Expense e where e.userId = :u and e.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], r[2], r[3], "DEBIT")));
                case INCOME -> rows("select e.id, e.incomeDate, e.description, e.amount from Income e where e.userId = :u and e.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], r[2], r[3], "CREDIT")));
                case LEDGER_TRANSFER -> rows("select t.id, t.transferDate, t.note, t.amount from LedgerTransfer t where t.user.id = :u and t.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], r[2] != null ? r[2] : "Transfer", r[3], "TRANSFER")));
                case CARD_STATEMENT_LINE -> rows("select l.id, l.txnDate, l.merchant, l.amount, l.debit from CardStatementLine l where l.userId = :u and l.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], r[2], r[3], Boolean.TRUE.equals(r[4]) ? "DEBIT" : "CREDIT")));
                case CARD_STATEMENT -> rows("select c.id, c.statementDate, c.cardLastFour, c.totalDue from CardStatement c where c.userId = :u and c.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], "Card statement" + (r[2] != null ? " ••" + r[2] : "") + " — total due", r[3], "INFO")));
                case PORTFOLIO_TRANSACTION -> rows("select t.id, t.transactionDate, h.symbol, t.quantity, t.price, t.type from Transaction t join t.holding h "
                        + "where h.portfolio.user.id = :u and t.id in :ids", userId, some)
                    .forEach(r -> {
                        BigDecimal qty = (BigDecimal) r[3], price = (BigDecimal) r[4];
                        out.add(tx(type, r[0], r[1], r[5] + " " + r[2] + " × " + qty.stripTrailingZeros().toPlainString(),
                            qty.multiply(price).setScale(2, java.math.RoundingMode.HALF_UP), String.valueOf(r[5]).startsWith("SELL") ? "CREDIT" : "DEBIT"));
                    });
                case CANONICAL_TRANSACTION -> rows("select c.id, c.transactionDate, c.transactionType, c.notes, c.netAmount, c.grossAmount from CanonicalTransaction c "
                        + "where c.userId = :u and c.id in :ids", userId, some)
                    .forEach(r -> out.add(tx(type, r[0], r[1], r[2] + (r[3] != null ? " — " + r[3] : ""),
                        r[4] != null ? r[4] : r[5], "INFO")));
            }
        });
        out.sort(Comparator.comparing(LinkedTransaction::date, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(LinkedTransaction::entityId));
        return new TransactionsPage(ls.size(), out.size() > limit ? out.subList(0, limit) : out);
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> rows(String jpql, Long userId, List<Long> ids) {
        return em.createQuery(jpql).setParameter("u", userId).setParameter("ids", ids).getResultList();
    }

    private static LinkedTransaction tx(LinkedEntityType type, Object id, Object date, Object desc, Object amount, String direction) {
        return new LinkedTransaction(type.name(), ((Number) id).longValue(), (LocalDate) date,
            desc == null ? null : String.valueOf(desc), amount instanceof BigDecimal b ? b : null, direction);
    }

    // ------------------------------------------------------------------ mapping

    private List<StatementSummary> summaries(Long userId, List<Statement> page) {
        if (page.isEmpty()) return List.of();
        List<Long> ids = page.stream().map(Statement::getId).toList();
        Map<Long, Long> arrivalCounts = arrivals.findByStatementIdInAndUserId(ids, userId).stream()
            .collect(Collectors.groupingBy(StatementArrival::getStatementId, Collectors.counting()));
        Map<Long, Long> sizes = files.findAllById(page.stream().map(Statement::getFileId).toList()).stream()
            .filter(f -> f.getUserId().equals(userId)).collect(Collectors.toMap(StatementFile::getId, StatementFile::getSizeBytes));
        return page.stream().map(s -> summary(s, arrivalCounts.getOrDefault(s.getId(), 1L).intValue(), sizes.getOrDefault(s.getFileId(), 0L))).toList();
    }

    static StatementSummary summary(Statement s, int arrivalCount, long size) {
        return new StatementSummary(s.getId(), s.getStatementType().name(), s.getStatementType().label(), s.getInstitution(),
            s.getAccountMask(), s.getPeriodStart(), s.getPeriodEnd(), s.getStatementDate(), s.getImportedAt(),
            s.getOriginalFilename(), s.getFileFormat().name(), s.getSourceKind().name(),
            s.getProcessingStatus().name(), s.getReconciliationState().name(), s.getProcessingNote(),
            s.getExtractedCount(), s.getImportedCount(), s.getDuplicateCount(), s.getFailedCount(),
            s.isPasswordProtected(), size, arrivalCount, arrivalCount > 1, s.getProbableDuplicateOfId() != null,
            s.getProbableDuplicateOfId(), s.getLastProcessedAt());
    }

    static ArrivalDto arrival(StatementArrival a) {
        return new ArrivalDto(a.getId(), a.getSourceKind().name(), a.getGmailMessageId(), a.getOriginalFilename(),
            a.getSender(), a.getSubject(), a.getReceivedAt(), a.getImportedAt());
    }

    static String extension(StatementFormat f) {
        return switch (f) { case PDF -> ".pdf"; case CSV -> ".csv"; case XLS -> ".xls"; case XLSX -> ".xlsx"; default -> ""; };
    }
}
