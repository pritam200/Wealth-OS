package com.marketai.tax.lot;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LotConsumptionRepository extends JpaRepository<LotConsumption, Long> {
    List<LotConsumption> findByHoldingIdOrderBySoldOnAscIdAsc(Long holdingId);
    List<LotConsumption> findBySaleTransactionIdOrderByIdAsc(Long saleTransactionId);
    List<LotConsumption> findByRedemptionIdOrderByIdAsc(Long redemptionId);
    void deleteByHoldingId(Long holdingId);
}
