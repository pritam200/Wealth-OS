package com.marketai.statement.repo;

import com.marketai.statement.domain.StatementArrival;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StatementArrivalRepository extends JpaRepository<StatementArrival, Long> {
    List<StatementArrival> findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(Long statementId, Long userId);
    Optional<StatementArrival> findByStatementIdAndExternalRef(Long statementId, String externalRef);
    List<StatementArrival> findByStatementIdInAndUserId(Collection<Long> statementIds, Long userId);
    List<StatementArrival> findByUserIdAndGmailMessageIdIsNotNull(Long userId);
    List<StatementArrival> findByUserIdAndGmailMessageId(Long userId, String gmailMessageId);
    Optional<StatementArrival> findFirstByUserIdAndExternalRefOrderByIdDesc(Long userId, String externalRef);
    long countByStatementId(Long statementId);
}
