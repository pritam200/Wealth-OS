package com.marketai.decision.forecast;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.market.MarketContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScenarioForecasterTest {

    private static final LocalDate END = LocalDate.of(2026, 12, 1);

    @Test
    @DisplayName("Too little history → INSUFFICIENT_HISTORY with a stated reason, never a number")
    void insufficient() {
        DatedSeries s = Synth.series(END, 1.5, 100, 0.1, 0.2, 1);
        ScenarioForecast f = ScenarioForecaster.forecast(s, ScenarioForecaster.STOCK_HORIZONS);
        ScenarioForecast.Band threeYear = f.horizons().stream().filter(b -> b.horizon().equals("3 years")).findFirst().orElseThrow();
        assertThat(threeYear.status()).isEqualTo("INSUFFICIENT_HISTORY");
        assertThat(threeYear.bear()).isNull();
        assertThat(threeYear.note()).contains("non-overlapping");
    }

    @Test
    @DisplayName("Bands are ordered, priced off the last value, and state the independent sample size")
    void orderedBands() {
        DatedSeries s = Synth.series(END, 12, 100, 0.12, 0.2, 2);
        ScenarioForecast f = ScenarioForecaster.forecast(s, ScenarioForecaster.STOCK_HORIZONS);
        assertThat(f.status()).isEqualTo("AVAILABLE");
        for (ScenarioForecast.Band b : f.horizons()) {
            if (!"AVAILABLE".equals(b.status())) continue;
            assertThat(b.bear()).isLessThanOrEqualTo(b.base());
            assertThat(b.base()).isLessThanOrEqualTo(b.bull());
            assertThat(b.baseValue()).isCloseTo(s.last() * (1 + b.base()), org.assertj.core.api.Assertions.within(s.last() * 0.001));
            assertThat(b.independentWindows()).isGreaterThanOrEqualTo(ScenarioForecaster.MIN_INDEPENDENT);
        }
        assertThat(f.limitations()).anyMatch(l -> l.contains("Not a price target"));
    }

    @Test
    @DisplayName("Windows used at a past date all end on or before that date (no look-ahead)")
    void noLookAhead() {
        DatedSeries s = Synth.series(END, 8, 100, 0.1, 0.2, 3);
        LocalDate origin = END.minusYears(3);
        List<Double> r = ScenarioForecaster.windowReturns(s, 365, origin);
        DatedSeries truncated = s.upTo(origin);
        assertThat(r).isEqualTo(ScenarioForecaster.windowReturns(truncated, 365, origin));
    }

    @Test
    @DisplayName("Walk-forward calibration on a stable random walk lands near 80% coverage")
    void calibration() {
        DatedSeries s = Synth.series(END, 15, 100, 0.10, 0.18, 4);
        ScenarioForecast.Calibration c = ScenarioForecaster.calibrate(s, 91);
        assertThat(c.tests()).isGreaterThan(50);
        assertThat(c.coverage()).isBetween(0.6, 0.95);
        assertThat(c.verdict()).isNotBlank();
    }

    @Test
    @DisplayName("Market regime: ≥20% off the high is a bear market; a steady rise is an uptrend")
    void regime() {
        assertThat(MarketContext.compute(Synth.series(END, 3, 24000, -0.30, 0.10, 5), null, null).regime()).isIn("BEAR_MARKET", "CORRECTION");
        MarketContext up = MarketContext.compute(Synth.series(END, 3, 20000, 0.25, 0.08, 6), 13.0, END.toString());
        assertThat(up.regime()).isEqualTo("UPTREND");
        assertThat(up.entryNote()).isNull();
        assertThat(MarketContext.compute(Synth.series(END, 0.3, 20000, 0.1, 0.1, 7), null, null).regime()).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("Option A: volatility bands up to 6 months, the empirical distribution from 12 months")
    void methodByHorizon() {
        DatedSeries s = Synth.series(END, 12, 100, 0.12, 0.2, 2);
        ScenarioForecast f = ScenarioForecaster.forecast(s, ScenarioForecaster.PROJECTION_HORIZONS);
        for (ScenarioForecast.Band b : f.horizons()) {
            String expected = b.days() <= 182 ? ScenarioForecaster.METHOD_VOLATILITY : ScenarioForecaster.METHOD_EMPIRICAL;
            assertThat(b.method()).as(b.horizon()).isEqualTo(expected);
            assertThat(b.calibration()).as(b.horizon()).isNotNull();
        }
        ScenarioForecast.Band oneMonth = f.horizons().get(0);
        assertThat(oneMonth.base()).isZero();
        assertThat(oneMonth.baseValue()).isCloseTo(s.last(), org.assertj.core.api.Assertions.within(0.01));
        assertThat(oneMonth.lossFrequency()).isNull();
    }

    @Test
    @DisplayName("A volatility band needs only 121 prices; an empirical one needs the windows")
    void volatilityNeedsLessHistory() {
        DatedSeries s = Synth.series(END, 1.5, 100, 0.1, 0.2, 1);
        ScenarioForecast f = ScenarioForecaster.forecast(s, ScenarioForecaster.PROJECTION_HORIZONS);
        assertThat(f.horizons().stream().filter(b -> b.days() <= 182)).allMatch(b -> "AVAILABLE".equals(b.status()));
        assertThat(f.horizons().stream().filter(b -> b.days() >= 1095)).allMatch(b -> "INSUFFICIENT_HISTORY".equals(b.status()));
    }

    @Test
    @DisplayName("Volatility-band calibration on a stable random walk lands near 80% coverage")
    void volatilityCalibration() {
        DatedSeries s = Synth.series(END, 15, 100, 0.0, 0.18, 4);
        ScenarioForecast.Calibration c = ScenarioForecaster.calibrateVolatility(s, 91);
        assertThat(c.tests()).isGreaterThan(50);
        assertThat(c.coverage()).isBetween(0.7, 0.9);
    }

    @Test
    @DisplayName("No look-ahead: σ at a past session ignores every later price")
    void volatilityNoLookAhead() {
        DatedSeries s = Synth.series(END, 3, 100, 0.1, 0.2, 9);
        List<Double> v = new java.util.ArrayList<>(s.values());
        int k = 400;
        Double before = ScenarioForecaster.dailySigma(v, k);
        for (int i = k + 1; i < v.size(); i++) v.set(i, v.get(i) * (1 + 0.3 * Math.sin(i)));
        assertThat(ScenarioForecaster.dailySigma(v, k)).isEqualTo(before);
    }
}
