package com.marketai.statement.service;

import com.marketai.statement.domain.LinkedEntityType;
import com.marketai.statement.domain.ReconciliationState;
import com.marketai.statement.domain.StatementArrival;
import com.marketai.statement.domain.StatementTransactionLink;
import com.marketai.statement.repo.StatementArrivalRepository;
import com.marketai.statement.repo.StatementTransactionLinkRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Ties statements to the records read from them. Records booked from an email carry the Gmail
 * message id, so any statement that arrived by Gmail is linked to everything booked from that
 * message; records ingested from an uploaded file or CAS are linked directly from what the
 * ingestion reported. Linking is idempotent and only ever adds links.
 *
 * <p>A message with several statement attachments links all of its records to each of them — the
 * records do not say which attachment they came from.
 */
@Service
@RequiredArgsConstructor
public class StatementLinkService {

    private static final int CHUNK = 400;

    @PersistenceContext
    private EntityManager em;

    private final StatementArrivalRepository arrivals;
    private final StatementTransactionLinkRepository links;

    /** Links every Gmail-delivered statement of the user to the records booked from its message. Returns links added. */
    @Transactional
    public int syncEmailLinks(Long userId) {
        Map<String, Set<Long>> byMessage = new HashMap<>();
        for (StatementArrival a : arrivals.findByUserIdAndGmailMessageIdIsNotNull(userId)) {
            byMessage.computeIfAbsent(a.getGmailMessageId(), k -> new LinkedHashSet<>()).add(a.getStatementId());
        }
        return sync(userId, byMessage);
    }

    /** As {@link #syncEmailLinks(Long)}, for the statements delivered by one message. */
    @Transactional
    public int syncEmailLinks(Long userId, String gmailMessageId) {
        Map<String, Set<Long>> byMessage = new HashMap<>();
        for (StatementArrival a : arrivals.findByUserIdAndGmailMessageId(userId, gmailMessageId)) {
            byMessage.computeIfAbsent(a.getGmailMessageId(), k -> new LinkedHashSet<>()).add(a.getStatementId());
        }
        return sync(userId, byMessage);
    }

    private int sync(Long userId, Map<String, Set<Long>> byMessage) {
        if (byMessage.isEmpty()) return 0;

        Set<Long> allStatements = new LinkedHashSet<>();
        byMessage.values().forEach(allStatements::addAll);
        Set<String> existing = new HashSet<>();
        for (Long sid : allStatements) {
            for (StatementTransactionLink l : links.findByStatementIdAndUserIdOrderByIdAsc(sid, userId)) {
                existing.add(key(sid, l.getEntityType(), l.getEntityId()));
            }
        }

        int added = 0;
        List<String> messageIds = new ArrayList<>(byMessage.keySet());
        for (int i = 0; i < messageIds.size(); i += CHUNK) {
            List<String> chunk = messageIds.subList(i, Math.min(messageIds.size(), i + CHUNK));
            added += linkRows(userId, byMessage, existing, LinkedEntityType.EXPENSE,
                "select e.id, e.sourceEmailId from Expense e where e.userId = :u and e.sourceEmailId in :ids", chunk);
            added += linkRows(userId, byMessage, existing, LinkedEntityType.INCOME,
                "select e.id, e.sourceEmailId from Income e where e.userId = :u and e.sourceEmailId in :ids", chunk);
            added += linkRows(userId, byMessage, existing, LinkedEntityType.LEDGER_TRANSFER,
                "select t.id, t.sourceEmailId from LedgerTransfer t where t.user.id = :u and t.sourceEmailId in :ids", chunk);
            added += linkRows(userId, byMessage, existing, LinkedEntityType.CARD_STATEMENT,
                "select c.id, c.sourceEmailId from CardStatement c where c.userId = :u and c.sourceEmailId in :ids", chunk);
            added += linkCardLines(userId, byMessage, existing, chunk);
        }
        return added;
    }

    @SuppressWarnings("unchecked")
    private int linkRows(Long userId, Map<String, Set<Long>> byMessage, Set<String> existing,
                         LinkedEntityType type, String jpql, List<String> messageIds) {
        List<Object[]> rows = em.createQuery(jpql).setParameter("u", userId).setParameter("ids", messageIds).getResultList();
        int added = 0;
        for (Object[] r : rows) {
            Long entityId = ((Number) r[0]).longValue();
            for (Long sid : byMessage.getOrDefault((String) r[1], Set.of())) {
                if (existing.add(key(sid, type, entityId))) {
                    links.save(StatementTransactionLink.builder().statementId(sid).userId(userId)
                        .entityType(type).entityId(entityId).build());
                    added++;
                }
            }
        }
        return added;
    }

