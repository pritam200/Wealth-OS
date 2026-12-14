package com.marketai.statement.repo;

import com.marketai.statement.domain.Statement;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StatementRepository extends JpaRepository<Statement, Long>, JpaSpecificationExecutor<Statement> {

    Optional<Statement> findByIdAndUserId(Long id, Long userId);

    Optional<Statement> findByUserIdAndFileId(Long userId, Long fileId);

    List<Statement> findByUserIdOrderByImportedAtDesc(Long userId);

    List<Statement> findByUserIdAndInstitutionIgnoreCaseAndAccountMask(Long userId, String institution, String accountMask);

    List<Statement> findByIdInAndUserId(Collection<Long> ids, Long userId);

    @Query("select s.id from Statement s where s.userId = :userId and s.processingStatus in "
        + "(com.marketai.statement.domain.ProcessingStatus.RECEIVED, com.marketai.statement.domain.ProcessingStatus.PROCESSING)")
    List<Long> findUnprocessedIds(@Param("userId") Long userId);
}
