package com.marketai.decision.quality;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.scoring.StockFundamentals;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QualityGateTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);

    private static StockFundamentals fundamentals(LocalDate quarter) {
        return StockFundamentals.from(Synth.healthyQuote(100, quarter).build(), 100d);
    }

    @Test
    void stalePriceBlocks() {
        DatedSeries s = Synth.series(TODAY.minusDays(20), 2, 100, 0.1, 0.2, 1);
        List<QualityCheck> c = QualityGate.stock(new QualityGate.StockData(null, "STALE_DATA", 14, s, TODAY, fundamentals(TODAY.minusDays(60)), Horizon.LONG));
        assertThat(c).anyMatch(x -> x.blocking() && x.name().equals("Price is current"));
        assertThat(QualityGate.grade(c)).isEqualTo(DataGrade.INSUFFICIENT);
    }

    @Test
    void quoteFarFromCloseBlocks() {
        DatedSeries s = Synth.series(TODAY, 2, 100, 0.1, 0.2, 2);
        List<QualityCheck> c = QualityGate.stock(new QualityGate.StockData(s.last() * 3, "OK", 0, s, TODAY, fundamentals(TODAY.minusDays(60)), Horizon.LONG));
        assertThat(c).anyMatch(x -> x.blocking() && x.name().startsWith("Quote consistent"));
    }

    @Test
    void yearOldFundamentalsBlockALongTermViewButNotAShortTermOne() {
        DatedSeries s = Synth.series(TODAY, 2, 100, 0.1, 0.2, 3);
        StockFundamentals old = fundamentals(TODAY.minusDays(500));
        assertThat(QualityGate.stock(new QualityGate.StockData(null, "OK", 0, s, TODAY, old, Horizon.LONG))).anyMatch(QualityCheck::blocking);
        assertThat(QualityGate.stock(new QualityGate.StockData(null, "OK", 0, s, TODAY, old, Horizon.SHORT))).noneMatch(QualityCheck::blocking);
    }

    @Test
    void stockDataIsNeverVerifiedWithoutAnIndependentSource() {
        DatedSeries s = Synth.series(TODAY, 2, 100, 0.1, 0.2, 4);
        List<QualityCheck> c = QualityGate.stock(new QualityGate.StockData(s.last(), "OK", 0, s, TODAY, fundamentals(TODAY.minusDays(60)), Horizon.LONG));
        assertThat(QualityGate.grade(c)).isEqualTo(DataGrade.PARTIALLY_VERIFIED);
    }

    @Test
    void negativeBookValueBlocksBecauseValuationRatiosInvert() {
        DatedSeries s = Synth.series(TODAY, 4, 100, 0.1, 0.2, 8);
        StockFundamentals negativeEquity = StockFundamentals.from(
                Synth.healthyQuote(100, TODAY.minusDays(60)).pb(java.math.BigDecimal.valueOf(-1.8)).build(), 100d);
        List<QualityCheck> c = QualityGate.stock(new QualityGate.StockData(null, "OK", 0, s, TODAY, negativeEquity, Horizon.SHORT));
        assertThat(c).anyMatch(x -> x.blocking() && x.name().equals("Positive book value"));
    }

    @Test
    void shortHistoryLowersTheGradeOfALongViewWithoutBlockingIt() {
        DatedSeries twoYears = Synth.series(TODAY, 2, 100, 0.1, 0.2, 9);
        List<QualityCheck> longView = QualityGate.stock(new QualityGate.StockData(null, "OK", 0, twoYears, TODAY, fundamentals(TODAY.minusDays(60)), Horizon.LONG));
        assertThat(longView).anyMatch(x -> !x.passed() && !x.critical() && x.name().equals("History long enough for the horizon"));
        assertThat(longView).noneMatch(QualityCheck::blocking);

        List<QualityCheck> shortView = QualityGate.stock(new QualityGate.StockData(null, "OK", 0, twoYears, TODAY, fundamentals(TODAY.minusDays(60)), Horizon.SHORT));
        assertThat(shortView).noneMatch(x -> x.name().equals("History long enough for the horizon"));
    }

    @Test
    void idcwOptionBlocksFundAnalysis() {
        DatedSeries nav = Synth.series(TODAY, 4, 50, 0.12, 0.15, 5);
        List<QualityCheck> c = QualityGate.fund(new QualityGate.FundData(true, false, nav, TODAY, nav.last(), nav.lastDate(), 20, false));
        assertThat(c).anyMatch(x -> x.blocking() && x.name().equals("Growth option"));
    }

    @Test
    void navCrossCheckMismatchBlocksAndAgreementVerifies() {
        DatedSeries nav = Synth.series(TODAY, 4, 50, 0.12, 0.15, 6);
        List<QualityCheck> bad = QualityGate.fund(new QualityGate.FundData(true, true, nav, TODAY, nav.last() * 1.1, nav.lastDate(), 20, false));
        assertThat(bad).anyMatch(x -> x.blocking() && x.name().startsWith("NAV cross-check"));
        List<QualityCheck> good = QualityGate.fund(new QualityGate.FundData(true, true, nav, TODAY, nav.last(), nav.lastDate(), 20, false));
        assertThat(QualityGate.grade(good)).isEqualTo(DataGrade.VERIFIED);
    }

    @Test
    void staleNavBlocks() {
        DatedSeries nav = Synth.series(TODAY.minusDays(30), 4, 50, 0.12, 0.15, 7);
        assertThat(QualityGate.fund(new QualityGate.FundData(true, true, nav, TODAY, null, null, 20, false)))
                .anyMatch(x -> x.blocking() && x.name().equals("NAV is current"));
    }

    @Test
    void unlinkedFundBlocks() {
        assertThat(QualityGate.fund(new QualityGate.FundData(false, true, null, TODAY, null, null, 0, false)))
                .anyMatch(QualityCheck::blocking);
    }
}
