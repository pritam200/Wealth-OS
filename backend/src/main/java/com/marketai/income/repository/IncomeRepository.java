package com.marketai.income.repository;

import com.marketai.income.entity.Income;
import com.marketai.income.entity.IncomeSource;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface IncomeRepository extends JpaRepository<Income, Long> {

    List<Income> findByUserIdOrderByIncomeDateDesc(Long userId);

    List<Income> findByUserIdAndIncomeDateBetweenOrderByIncomeDateDesc(Long userId, LocalDate from, LocalDate to);

    List<Income> findByUserIdAndSourceAndIncomeDateBetweenOrderByIncomeDateDesc(Long userId, IncomeSource source, LocalDate from, LocalDate to);

    // Leaves out UNMATCHED_SALE: gross proceeds of a sale with no known cost, the money from
    // selling something already counted in net worth, not money earned.
    @Query("SELECT COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.userId = :uid AND i.incomeDate BETWEEN :from AND :to "
        + "AND i.source <> com.marketai.income.entity.IncomeSource.UNMATCHED_SALE")
    BigDecimal sumByUserIdAndDateRange(@Param("uid") Long userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("SELECT i.source, COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.userId = :uid AND i.incomeDate BETWEEN :from AND :to GROUP BY i.source")
    List<Object[]> sumBySource(@Param("uid") Long userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    @Query("SELECT COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.userId = :uid AND i.incomeDate BETWEEN :from AND :to "
        + "AND i.source = com.marketai.income.entity.IncomeSource.UNMATCHED_SALE")
    BigDecimal sumUnmatchedSales(@Param("uid") Long userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** Tax already deducted at source from recorded income — a credit against the year's tax. */
    @Query("SELECT COALESCE(SUM(i.tds), 0) FROM Income i WHERE i.userId = :uid AND i.incomeDate BETWEEN :from AND :to "
        + "AND i.source <> com.marketai.income.entity.IncomeSource.SALARY")
    java.math.BigDecimal sumTds(@Param("uid") Long userId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** See {@code ExpenseRepository.existsByUserIdAndSourceEmailId} — same fix, same reason. */
    boolean existsByUserIdAndSourceEmailId(Long userId, String sourceEmailId);

    java.util.Optional<Income> findByIdAndUserId(Long id, Long userId);

    List<Income> findByUserIdAndHoldingIdOrderByIncomeDateDesc(Long userId, Long holdingId);

    List<Income> findByUserIdAndSymbolIgnoreCaseOrderByIncomeDateDesc(Long userId, String symbol);

    @Query("SELECT i.holdingId, COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.userId = :uid "
        + "AND i.source = com.marketai.income.entity.IncomeSource.DIVIDEND AND i.holdingId IS NOT NULL GROUP BY i.holdingId")
    List<Object[]> sumDividendsByHoldingIdForUser(@Param("uid") Long userId);

    @Query("SELECT UPPER(i.symbol), COALESCE(SUM(i.amount), 0) FROM Income i WHERE i.userId = :uid "
        + "AND i.source = com.marketai.income.entity.IncomeSource.DIVIDEND AND i.holdingId IS NULL AND i.symbol IS NOT NULL GROUP BY UPPER(i.symbol)")
    List<Object[]> sumUnlinkedDividendsBySymbolForUser(@Param("uid") Long userId);
}
