package com.marketai.mf.profile;

import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.mf.service.MfPerformanceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MfFundComparisonTest {

    private static final String CODE = "119551";
    private static final LocalDate TODAY = LocalDate.now();

    @Test
    @DisplayName("a fund growing 12% a year against a benchmark growing 10% shows a 2-point excess over each window")
    void excessReturnAgainstBenchmark() {
        MfNavHistoryRepository navRepo = mock(MfNavHistoryRepository.class);
        when(navRepo.findBySchemeCodeOrderByDateAsc(CODE)).thenReturn(series(CODE, 0.12));
        PriceHistoryRepository prices = mock(PriceHistoryRepository.class);
        when(prices.findDailyBySymbolsAndDateBetween(any(), any(), any())).thenReturn(bars("^NSEI", 0.10));
        MfSchemeProfileRepository profiles = mock(MfSchemeProfileRepository.class);
        when(profiles.findBySchemeCode(CODE)).thenReturn(Optional.of(MfSchemeProfile.builder().schemeCode(CODE)
            .expenseRatioPercent(new BigDecimal("0.620")).expenseRatioSource("Factsheet, Dec 2026")
            .expenseRatioAsOf(LocalDate.of(2026, 11, 30)).build()));

        FundComparison c = new MfFundComparisonService(new MfPerformanceService(navRepo), profiles, prices).compare(CODE);

        assertThat(c.getFund1Y().doubleValue()).isCloseTo(12.0, within(0.2));
        assertThat(c.getBenchmark1Y().doubleValue()).isCloseTo(10.0, within(0.2));
        assertThat(c.getExcess1Y().doubleValue()).isCloseTo(2.0, within(0.2));
        assertThat(c.getExcess3YCagr().doubleValue()).isCloseTo(2.0, within(0.2));
        assertThat(c.getExcess5YCagr().doubleValue()).isCloseTo(2.0, within(0.2));
        assertThat(c.isBenchmarkAvailable()).isTrue();
        assertThat(c.getBenchmarkName()).isEqualTo(MfFundComparisonService.DEFAULT_BENCHMARK_NAME);
        assertThat(c.getExpenseRatioStatus()).isEqualTo("RECORDED");
        assertThat(c.getExpenseRatioPercent()).isEqualByComparingTo("0.620");
        assertThat(c.getExpenseRatioSource()).isEqualTo("Factsheet, Dec 2026");
        assertThat(c.getConstituentOverlapPercent()).isNull();
        assertThat(c.getConstituentOverlapStatus()).startsWith("UNAVAILABLE");
    }

    @Test
    @DisplayName("with no benchmark history and no expense ratio, the gaps are null and say why")
    void missingBenchmarkAndExpenseRatioAreExplicit() {
        MfNavHistoryRepository navRepo = mock(MfNavHistoryRepository.class);
        when(navRepo.findBySchemeCodeOrderByDateAsc(CODE)).thenReturn(series(CODE, 0.12));
        PriceHistoryRepository prices = mock(PriceHistoryRepository.class);
        when(prices.findDailyBySymbolsAndDateBetween(any(), any(), any())).thenReturn(List.of());
        MfSchemeProfileRepository profiles = mock(MfSchemeProfileRepository.class);
        when(profiles.findBySchemeCode(CODE)).thenReturn(Optional.empty());

        FundComparison c = new MfFundComparisonService(new MfPerformanceService(navRepo), profiles, prices).compare(CODE);

        assertThat(c.isBenchmarkAvailable()).isFalse();
        assertThat(c.getBenchmark1Y()).isNull();
        assertThat(c.getExcess1Y()).isNull();
        assertThat(c.getExpenseRatioPercent()).isNull();
        assertThat(c.getExpenseRatioStatus()).isEqualTo("NOT_RECORDED");
        assertThat(c.getNotes()).anyMatch(n -> n.contains("benchmark returns are unavailable"))
            .anyMatch(n -> n.contains("Expense ratio not recorded"));
    }

    private static List<MfNavHistory> series(String code, double annualGrowth) {
        List<MfNavHistory> out = new ArrayList<>();
        LocalDate start = TODAY.minusYears(6);
        for (LocalDate d = start; !d.isAfter(TODAY); d = d.plusDays(1)) {
            double days = java.time.temporal.ChronoUnit.DAYS.between(start, d);
            double nav = 100d * Math.pow(1 + annualGrowth, days / 365.25);
            out.add(MfNavHistory.builder().schemeCode(code).date(d).nav(BigDecimal.valueOf(nav).setScale(6, java.math.RoundingMode.HALF_UP)).build());
        }
        return out;
    }

    private static List<PriceHistory> bars(String symbol, double annualGrowth) {
        List<PriceHistory> out = new ArrayList<>();
        LocalDate start = TODAY.minusYears(6);
        for (LocalDate d = start; !d.isAfter(TODAY); d = d.plusDays(1)) {
            double days = java.time.temporal.ChronoUnit.DAYS.between(start, d);
            double close = 100d * Math.pow(1 + annualGrowth, days / 365.25);
            out.add(PriceHistory.builder().symbol(symbol).date(d).close(BigDecimal.valueOf(close)).build());
        }
        return out;
    }
}
