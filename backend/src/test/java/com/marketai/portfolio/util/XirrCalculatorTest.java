package com.marketai.portfolio.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

class XirrCalculatorTest {

    @Test
    void computesKnownXirr_singleInvestmentDoublingInOneYear() {
        // Invest 100,000 on day 0, worth 110,000 exactly one year later -> XIRR should be ~10%.
        java.util.List<XirrCalculator.CashFlow> flows = Arrays.asList(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-100000")),
            new XirrCalculator.CashFlow(LocalDate.of(2026, 1, 1), new BigDecimal("110000")));

        Double xirr = XirrCalculator.computeXirrPercent(flows);

        assertThat(xirr).isNotNull();
        assertThat(xirr).isCloseTo(10.0, org.assertj.core.data.Offset.offset(0.5));
    }

    @Test
    void computesKnownXirr_multipleBuysAndAFinalValue() {
        // Two buys of 50,000 each six months apart, current value 115,000 one year after the
        // first buy — a real multi-cashflow case, not just a single in/out pair.
        java.util.List<XirrCalculator.CashFlow> flows = Arrays.asList(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-50000")),
            new XirrCalculator.CashFlow(LocalDate.of(2025, 7, 1), new BigDecimal("-50000")),
            new XirrCalculator.CashFlow(LocalDate.of(2026, 1, 1), new BigDecimal("115000")));

        Double xirr = XirrCalculator.computeXirrPercent(flows);

        assertThat(xirr).isNotNull();
        assertThat(xirr).isGreaterThan(0);
    }

    @Test
    void returnsNullWhenFewerThanTwoFlows() {
        assertThat(XirrCalculator.computeXirrPercent(Collections.singletonList(
            new XirrCalculator.CashFlow(LocalDate.now(), new BigDecimal("-1000"))))).isNull();
        assertThat(XirrCalculator.computeXirrPercent(Collections.emptyList())).isNull();
        assertThat(XirrCalculator.computeXirrPercent(null)).isNull();
    }

    @Test
    void returnsNullWhenAllFlowsSameSign_noRealReturnToCompute() {
        java.util.List<XirrCalculator.CashFlow> flows = Arrays.asList(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-50000")),
            new XirrCalculator.CashFlow(LocalDate.of(2025, 7, 1), new BigDecimal("-50000")));

        assertThat(XirrCalculator.computeXirrPercent(flows)).isNull();
    }

    @Test
    void handlesALoss_negativeXirr() {
        java.util.List<XirrCalculator.CashFlow> flows = Arrays.asList(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-100000")),
            new XirrCalculator.CashFlow(LocalDate.of(2026, 1, 1), new BigDecimal("80000")));

        Double xirr = XirrCalculator.computeXirrPercent(flows);

        assertThat(xirr).isNotNull();
        assertThat(xirr).isLessThan(0);
    }

