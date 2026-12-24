package com.marketai.decision.calc;

import com.marketai.decision.Synth;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SeriesMathTest {

    @Test
    void smaAndCagrMatchHandArithmetic() {
        assertThat(SeriesMath.sma(List.of(1d, 2d, 3d, 4d), 2)).isEqualTo(3.5);
        assertThat(SeriesMath.sma(List.of(1d, 2d), 3)).isNull();
        // 100 → 121 over two years is 10% a year.
        assertThat(SeriesMath.cagr(100, 121, 731)).isCloseTo(0.10, within(1e-3));
        assertThat(SeriesMath.cagr(100, 121, 200)).as("under a year is never annualised").isNull();
    }

    @Test
    void rsiIsHundredForOnlyGainsAndFiftyWhenFlat() {
        List<Double> up = new ArrayList<>();
        List<Double> flat = new ArrayList<>();
        for (int i = 0; i < 30; i++) { up.add(100d + i); flat.add(100d); }
        assertThat(SeriesMath.rsi(up, 14)).isEqualTo(100d);
        assertThat(SeriesMath.rsi(flat, 14)).isEqualTo(50d);
    }

    @Test
    void maxDrawdownIsPeakToTrough() {
        assertThat(SeriesMath.maxDrawdown(List.of(100d, 120d, 60d, 90d, 130d))).isCloseTo(0.5, within(1e-9));
    }

    @Test
    @DisplayName("Capture of a series against itself is 100% both ways")
    void captureAgainstItself() {
        DatedSeries s = Synth.series(LocalDate.of(2026, 11, 30), 3, 100, 0.10, 0.18, 7);
        DatedSeries.AlignedReturns ar = s.alignWith(s);
        assertThat(SeriesMath.capture(ar, true, 6)).isCloseTo(100, within(1e-6));
        assertThat(SeriesMath.capture(ar, false, 3)).isCloseTo(100, within(1e-6));
        assertThat(SeriesMath.correlation(ar.a(), ar.b())).isCloseTo(1, within(1e-9));
    }

    @Test
    @DisplayName("upTo never returns a point after the as-of date")
    void upToHasNoLookAhead() {
        DatedSeries s = DatedSeries.of(Map.of(LocalDate.of(2026, 1, 1), 1, LocalDate.of(2026, 1, 2), 2, LocalDate.of(2026, 1, 5), 3));
        assertThat(s.upTo(LocalDate.of(2026, 1, 3)).lastDate()).isEqualTo(LocalDate.of(2026, 1, 2));
        assertThat(s.valueOnOrBefore(LocalDate.of(2026, 1, 20), 5)).as("a 15-day hole is not bridged").isNull();
    }

    @Test
    void nonPositiveAndNullValuesAreDropped() {
        java.util.HashMap<LocalDate, Double> m = new java.util.HashMap<>();
        m.put(LocalDate.of(2026, 1, 1), 0d);
        m.put(LocalDate.of(2026, 1, 2), -5d);
        m.put(LocalDate.of(2026, 1, 5), null);
        m.put(LocalDate.of(2026, 1, 6), 10d);
        assertThat(DatedSeries.of(m).size()).isEqualTo(1);
    }
}
