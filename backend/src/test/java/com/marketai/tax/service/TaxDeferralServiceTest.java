package com.marketai.tax.service;

import com.marketai.fundtax.FundTaxRules.Treatment;
import com.marketai.ports.FundTerms;
import com.marketai.tax.lot.TaxLot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TaxDeferralServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 1); // FY 2026-27

    private static TaxDeferralService.Context ctx(String realisedLt) {
        return new TaxDeferralService.Context(BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("0.10"), new BigDecimal("0.30"),
            new BigDecimal(realisedLt), 2026);
    }

    private static TaxLot lot(LocalDate bought, String units, String cost) {
        return new TaxLot("L", bought, new BigDecimal(units), new BigDecimal(cost), null);
    }

    @Test
    @DisplayName("an equity lot turning long-term in 30 days: 20% now vs 12.5% above the exemption left")
    void equityLotWithinWindow() {
        // bought 1 Jul 2025 → long-term from 2 Jul 2026; 1,000 units, ₹100 → ₹400 = ₹3,00,000 gain
        var c = TaxDeferralService.evaluate("INFY.NS", "Infosys", null, true, null,
            List.of(lot(LocalDate.of(2025, 7, 1), "1000", "100")), new BigDecimal("400"), TODAY, 90, ctx("25000"));

        assertThat(c).hasSize(1);
        var x = c.get(0);
        assertThat(x.longTermOn()).isEqualTo(LocalDate.of(2025, 7, 1).plusMonths(12).plusDays(1));
        assertThat(x.daysToWait()).isEqualTo(31);
        // now: 3,00,000 × 20% × 1.04 = 62,400
        assertThat(x.taxNowHigh()).isEqualByComparingTo("62400");
        // later: (3,00,000 − 1,00,000 left) × 12.5% × 1.04 = 26,000
        assertThat(x.taxIfWait()).isEqualByComparingTo("26000");
        assertThat(x.savingHigh()).isEqualByComparingTo("36400");
    }

    @Test
    void lotsOutsideTheWindowLossesAndLongTermLotsAreLeftOut() {
        var c = TaxDeferralService.evaluate("X.NS", "X", null, true, null, List.of(
                lot(LocalDate.of(2026, 1, 1), "10", "100"),   // long-term in 7 months
                lot(LocalDate.of(2025, 7, 1), "10", "500"),   // in a loss at ₹400
                lot(LocalDate.of(2024, 1, 1), "10", "100")),  // already long-term
            new BigDecimal("400"), TODAY, 90, ctx("0"));
        assertThat(c).isEmpty();
    }

    @Test
    @DisplayName("a specified debt fund bought after March 2023 never turns long-term, so there is nothing to wait for")
    void specifiedFundHasNoDeferral() {
        var c = TaxDeferralService.evaluate("DEBT.MF", "Debt", Treatment.SPECIFIED, false, null,
            List.of(lot(LocalDate.of(2024, 6, 15), "100", "10")), new BigDecimal("12"), TODAY, 365, ctx("0"));
        assertThat(c).isEmpty();
    }

    @Test
    @DisplayName("an overseas fund of funds: slab now vs 12.5% later, and the exit load waiting also avoids")
    void otherFundShowsSlabRangeAndExitLoad() {
        // bought 20 Jun 2024 → long-term (24 months) from 21 Jun 2026; exit load 1% within 730 days
        var load = new FundTerms.ExitLoad(730, new BigDecimal("0.01"));
        var c = TaxDeferralService.evaluate("INTL.MF", "Overseas FoF", Treatment.OTHER, false, load,
            List.of(lot(LocalDate.of(2024, 6, 20), "1000", "10")), new BigDecimal("20"), TODAY, 90, ctx("0"));

        assertThat(c).hasSize(1);
        var x = c.get(0);
        // gain 10,000: now 10% → 1,040, 30% → 3,120; later 12.5% → 1,300
        assertThat(x.taxNowLow()).isEqualByComparingTo("1040");
        assertThat(x.taxNowHigh()).isEqualByComparingTo("3120");
        assertThat(x.taxIfWait()).isEqualByComparingTo("1300");
        assertThat(x.savingLow()).isEqualByComparingTo("-260");
        assertThat(x.savingHigh()).isEqualByComparingTo("1820");
        assertThat(x.exitLoadAvoided()).isEqualByComparingTo("200");
        assertThat(x.note()).contains("slab below 12.5%");
    }
}
