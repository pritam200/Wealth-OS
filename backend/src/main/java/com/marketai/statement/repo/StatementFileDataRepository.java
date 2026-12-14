package com.marketai.statement.repo;

import com.marketai.statement.domain.StatementFileData;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StatementFileDataRepository extends JpaRepository<StatementFileData, Long> {
}
