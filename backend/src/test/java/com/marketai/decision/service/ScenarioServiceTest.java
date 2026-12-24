package com.marketai.decision.service;

import com.marketai.decision.forecast.ScenarioForecast;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.quality.DataIssue;
import com.marketai.market.quality.SeriesStatus;
import com.marketai.support.Bars;
import com.marketai.verdict.ScenarioRanges;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ScenarioServiceTest {

    private static final LocalDate LAST = LocalDate.of(2026, 12, 22);

    private static DailySeries series(SeriesStatus status, List<DataIssue> issues, int sessionsBehind) {
        List<PriceHistory> bars = Bars.randomWalk(2000, 0.012, 7, LAST);
        return new DailySeries("TCS.NS", bars, status, issues, 0, LAST, sessionsBehind, "test", null);
    }

    @Test
    @DisplayName("A usable series gets ranges on the projection horizons, 1 month first")
    void usable() {
        ScenarioForecast f = ScenarioService.forecast(series(SeriesStatus.OK, List.of(), 0));
        assertThat(f.status()).isEqualTo("AVAILABLE");
        assertThat(f.note()).isNull();
        assertThat(f.horizons()).extracting(ScenarioForecast.Band::horizon)
                .containsExactly("1 month", "3 months", "6 months", "12 months", "3 years");
        ScenarioRanges.Ranges r = ScenarioService.ranges(f);
        assertThat(r.bands()).hasSize(5);
        assertThat(r.bands().get(0).bearValue()).isLessThan(r.bands().get(0).bullValue());
    }

    @Test
    @DisplayName("Stale prices: no range from an out-of-date start price, and the reason says so")
    void stale() {
        ScenarioForecast f = ScenarioService.forecast(series(SeriesStatus.STALE_DATA, List.of(), 6));
        assertThat(f.status()).isEqualTo("STALE_DATA");
        assertThat(f.horizons()).isEmpty();
        assertThat(f.note()).contains("6 session(s) behind");
    }

    @Test
    @DisplayName("A suspected unadjusted split anywhere in the history blocks every range")
    void split() {
        DataIssue split = new DataIssue("POSSIBLE_UNADJUSTED_SPLIT", DataIssue.WARNING, LAST.minusYears(4), "−50% gap");
        ScenarioForecast f = ScenarioService.forecast(series(SeriesStatus.DATA_QUALITY_WARNING, List.of(split), 0));
        assertThat(f.status()).isEqualTo("DATA_QUALITY_WARNING");
        assertThat(f.horizons()).isEmpty();
        assertThat(f.note()).contains("unadjusted split");
    }

    @Test
    @DisplayName("No stored prices: insufficient history, no range")
    void empty() {
        DailySeries none = new DailySeries("NEW.NS", List.of(), SeriesStatus.INSUFFICIENT_DATA, List.of(), 0, LAST, 0, "test", null);
        assertThat(ScenarioService.forecast(none).status()).isEqualTo("INSUFFICIENT_HISTORY");
    }
}
