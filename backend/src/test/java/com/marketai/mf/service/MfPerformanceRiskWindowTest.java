package com.marketai.mf.service;

import com.marketai.decision.Synth;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Regression: Sharpe used to divide a 3-year CAGR by volatility measured over the fund's whole
 * history. Two funds with identical last-3-years behaviour then got different Sharpe ratios just
 * because one had a turbulent decade before it.
 */
class MfPerformanceRiskWindowTest {

    private static final LocalDate END = LocalDate.of(2026, 11, 30);

    @Test
    @DisplayName("Identical last 3 years → identical Sharpe, regardless of older history")
    void sharpeIgnoresHistoryBeforeTheWindow() {
        Map<LocalDate, Double> recent = Synth.points(END, 3.2, 100, 0.13, 0.12, 11);
        Map<LocalDate, Double> old = Synth.points(END.minusYears(3).minusMonths(3), 7, 30, 0.05, 0.55, 12);

        Map<LocalDate, Double> longHistory = new LinkedHashMap<>();
        double scale = recent.values().iterator().next() / lastOf(old);
        old.forEach((d, v) -> { if (d.isBefore(recent.keySet().iterator().next())) longHistory.put(d, v * scale); });
        longHistory.putAll(recent);

        MfPerformanceService svc = new MfPerformanceService(null);
        MfPerformanceMetrics young = svc.computeFrom("A", rows(recent));
        MfPerformanceMetrics veteran = svc.computeFrom("B", rows(longHistory));

        assertThat(young.getRiskWindow()).isEqualTo("3Y");
        assertThat(veteran.getRiskWindow()).isEqualTo("3Y");
        assertThat(veteran.getReturn3YCagr()).isEqualByComparingTo(young.getReturn3YCagr());
        assertThat(veteran.getSharpeRatio().doubleValue()).isCloseTo(young.getSharpeRatio().doubleValue(), within(0.02));
        assertThat(veteran.getAnnualisedVolatility().doubleValue()).isCloseTo(young.getAnnualisedVolatility().doubleValue(), within(0.2));
        assertThat(veteran.getMaxDrawdown3YPercent().doubleValue()).isCloseTo(young.getMaxDrawdown3YPercent().doubleValue(), within(0.01));
        assertThat(veteran.getMaxDrawdownPercent()).as("full-history drawdown still includes the old crash")
                .isGreaterThan(veteran.getMaxDrawdown3YPercent());
    }

    private static double lastOf(Map<LocalDate, Double> m) {
        double v = 0;
        for (double x : m.values()) v = x;
        return v;
    }

    private static List<MfNavHistory> rows(Map<LocalDate, Double> m) {
        List<MfNavHistory> out = new ArrayList<>();
        m.forEach((d, v) -> out.add(MfNavHistory.builder().schemeCode("X").date(d).nav(BigDecimal.valueOf(v)).build()));
        return out;
    }
}
