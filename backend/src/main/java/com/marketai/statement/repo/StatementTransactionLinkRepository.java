package com.marketai.statement.repo;

import com.marketai.statement.domain.LinkedEntityType;
import com.marketai.statement.domain.StatementTransactionLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface StatementTransactionLinkRepository extends JpaRepository<StatementTransactionLink, Long> {
    List<StatementTransactionLink> findByStatementIdAndUserIdOrderByIdAsc(Long statementId, Long userId);
    List<StatementTransactionLink> findByUserIdAndEntityTypeAndEntityIdIn(Long userId, LinkedEntityType type, Collection<Long> ids);
    boolean existsByStatementIdAndEntityTypeAndEntityId(Long statementId, LinkedEntityType type, Long entityId);
    long countByStatementId(Long statementId);
}
