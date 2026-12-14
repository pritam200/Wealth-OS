package com.marketai.reconciliation.repository;

import com.marketai.reconciliation.entity.BrokerHoldingsSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BrokerHoldingsSnapshotRepository extends JpaRepository<BrokerHoldingsSnapshot, Long> {
    Optional<BrokerHoldingsSnapshot> findFirstByUserIdAndPortfolioIdOrderByAsOfDescIdDesc(Long userId, Long portfolioId);
}