    @SuppressWarnings("unchecked")
    private int linkCardLines(Long userId, Map<String, Set<Long>> byMessage, Set<String> existing, List<String> messageIds) {
        List<Object[]> stmts = em.createQuery(
            "select c.id, c.sourceEmailId from CardStatement c where c.userId = :u and c.sourceEmailId in :ids")
            .setParameter("u", userId).setParameter("ids", messageIds).getResultList();
        if (stmts.isEmpty()) return 0;
        Map<Long, String> messageOfCardStatement = new HashMap<>();
        for (Object[] r : stmts) messageOfCardStatement.put(((Number) r[0]).longValue(), (String) r[1]);
        List<Object[]> lines = em.createQuery(
            "select l.id, l.statementId from CardStatementLine l where l.userId = :u and l.statementId in :sids")
            .setParameter("u", userId).setParameter("sids", messageOfCardStatement.keySet()).getResultList();
        int added = 0;
        for (Object[] r : lines) {
            Long lineId = ((Number) r[0]).longValue();
            String message = messageOfCardStatement.get(((Number) r[1]).longValue());
            for (Long sid : byMessage.getOrDefault(message, Set.of())) {
                if (existing.add(key(sid, LinkedEntityType.CARD_STATEMENT_LINE, lineId))) {
                    links.save(StatementTransactionLink.builder().statementId(sid).userId(userId)
                        .entityType(LinkedEntityType.CARD_STATEMENT_LINE).entityId(lineId).build());
                    added++;
                }
            }
        }
        return added;
    }

    /**
     * Expands canonical-transaction ids reported by an ingestion into link references: each canonical
     * transaction, plus the portfolio transaction it was applied as, when there is one.
     */
    @SuppressWarnings("unchecked")
    public List<ProcessingOutcome.LinkRef> canonicalLinks(Long userId, Collection<Long> canonicalIds) {
        if (canonicalIds == null || canonicalIds.isEmpty()) return List.of();
        List<ProcessingOutcome.LinkRef> out = new ArrayList<>();
        List<Long> ids = new ArrayList<>(canonicalIds);
        for (int i = 0; i < ids.size(); i += CHUNK) {
            List<Object[]> rows = em.createQuery(
                "select c.id, c.legacyTransactionId from CanonicalTransaction c where c.userId = :u and c.id in :ids")
                .setParameter("u", userId).setParameter("ids", ids.subList(i, Math.min(ids.size(), i + CHUNK))).getResultList();
            for (Object[] r : rows) {
                out.add(new ProcessingOutcome.LinkRef(LinkedEntityType.CANONICAL_TRANSACTION, ((Number) r[0]).longValue()));
                if (r[1] != null) out.add(new ProcessingOutcome.LinkRef(LinkedEntityType.PORTFOLIO_TRANSACTION, ((Number) r[1]).longValue()));
            }
        }
        return out;
    }

    /**
     * What the ledger says about the records a statement produced, using the reconciliation the data
     * platform already keeps per canonical transaction (and a card statement's own arithmetic check).
     * Empty when there is nothing to judge by, so the caller leaves the stored state alone.
     */
    @SuppressWarnings("unchecked")
    public Optional<ReconciliationState> evaluateReconciliation(Long userId, Long statementId) {
        List<StatementTransactionLink> all = links.findByStatementIdAndUserIdOrderByIdAsc(statementId, userId);
        List<Long> canonical = all.stream().filter(l -> l.getEntityType() == LinkedEntityType.CANONICAL_TRANSACTION)
            .map(StatementTransactionLink::getEntityId).toList();
        boolean differences = false, anyGood = false, anyOpen = false;
        for (int i = 0; i < canonical.size(); i += CHUNK) {
            List<Object> statuses = em.createQuery(
                "select distinct c.reconciliationStatus from CanonicalTransaction c where c.userId = :u and c.id in :ids")
                .setParameter("u", userId).setParameter("ids", canonical.subList(i, Math.min(canonical.size(), i + CHUNK))).getResultList();
            for (Object o : statuses) {
                switch (String.valueOf(o)) {
                    case "VERIFIED", "MATCHED", "PARTIALLY_MATCHED" -> anyGood = true;
                    case "MISSING", "CONFLICT", "DUPLICATE" -> differences = true;
                    default -> anyOpen = true;
                }
            }
        }
        List<Long> cards = all.stream().filter(l -> l.getEntityType() == LinkedEntityType.CARD_STATEMENT)
            .map(StatementTransactionLink::getEntityId).toList();
        if (!cards.isEmpty()) {
            List<Object> flags = em.createQuery(
                "select distinct c.arithmeticMismatch from CardStatement c where c.userId = :u and c.id in :ids")
                .setParameter("u", userId).setParameter("ids", cards).getResultList();
            for (Object o : flags) {
                if (Boolean.TRUE.equals(o)) differences = true;
                else if (Boolean.FALSE.equals(o)) anyGood = true;
            }
        }
        if (differences) return Optional.of(ReconciliationState.DIFFERENCES);
        if (anyGood && !anyOpen) return Optional.of(ReconciliationState.RECONCILED);
        return Optional.empty();
    }

    private static String key(Long statementId, LinkedEntityType type, Long entityId) {
        return statementId + ":" + type + ":" + entityId;
    }
}
