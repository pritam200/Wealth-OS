package com.marketai.statement.repo;

import com.marketai.statement.domain.StatementFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StatementFileRepository extends JpaRepository<StatementFile, Long> {
    Optional<StatementFile> findByUserIdAndSha256(Long userId, String sha256);
    Optional<StatementFile> findByIdAndUserId(Long id, Long userId);
}
