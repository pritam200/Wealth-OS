package com.marketai.tax.lot;

import org.springframework.data.jpa.repository.JpaRepository;

import java.math.BigDecimal;
import java.util.List;

public interface InvestmentLotRepository extends JpaRepository<InvestmentLot, Long> {
    List<InvestmentLot> findByHoldingIdOrderByPurchaseDateAscIdAsc(Long holdingId);
    List<InvestmentLot> findByUserIdAndSymbolAndRemainingUnitsGreaterThanOrderByPurchaseDateAscIdAsc(
        Long userId, String symbol, BigDecimal minUnits);
    List<InvestmentLot> findByUserIdAndRemainingUnitsGreaterThan(Long userId, BigDecimal minUnits);
    void deleteByHoldingId(Long holdingId);
}
