package com.marketai.decision.calc;

import com.marketai.decision.Synth;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class FundRiskMetricsTest {

    private static final LocalDate END = LocalDate.of(2026, 11, 30);

    @Test
    @DisplayName("A fund identical to its benchmark: beta 1, tracking error 0, capture 100, alpha 0")
    void identicalToBenchmark() {
        DatedSeries idx = Synth.series(END, 6, 100, 0.11, 0.17, 1);
        FundRiskMetrics m = FundRiskMetrics.compute(idx, idx, 3, 6.5);
        assertThat(m.beta()).isCloseTo(1, within(1e-9));
        assertThat(m.trackingError()).isCloseTo(0, within(1e-12));
        assertThat(m.trackingDifference()).isCloseTo(0, within(1e-12));
        assertThat(m.alpha()).isCloseTo(0, within(1e-9));
        assertThat(m.upCapture()).isCloseTo(100, within(1e-6));
        assertThat(m.downCapture()).isCloseTo(100, within(1e-6));
    }

    @Test
    void leveredFollowerHasBetaNearTwo() {
        DatedSeries idx = Synth.series(END, 4, 100, 0.10, 0.15, 2);
        DatedSeries fund = Synth.follower(idx, 2.0, 0, 0.01, 3);
        FundRiskMetrics m = FundRiskMetrics.compute(fund, idx, 3, 6.5);
        assertThat(m.beta()).isCloseTo(2.0, within(0.05));
        assertThat(m.downCapture()).isGreaterThan(150);
    }

    @Test
    @DisplayName("No figure for a window the history does not cover")
    void shortHistoryGivesNulls() {
        DatedSeries young = Synth.series(END, 2, 100, 0.10, 0.15, 4);
        FundRiskMetrics m = FundRiskMetrics.compute(young, null, 3, 6.5);
        assertThat(m.available()).isFalse();
        assertThat(m.cagr()).isNull();
        assertThat(m.sharpe()).isNull();
    }

    @Test
    @DisplayName("Volatility and Sharpe use only the window — a violent early history does not leak in")
    void ratiosUseTheWindowOnly() {
        Map<LocalDate, Double> calm = Synth.points(END, 3, 100, 0.12, 0.08, 5);
        Map<LocalDate, Double> wild = Synth.points(END.minusYears(3).minusDays(1), 7, 40, 0.10, 0.60, 6);
        Map<LocalDate, Double> joined = new LinkedHashMap<>();
        double scale = calm.values().iterator().next() / last(wild);
        wild.forEach((d, v) -> joined.put(d, v * scale));
        joined.putAll(calm);
        FundRiskMetrics full = FundRiskMetrics.compute(DatedSeries.of(joined), null, 3, 6.5);
        FundRiskMetrics calmOnly = FundRiskMetrics.compute(DatedSeries.of(calm), null, 3, 6.5);
        assertThat(full.volatility()).isCloseTo(calmOnly.volatility(), within(0.01));
        assertThat(full.volatility()).isLessThan(0.15);
    }

    private static double last(Map<LocalDate, Double> m) {
        double v = 0;
        for (double x : m.values()) v = x;
        return v;
    }
}
