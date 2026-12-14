package com.marketai.statement.repo;

import com.marketai.statement.domain.StatementFailedRow;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface StatementFailedRowRepository extends JpaRepository<StatementFailedRow, Long> {
    List<StatementFailedRow> findByStatementIdAndUserIdOrderByRowIndexAsc(Long statementId, Long userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from StatementFailedRow r where r.statementId = :statementId")
    void deleteByStatementId(@Param("statementId") Long statementId);
}