    /**
     * Reference values solved independently by bisection on the XIRR equation, with Excel's
     * day-count (actual days / 365). The solver must agree to 0.01 percentage points.
     */
    @Test
    void matchesSpreadsheetXirrToOneHundredthOfAPercent_singleLumpLeapYear() {
        var flows = java.util.List.of(
            new XirrCalculator.CashFlow(java.time.LocalDate.of(2024, 1, 1), new java.math.BigDecimal("-100")),
            new XirrCalculator.CashFlow(java.time.LocalDate.of(2025, 1, 1), new java.math.BigDecimal("110")));
        assertThat(XirrCalculator.computeXirrPercent(flows)).isCloseTo(9.97136, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void matchesSpreadsheetXirrToOneHundredthOfAPercent_stagedBuysThenExit() {
        var flows = java.util.List.of(
            new XirrCalculator.CashFlow(java.time.LocalDate.of(2023, 1, 15), new java.math.BigDecimal("-1000")),
            new XirrCalculator.CashFlow(java.time.LocalDate.of(2023, 7, 10), new java.math.BigDecimal("-500")),
            new XirrCalculator.CashFlow(java.time.LocalDate.of(2025, 2, 20), new java.math.BigDecimal("1800")));
        assertThat(XirrCalculator.computeXirrPercent(flows)).isCloseTo(9.83759, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void reportsMultipleRatesInsteadOfPickingOne() {
        // −100, +230, −132 a year apart: NPV is zero at both ~10% and ~20% a year.
        var flows = java.util.List.of(
            new XirrCalculator.CashFlow(LocalDate.of(2021, 1, 1), new BigDecimal("-100")),
            new XirrCalculator.CashFlow(LocalDate.of(2022, 1, 1), new BigDecimal("230")),
            new XirrCalculator.CashFlow(LocalDate.of(2023, 1, 1), new BigDecimal("-132")));
        XirrCalculator.Solution s = XirrCalculator.solve(flows);
        assertThat(s.status()).isEqualTo(XirrCalculator.Status.MULTIPLE_RATES);
        assertThat(s.roots()).hasSize(2);
        assertThat(s.roots().get(0)).isCloseTo(10.0, org.assertj.core.data.Offset.offset(0.05));
        assertThat(s.roots().get(1)).isCloseTo(20.0, org.assertj.core.data.Offset.offset(0.05));
        assertThat(XirrCalculator.computeXirrPercent(flows)).isNull();
    }

    @Test
    void findsADeepLossRateFarFromATenPercentGuess() {
        // A 60% loss over 59 days annualises to about −99.7%.
        var flows = java.util.List.of(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-1000")),
            new XirrCalculator.CashFlow(LocalDate.of(2025, 3, 1), new BigDecimal("400")));
        XirrCalculator.Solution s = XirrCalculator.solve(flows);
        assertThat(s.status()).isEqualTo(XirrCalculator.Status.OK);
        double expected = (Math.pow(0.4, 365.0 / 59) - 1) * 100;
        assertThat(s.ratePercent()).isCloseTo(expected, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void veryHighRateStillFound() {
        // Tripling in a year is 200%.
        var flows = java.util.List.of(
            new XirrCalculator.CashFlow(LocalDate.of(2025, 1, 1), new BigDecimal("-100")),
            new XirrCalculator.CashFlow(LocalDate.of(2026, 1, 1), new BigDecimal("300")));
        assertThat(XirrCalculator.computeXirrPercent(flows)).isCloseTo(200.0, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void underAYearTheHeadlineIsTheSimpleReturn() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        XirrCalculator.ReturnFigure r = XirrCalculator.headline(new BigDecimal("150.0"), null,
            today.minusDays(40), today, new BigDecimal("8.0"));
        assertThat(r.basis()).isEqualTo(XirrCalculator.BASIS_ABSOLUTE);
        assertThat(r.valuePercent()).isEqualByComparingTo("8.00");
        assertThat(r.note()).contains("40 days").contains("not annualised");
    }

    @Test
    void fromAYearTheHeadlineIsXirr() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        XirrCalculator.ReturnFigure r = XirrCalculator.headline(new BigDecimal("12.3"), null,
            today.minusDays(400), today, new BigDecimal("13.5"));
        assertThat(r.basis()).isEqualTo(XirrCalculator.BASIS_XIRR);
        assertThat(r.valuePercent()).isEqualByComparingTo("12.3");
        assertThat(r.spanDays()).isEqualTo(400L);
    }

    @Test
    void multipleRatesAreShownAsSuchNotAsANumber() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        var s = new XirrCalculator.Solution(XirrCalculator.Status.MULTIPLE_RATES, null, java.util.List.of(10.0, 20.0));
        XirrCalculator.ReturnFigure r = XirrCalculator.headline(null, s, today.minusDays(800), today, new BigDecimal("5"));
        assertThat(r.basis()).isEqualTo(XirrCalculator.BASIS_MULTIPLE_RATES);
        assertThat(r.valuePercent()).isNull();
        assertThat(r.note()).contains("10.0%, 20.0%");
    }

    @Test
    void unknownStartDateFallsBackToXirrWithANote() {
        LocalDate today = LocalDate.of(2026, 12, 24);
        XirrCalculator.ReturnFigure r = XirrCalculator.headline(new BigDecimal("9.99"), null, null, today, null);
        assertThat(r.basis()).isEqualTo(XirrCalculator.BASIS_XIRR);
        assertThat(r.note()).contains("unknown");
    }
}
