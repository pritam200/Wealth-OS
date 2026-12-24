package com.marketai.fundtax;

import com.marketai.fundtax.FundTaxRules.Rate;
import com.marketai.fundtax.FundTaxRules.Treatment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class FundTaxRulesTest {

    private static final LocalDate FY26 = LocalDate.of(2026, 6, 1);
    private static final LocalDate FY24 = LocalDate.of(2024, 9, 1);

    private static Treatment t(String category, LocalDate soldOn) {
        return FundTaxRules.classify(category, null, soldOn).treatment();
    }

    @Test
    @DisplayName("category decides the type; gold and overseas funds change at the FY 2025-26 definition")
    void classifiesByCategoryAndDefinition() {
        assertThat(t("Equity Scheme - ELSS", FY26)).isEqualTo(Treatment.EQUITY_ORIENTED);
        assertThat(t("Hybrid Scheme - Arbitrage Fund", FY26)).isEqualTo(Treatment.EQUITY_ORIENTED);
        assertThat(t("Hybrid Scheme - Aggressive Hybrid Fund", FY26)).isEqualTo(Treatment.EQUITY_ORIENTED);
        assertThat(t("Debt Scheme - Liquid Fund", FY26)).isEqualTo(Treatment.SPECIFIED);
        assertThat(t("Hybrid Scheme - Conservative Hybrid Fund", FY26)).isEqualTo(Treatment.SPECIFIED);

        assertThat(t("Other Scheme - Gold ETF", FY26)).isEqualTo(Treatment.OTHER);
        assertThat(t("Other Scheme - Gold ETF", FY24)).isEqualTo(Treatment.SPECIFIED);
        assertThat(t("Other Scheme - FoF Overseas", FY26)).isEqualTo(Treatment.OTHER);
        assertThat(t("Other Scheme - FoF Overseas", FY24)).isEqualTo(Treatment.SPECIFIED);

        assertThat(t("Hybrid Scheme - Balanced Advantage", FY26)).isEqualTo(Treatment.UNKNOWN);
        assertThat(t("Other Scheme - Index Funds", FY26)).isEqualTo(Treatment.UNKNOWN);
        assertThat(t(null, FY26)).isEqualTo(Treatment.UNKNOWN);
    }

    @Test
    void enteredTypeWinsOverCategory() {
        var c = FundTaxRules.classify("Other Scheme - Index Funds", "equity_oriented", FY26);
        assertThat(c.treatment()).isEqualTo(Treatment.EQUITY_ORIENTED);
        assertThat(c.basis()).contains("entered");
    }

    @Test
    @DisplayName("specified-fund units bought from April 2023 stay short-term; older units follow the 24-month rule")
    void specifiedLots() {
        LocalDate sold = LocalDate.of(2026, 6, 1);
        var recent = FundTaxRules.lotRule(Treatment.SPECIFIED, false, LocalDate.of(2023, 4, 1), sold);
        assertThat(recent.longTerm()).isFalse();
        assertThat(recent.rate()).isEqualTo(Rate.SLAB);

        var old = FundTaxRules.lotRule(Treatment.SPECIFIED, false, LocalDate.of(2023, 3, 31), sold);
        assertThat(old.longTerm()).isTrue();
        assertThat(old.rate()).isEqualTo(Rate.LONG_TERM_NO_EXEMPTION);
    }

    @Test
    void otherFundsUse24MonthsOr12WhenListed() {
        LocalDate bought = LocalDate.of(2025, 1, 1);
        LocalDate sold = LocalDate.of(2026, 6, 1); // 17 months
        assertThat(FundTaxRules.lotRule(Treatment.OTHER, false, bought, sold).rate()).isEqualTo(Rate.SLAB);
        assertThat(FundTaxRules.lotRule(Treatment.OTHER, true, bought, sold).rate()).isEqualTo(Rate.LONG_TERM_NO_EXEMPTION);
        assertThat(FundTaxRules.listed("Other Scheme - Gold ETF")).isTrue();
        assertThat(FundTaxRules.listed("Other Scheme - FoF Overseas")).isFalse();
    }

    @Test
    void equityLotsAndUnknowns() {
        LocalDate sold = LocalDate.of(2026, 6, 1);
        assertThat(FundTaxRules.lotRule(Treatment.EQUITY_ORIENTED, false, sold.minusMonths(12), sold).rate()).isEqualTo(Rate.EQUITY_SHORT_TERM);
        assertThat(FundTaxRules.lotRule(Treatment.EQUITY_ORIENTED, false, sold.minusMonths(13), sold).rate()).isEqualTo(Rate.EQUITY_LONG_TERM);
        assertThat(FundTaxRules.lotRule(Treatment.UNKNOWN, false, sold.minusYears(3), sold)).isNull();
        assertThat(FundTaxRules.lotRule(Treatment.EQUITY_ORIENTED, false, null, sold)).isNull();
    }
}
