package com.marketai.tax.service;

import com.marketai.income.entity.IncomeSource;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.tax.lot.IncomeTaxSurcharge;
import com.marketai.tax.lot.IncomeTaxSurcharge.Regime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TaxSurchargeTest {

    private IncomeRepository incomes;
    private PortfolioService portfolio;
    private MfRedemptionRepository redemptions;
    private TaxService service;

    @BeforeEach
    void setUp() {
        incomes = mock(IncomeRepository.class);
        portfolio = mock(PortfolioService.class);
        redemptions = mock(MfRedemptionRepository.class);
        when(redemptions.findByUserIdOrderByRedemptionDateDesc(any())).thenReturn(List.of());
        when(incomes.sumTds(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        service = new TaxService(incomes, redemptions, portfolio);
    }

    private void given(String salary, String dividends, String shortTerm, String longTerm) {
        List<Object[]> rows = new ArrayList<>();
        if (salary != null) rows.add(new Object[]{IncomeSource.SALARY, new BigDecimal(salary)});
        if (dividends != null) rows.add(new Object[]{IncomeSource.DIVIDEND, new BigDecimal(dividends)});
        when(incomes.sumBySource(any(), any(), any())).thenReturn(rows);
        when(portfolio.realisedEquity(any(), any(), any())).thenReturn(new PortfolioService.RealisedEquity(
            new BigDecimal(shortTerm), new BigDecimal(longTerm), List.of(), BigDecimal.ZERO));
    }

    @Test
    @DisplayName("bands: none to ₹50L, 10%, 15%, then 25%/37% only on income other than gains and dividends")
    void bands() {
        assertThat(IncomeTaxSurcharge.rates(new BigDecimal("5000000"), null, Regime.NEW).general()).isZero();
        assertThat(IncomeTaxSurcharge.rates(new BigDecimal("6000000"), null, Regime.NEW).general()).isEqualByComparingTo("0.10");
        assertThat(IncomeTaxSurcharge.rates(new BigDecimal("15000000"), null, Regime.NEW).general()).isEqualByComparingTo("0.15");

        var mostlyGains = IncomeTaxSurcharge.rates(new BigDecimal("30000000"), new BigDecimal("15000000"), Regime.NEW);
        assertThat(mostlyGains.general()).isEqualByComparingTo("0.15");

        var high = IncomeTaxSurcharge.rates(new BigDecimal("30000000"), new BigDecimal("25000000"), Regime.NEW);
        assertThat(high.general()).isEqualByComparingTo("0.25");
        assertThat(high.specialIncome()).isEqualByComparingTo("0.15");

        var top = new BigDecimal("60000000");
        assertThat(IncomeTaxSurcharge.rates(top, top, Regime.OLD).general()).isEqualByComparingTo("0.37");
        assertThat(IncomeTaxSurcharge.rates(top, top, Regime.NEW).general()).isEqualByComparingTo("0.25");
        assertThat(IncomeTaxSurcharge.rates(top, top, Regime.OLD).specialIncome()).isEqualByComparingTo("0.15");
    }

    @Test
    @DisplayName("₹63L recorded income: 10% surcharge and cess on gains, dividends at 30% because salary alone is in the top slab")
    void recordedIncomeAboveFiftyLakh() {
        given("6000000", "100000", "200000", "0");

        TaxResponse r = service.summary(1L, 2026);

        assertThat(r.getTotalIncomeBasis()).isEqualTo("RECORDED");
        assertThat(r.getTotalIncomeUsed()).isEqualByComparingTo("6300000");
        assertThat(r.getSurchargeRate()).isEqualByComparingTo("0.10");
        // 2,00,000 × 20% = 40,000; +10% = 44,000; +4% = 45,760
        assertThat(r.getCapitalGainsTax()).isEqualByComparingTo("45760");
        // dividends 1,00,000 × 30% × 1.10 × 1.04 = 34,320
        assertThat(r.getEstimatedTaxLow()).isEqualByComparingTo("80080");
        assertThat(r.getEstimatedTaxHigh()).isEqualByComparingTo("80080");
        assertThat(r.getNotes()).anyMatch(n -> n.contains("Surcharge of 10%") && n.contains("rent or business income"));
    }

    @Test
    @DisplayName("entered ₹3Cr with ₹50L long-term gain: 25% on slab tax, capital-gains surcharge capped at 15%")
    void enteredIncomeCapsGainsSurcharge() {
        given(null, null, "0", "5000000");

        TaxResponse r = service.summary(1L, 2026, new BigDecimal("30000000"), Regime.NEW);

        assertThat(r.getTotalIncomeBasis()).isEqualTo("ENTERED");
        assertThat(r.getSurchargeRate()).isEqualByComparingTo("0.25");
        assertThat(r.getSpecialIncomeSurchargeRate()).isEqualByComparingTo("0.15");
        // (50,00,000 − 1,25,000) × 12.5% = 6,09,375; +15% = 7,00,781.25; +4% = 7,28,812.50
        assertThat(r.getCapitalGainsTax()).isEqualByComparingTo("728812.50");
        assertThat(r.getNotes()).anyMatch(n -> n.contains("capped at 15%") && n.contains("Marginal relief"));
    }

    @Test
    @DisplayName("below ₹50L: no surcharge, but dividends still carry the 4% cess")
    void noSurchargeBelowThreshold() {
        given("1000000", "10000", "0", "0");

        TaxResponse r = service.summary(1L, 2026);

        assertThat(r.getSurchargeRate()).isZero();
        // 10,000 × 10% × 1.04 = 1,040 and × 30% × 1.04 = 3,120
        assertThat(r.getEstimatedTaxLow()).isEqualByComparingTo("1040");
        assertThat(r.getEstimatedTaxHigh()).isEqualByComparingTo("3120");
        assertThat(r.getNotes()).anyMatch(n -> n.startsWith("No surcharge"));
    }

    private static com.marketai.redemption.entity.MfRedemption mf(String name, String treatment, String st, String lt) {
        BigDecimal s = new BigDecimal(st), l = new BigDecimal(lt);
        return com.marketai.redemption.entity.MfRedemption.builder().fundName(name)
            .redemptionDate(java.time.LocalDate.of(2026, 6, 1)).taxTreatment(treatment)
            .shortTermGain(s).longTermGain(l).capitalGain(s.add(l)).build();
    }

    @Test
    @DisplayName("a debt fund's short-term gain is slab income; its long-term gain gets no exemption")
    void nonEquityFundsAreTaxedByTheirOwnRules() {
        given(null, null, "0", "0");
        when(redemptions.findByUserIdOrderByRedemptionDateDesc(any())).thenReturn(List.of(
            mf("Corporate Bond Fund", "SPECIFIED", "100000", "0"),
            mf("Gold ETF", "OTHER", "0", "40000")));

        TaxResponse r = service.summary(1L, 2026);

        assertThat(r.getSlabTaxedGains()).isEqualByComparingTo("100000");
        assertThat(r.getLongTermGainsWithoutExemption()).isEqualByComparingTo("40000");
        // 40,000 × 12.5% = 5,000 (no exemption), + 4% cess = 5,200
        assertThat(r.getCapitalGainsTax()).isEqualByComparingTo("5200");
        // slab 10%–30% on 1,00,000, + cess: 10,400 – 31,200
        assertThat(r.getEstimatedTaxLow()).isEqualByComparingTo("15600");
        assertThat(r.getEstimatedTaxHigh()).isEqualByComparingTo("36400");
    }

    @Test
    @DisplayName("a fund of unknown type is priced as equity at the low end and at the 30% slab at the high end")
    void unknownFundWidensTheRange() {
        given(null, null, "0", "0");
        when(redemptions.findByUserIdOrderByRedemptionDateDesc(any())).thenReturn(List.of(
            mf("Balanced Advantage Fund", null, "50000", "0")));

        TaxResponse r = service.summary(1L, 2026);

        assertThat(r.getUnknownTreatmentGains()).isEqualByComparingTo("50000");
        assertThat(r.getEstimatedTaxLow()).isEqualByComparingTo("10400");  // 20% + cess
        assertThat(r.getEstimatedTaxHigh()).isEqualByComparingTo("15600"); // 30% + cess
        assertThat(r.getNotes()).anyMatch(n -> n.contains("Balanced Advantage Fund") && n.contains("tax type is not known"));
    }

    @Test
    @DisplayName("set-off: short-term losses hit the hardest-taxed gains first; long-term losses only long-term gains")
    void setOffOrder() {
        var g = TaxService.setOff(new BigDecimal("-30000"), new BigDecimal("20000"),
            new BigDecimal("50000"), new BigDecimal("-60000"));
        assertThat(g.shortTermSlab()).isZero();
        assertThat(g.shortTerm20()).isZero();
        // 10,000 of short-term loss left, then 60,000 long-term loss: 50,000 equity LT absorbs 50,000
        assertThat(g.longTerm112A()).isZero();
        assertThat(g.carriedForward()).isEqualByComparingTo("20000");
    }
}
