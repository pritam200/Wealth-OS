package com.marketai.mf.service;

import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.util.XirrCalculator;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.redemption.service.RedemptionService;
import com.marketai.technical.service.TechnicalIndicatorService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MfAnalyticsAndSwitchTest {

    @Test
    void xirrIncludesChargesAppliesSplitRatioAndIgnoresUnknownDatePlaceholders() {
        Holding h = Holding.builder().id(1L).symbol("INFY.NS")
            .quantity(new BigDecimal("20")).averageCost(new BigDecimal("500"))
            .currentPrice(new BigDecimal("600"))
            .xirr(new BigDecimal("9.99"))
            .build();

        // 10 shares @ 1000 with 100 charges, then 1:2 split -> 20 shares
        Transaction buy = Transaction.builder().id(1L).holding(h).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("10")).price(new BigDecimal("1000")).charges(new BigDecimal("100"))
            .transactionDate(LocalDate.now().minusYears(1)).build();
        Transaction split = Transaction.builder().id(2L).holding(h).type(Transaction.TransactionType.SPLIT)
            .quantity(BigDecimal.ZERO).price(BigDecimal.ZERO)
            .ratioFrom(BigDecimal.ONE).ratioTo(new BigDecimal("2"))
            .transactionDate(LocalDate.now().minusMonths(6)).build();

        assertThat(XirrCalculator.ledgerUnits(List.of(buy, split))).isEqualByComparingTo("20");
        assertThat(XirrCalculator.ledgerExplainsUnits(h, List.of(buy, split))).isTrue();
        // If holding qty mismatches post-split units, ledgerExplainsUnits must be false (not blind true)
        Holding mismatch = Holding.builder().quantity(new BigDecimal("50")).build();
        assertThat(XirrCalculator.ledgerExplainsUnits(mismatch, List.of(buy, split))).isFalse();

        BigDecimal xirr = XirrCalculator.holdingXirr(h, List.of(buy, split));
        // Outflow = 10,100; Current = 12,000 after 1y -> ~18.8% (below 20% due to 100 charges)
        assertThat(xirr).isNotNull();
        assertThat(xirr.doubleValue()).isBetween(17.5, 19.5);

        // Unknown acquisition date falls back to stored XIRR rather than trusting placeholder date
        Transaction unknown = Transaction.builder().id(3L).holding(h).type(Transaction.TransactionType.BUY)
            .quantity(new BigDecimal("20")).price(new BigDecimal("500")).acquisitionDateUnknown(true)
            .transactionDate(LocalDate.now().minusDays(30)).build();
        assertThat(XirrCalculator.holdingXirr(h, List.of(unknown))).isEqualByComparingTo("9.99");
    }

    @Test
    void mfPerformanceComputesSharpeSortinoAndRollingReturns() {
        MfPerformanceService svc = new MfPerformanceService(null);
        LocalDate end = LocalDate.of(2026, 8, 31);
        LocalDate start = end.minusYears(4);
        List<MfNavHistory> series = new ArrayList<>();
        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end);
        double nav = 100.0;
        for (long d = 0; d <= days; d++) {
            // Upward drift (~14%/yr) with oscillation so volatility & downside deviation are positive
            double shock = (d % 10 == 0) ? -0.008 : 0.00125;
            if (d > 0) nav = nav * (1.0 + shock);
            series.add(MfNavHistory.builder().schemeCode("119598").date(start.plusDays(d))
                .nav(BigDecimal.valueOf(nav)).build());
        }

        MfPerformanceMetrics m = svc.computeFrom("119598", series);
        assertThat(m.getReturn1Y()).isNotNull();
        assertThat(m.getReturn3YCagr()).isNotNull();
        assertThat(m.getSharpeRatio()).isNotNull();
        assertThat(m.getSortinoRatio()).isNotNull();
        assertThat(m.getRolling1YAvg()).isNotNull();
        assertThat(m.getRolling1YMin()).isLessThanOrEqualTo(m.getRolling1YAvg());
        assertThat(m.getRolling1YMax()).isGreaterThanOrEqualTo(m.getRolling1YAvg());
        assertThat(m.getRolling3YAvg()).isNotNull();
        assertThat(m.getRolling5YAvg()).isNull(); // 4Y history cannot produce 5Y rolling
    }

    @Test
    void switchOutPairsWithSwitchInAndCompletesRedemptionWithoutDoubleCountingCash() {
        MfRedemptionRepository redRepo = mock(MfRedemptionRepository.class);
        RedemptionService service = new RedemptionService(
            redRepo, mock(PortfolioRepository.class), mock(HoldingRepository.class),
            mock(TransactionRepository.class), mock(TechnicalIndicatorService.class),
            mock(com.marketai.ledger.repository.CashAccountRepository.class),
            mock(com.marketai.redemption.repository.ReinvestmentFundingLinkRepository.class));

        LocalDate switchDate = LocalDate.of(2026, 6, 15);
        Holding src = Holding.builder().id(10L).symbol("OLD.MF").name("Old Fund")
            .quantity(new BigDecimal("100")).averageCost(new BigDecimal("100"))
            .buyDate(LocalDate.of(2024, 1, 10)).folio("F-1").isin("INF0001").build();

        List<MfRedemption> store = new ArrayList<>();
        when(redRepo.save(any())).thenAnswer(inv -> {
            MfRedemption r = inv.getArgument(0);
            if (r.getId() == null) r.setId(99L);
            store.clear();
            store.add(r);
            return r;
        });
        when(redRepo.findByUserIdAndStatusAndRedemptionType(1L, "ACTIVE", "SWITCH_OUT"))
            .thenAnswer(inv -> store.stream().filter(r -> "ACTIVE".equals(r.getStatus())).toList());

        MfRedemption out = service.recordRedemption(1L, src, new BigDecimal("100"), new BigDecimal("150"),
            new BigDecimal("10000"), switchDate, 501L, "SWITCH_OUT", "SWITCH-GRP-1", null);
        assertThat(out.getRedemptionType()).isEqualTo("SWITCH_OUT");
        assertThat(out.getGainType()).isEqualTo("LTCG");
        assertThat(out.getCapitalGain()).isEqualByComparingTo("5000.00");
        assertThat(out.getStatus()).isEqualTo("ACTIVE");

        service.linkSwitchIn(1L, "SWITCH-GRP-1", switchDate, new BigDecimal("15000.00"),
            "New Target Fund", "NEW.MF", 502L);
        assertThat(out.getStatus()).isEqualTo("COMPLETED");
        assertThat(out.getCashRemaining()).isEqualByComparingTo("0.00");
        assertThat(out.getTargetSymbol()).isEqualTo("NEW.MF");
        assertThat(out.getReinvestments()).hasSize(1);
        assertThat(out.getReinvestments().get(0).getTransactionId()).isEqualTo(502L);
    }
}
