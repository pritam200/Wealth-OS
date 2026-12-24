package com.marketai.decision.backtest;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BacktesterTest {

    private static final LocalDate END = LocalDate.of(2026, 11, 30);

    @Test
    @DisplayName("Changing prices after a date never changes the signal on that date (no look-ahead)")
    void noLookAhead() {
        DatedSeries nifty = Synth.series(END, 10, 10000, 0.10, 0.15, 1);
        DatedSeries stock = Synth.follower(nifty, 1.1, 0.02, 0.2, 2);
        Backtester.StockReport a = Backtester.stock("X", stock, nifty, 365);

        LocalDate cut = a.trades().get(2).date();
        Map<LocalDate, Double> altered = new LinkedHashMap<>();
        for (int i = 0; i < stock.size(); i++) {
            LocalDate d = stock.dates().get(i);
            altered.put(d, d.isAfter(cut) ? stock.values().get(i) * 3 : stock.values().get(i));
        }
        Backtester.StockReport b = Backtester.stock("X", DatedSeries.of(altered), nifty, 365);
        for (int i = 0; i <= 2; i++) {
            assertThat(b.trades().get(i).signal()).isEqualTo(a.trades().get(i).signal());
            assertThat(b.trades().get(i).score()).isEqualTo(a.trades().get(i).score());
        }
    }

    @Test
    void reportsBothSidesSeparatelyWithCostsAndRegimes() {
        DatedSeries nifty = Synth.series(END, 10, 10000, 0.10, 0.15, 3);
        DatedSeries stock = Synth.follower(nifty, 1.0, 0.0, 0.25, 4);
        Backtester.StockReport r = Backtester.stock("X", stock, nifty, 91);
        assertThat(r.evaluations()).isGreaterThan(20);
        assertThat(r.buy().count() + r.sell().count() + r.neutral().count()).isEqualTo(r.evaluations());
        assertThat(r.buyByRegime()).containsKeys("BULL", "SIDEWAYS", "BEAR");
        assertThat(r.caveats()).anyMatch(c -> c.contains("look-ahead"));
        assertThat(r.trades().stream().filter(t -> t.stockReturn() >= t.benchmarkReturn() && t.benchmarkReturn() >= 0))
                .as("when both gained, costs and tax on the larger gain shrink the excess")
                .allMatch(t -> t.netExcess() < t.stockReturn() - t.benchmarkReturn());
    }

    @Test
    void tooLittleHistoryIsReportedNotInvented() {
        DatedSeries shortS = Synth.series(END, 0.5, 100, 0.1, 0.2, 5);
        Backtester.StockReport r = Backtester.stock("X", shortS, shortS, 365);
        assertThat(r.evaluations()).isZero();
        assertThat(r.strategyCagrPct()).isNull();
    }

    @Test
    @DisplayName("When skill persists, ranking by past Sharpe picks funds that beat the median")
    void fundSelectionDetectsPersistentSkill() {
        DatedSeries index = Synth.series(END, 12, 1000, 0.11, 0.16, 7);
        Map<String, DatedSeries> navs = new LinkedHashMap<>();
        for (int i = 0; i < 16; i++) navs.put("F" + i, Synth.follower(index, 0.95, -0.04 + i * 0.006, 0.02, 100 + i));
        Backtester.FundReport r = Backtester.fundSelection(navs, END.minusYears(8), END, 6.5);
        assertThat(r.periods()).isGreaterThanOrEqualTo(5);
        assertThat(r.topBeatMedianRatePct()).isGreaterThan(60.0);
        assertThat(r.avgTopMinusBottomPct()).isGreaterThan(0.0);
    }

    @Test
    @DisplayName("When there is no skill, the same rule shows none — it does not manufacture an edge")
    void fundSelectionFindsNothingInNoise() {
        DatedSeries index = Synth.series(END, 12, 1000, 0.11, 0.16, 8);
        Map<String, DatedSeries> navs = new LinkedHashMap<>();
        for (int i = 0; i < 16; i++) navs.put("F" + i, Synth.follower(index, 0.95, 0.0, 0.06, 200 + i));
        Backtester.FundReport r = Backtester.fundSelection(navs, END.minusYears(8), END, 6.5);
        assertThat(Math.abs(r.avgTopMinusMedianPct())).isLessThan(3.0);
    }
}
