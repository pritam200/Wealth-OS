package com.marketai.portfolio.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PositionValuationTest {

    private static final LocalDate JAN1 = LocalDate.of(2026, 1, 1);
    private static final LocalDate FEB1 = LocalDate.of(2026, 2, 1);
    private static final LocalDate MAR1 = LocalDate.of(2026, 3, 1);

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    private static TreeMap<LocalDate, BigDecimal> prices(Object... dateAndPrice) {
        TreeMap<LocalDate, BigDecimal> m = new TreeMap<>();
        for (int i = 0; i < dateAndPrice.length; i += 2) m.put((LocalDate) dateAndPrice[i], bd((String) dateAndPrice[i + 1]));
        return m;
    }

    private static PositionValuation.Move buy(LocalDate d, String units, String cash) {
        return new PositionValuation.Move(d, bd(units), bd(cash), false);
    }

    @Test
    void marketMovementIsValueChangeLessMoneyPutIn() {
        // 10 units at 100 on Jan 1; 5 more bought on Jan 15 for 550; price 120 on Feb 1.
        var p = new PositionValuation.Position("ABC", bd("15"),
            List.of(buy(JAN1, "10", "1000"), buy(JAN1.plusDays(14), "5", "550")), List.of(),
            prices(JAN1, "100", JAN1.plusDays(14), "110", FEB1, "120"));
        var r = PositionValuation.period(List.of(p), JAN1, FEB1);
        assertThat(r.opening()).isEqualByComparingTo("1000.00");
        assertThat(r.closing()).isEqualByComparingTo("1800.00");
        assertThat(r.netFlow()).isEqualByComparingTo("550.00");
        // 1,800 − 1,000 − 550 = 250: 200 on the first 10 units, 50 on the 5 bought at 110.
        assertThat(r.marketMovement()).isEqualByComparingTo("250.00");
        assertThat(r.valued()).isEqualTo(1);
    }

    @Test
    void aPositionWithoutANearbyPriceIsLeftOutAndNamed() {
        var p = new PositionValuation.Position("Stale Fund", bd("10"), List.of(buy(JAN1.minusDays(30), "10", "1000")), List.of(),
            prices(JAN1.minusDays(40), "100", FEB1, "110"));
        var r = PositionValuation.period(List.of(p), JAN1, FEB1);
        assertThat(r.valued()).isZero();
        assertThat(r.marketMovement()).isEqualByComparingTo("0.00");
        assertThat(r.excluded()).singleElement().asString().startsWith("Stale Fund: no stored price within 10 days of 2026-01-01");
    }

    @Test
    void aSplitInsideThePeriodExcludesThePosition() {
        var p = new PositionValuation.Position("Split Co", bd("20"), List.of(buy(JAN1.minusDays(5), "10", "1000")),
            List.of(JAN1.plusDays(10)), prices(JAN1, "100", FEB1, "55"));
        var r = PositionValuation.period(List.of(p), JAN1, FEB1);
        assertThat(r.excluded()).singleElement().asString().contains("split, bonus or demerger");
    }

    @Test
    void closedPositionsWithNoActivityAreSkippedSilently() {
        var p = new PositionValuation.Position("Sold Long Ago", bd("0"),
            List.of(buy(JAN1.minusYears(2), "10", "1000"), new PositionValuation.Move(JAN1.minusYears(1), bd("-10"), bd("-1500"), false)),
            List.of(), new TreeMap<>());
        var r = PositionValuation.period(List.of(p), JAN1, FEB1);
        assertThat(r.excluded()).isEmpty();
        assertThat(r.valued()).isZero();
    }

    @Test
    void timeWeightedReturnIgnoresTheSizeAndTimingOfDeposits() {
        // Price +10% in January, −10% in February. A large deposit at the end of January
        // hurts the money-weighted result, but the time-weighted one is (1.1 × 0.9) − 1 = −1%.
        var p = new PositionValuation.Position("ABC", bd("110"),
            List.of(buy(JAN1, "10", "1000"), buy(FEB1, "100", "11000")), List.of(),
            prices(JAN1, "100", FEB1, "110", MAR1, "99"));
        var twr = PositionValuation.timeWeighted(List.of(p), JAN1, MAR1);
        assertThat(twr.cumulativePercent().doubleValue()).isCloseTo(-1.0, within(0.01));
        assertThat(twr.annualisedPercent()).isNull();
        assertThat(twr.periodsUsed()).isEqualTo(2);
    }
}
