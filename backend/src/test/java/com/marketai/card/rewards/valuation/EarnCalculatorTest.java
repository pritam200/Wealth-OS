package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.service.SeedViews;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EarnCalculatorTest {

    private static final LocalDate TUESDAY = LocalDate.of(2026, 12, 8);
    private static final LocalDate SATURDAY = LocalDate.of(2026, 12, 12);

    private static SpendContext spend(String amount, String category, String merchant, LocalDate date) {
        return new SpendContext(new BigDecimal(amount), category, merchant, null, null, date, null);
    }

    private static EarnResult earn(String program, SpendContext ctx, Map<String, Long> used) {
        return EarnCalculator.compute(SeedViews.program(program).earnRules(), ctx, used);
    }

    @Test
    @DisplayName("Regalia Gold: base earn floors to whole ₹200 blocks")
    void regaliaBase() {
        EarnResult r = earn("HDFC_REGALIA_GOLD", spend("1999", "Other", null, TUESDAY), Map.of());
        assertThat(r.points()).isEqualTo(45); // 9 blocks x 5
    }

    @Test
    @DisplayName("Regalia Gold: the same spend before 15 May 2026 earns at the older 4 RP per ₹150")
    void regaliaOldRate() {
        EarnResult r = earn("HDFC_REGALIA_GOLD", spend("1500", "Other", null, LocalDate.of(2026, 3, 1)), Map.of());
        assertThat(r.points()).isEqualTo(40);
    }

    @Test
    @DisplayName("Regalia Gold: 5X merchant earns the bonus on top of base, bonus capped at 5,000 a month")
    void regaliaMerchantBonusAndCap() {
        EarnResult small = earn("HDFC_REGALIA_GOLD", spend("10000", "Shopping", "Myntra", TUESDAY), Map.of());
        assertThat(small.points()).isEqualTo(1250); // 50 blocks x 25
        assertThat(small.basePoints()).isEqualTo(250);
        assertThat(small.capReached()).isFalse();

        EarnResult large = earn("HDFC_REGALIA_GOLD", spend("100000", "Shopping", "Myntra", TUESDAY), Map.of());
        // raw 12,500, base 2,500, bonus 10,000 clipped to 5,000: base earning continues past the cap
        assertThat(large.points()).isEqualTo(7500);
        assertThat(large.capReached()).isTrue();
    }

    @Test
    @DisplayName("Regalia Gold: bonus cap headroom already used this month is respected")
    void regaliaCapUsed() {
        EarnResult r = earn("HDFC_REGALIA_GOLD", spend("10000", "Shopping", "Nykaa", TUESDAY),
            Map.of("HDFC_RG_5X", 4600L));
        assertThat(r.points()).isEqualTo(250 + 400);
        assertThat(r.capReached()).isTrue();
        assertThat(r.capRemainingAfter()).isZero();
    }

    @Test
    @DisplayName("Regalia Gold: a TOTAL cap (groceries) clips everything, not just a bonus")
    void regaliaGroceryCap() {
        EarnResult r = earn("HDFC_REGALIA_GOLD", spend("100000", "Groceries", null, TUESDAY), Map.of());
        assertThat(r.points()).isEqualTo(2000);
        assertThat(r.capReached()).isTrue();
        EarnResult partial = earn("HDFC_REGALIA_GOLD", spend("100000", "Groceries", null, TUESDAY), Map.of("HDFC_RG_GROCERY", 1900L));
        assertThat(partial.points()).isEqualTo(100);
    }

    @Test
    @DisplayName("Fuel earns nothing on every stored programme that excludes it")
    void fuelExcluded() {
        for (String p : List.of("HDFC_REGALIA_GOLD", "HDFC_MONEYBACK_PLUS", "INDUSIND_TIGER", "IDFC_FIRST_REWARDS", "FEDERAL_SIGNET", "ICICI_REWARDS")) {
            EarnResult r = earn(p, spend("5000", "Fuel", "HPCL", TUESDAY), Map.of());
            assertThat(r.excluded()).as(p).isTrue();
            assertThat(r.points()).as(p).isZero();
        }
    }

    @Test
    @DisplayName("Rent earns no points on Regalia Gold and carries the 1% fee plus GST")
    void rentSurcharge() {
        EarnResult r = earn("HDFC_REGALIA_GOLD", spend("50000", "Rent", null, TUESDAY), Map.of());
        assertThat(r.points()).isZero();
        assertThat(r.surchargeInr()).isEqualByComparingTo("590.00"); // 500 + 18% GST
    }

    @Test
    @DisplayName("MoneyBack+: 10X merchant matches by merchant name, other spends earn the base rate")
    void moneyBack() {
        assertThat(earn("HDFC_MONEYBACK_PLUS", spend("1000", "Shopping", "Amazon", TUESDAY), Map.of()).points()).isEqualTo(100);
        assertThat(earn("HDFC_MONEYBACK_PLUS", spend("1000", "Shopping", "Croma", TUESDAY), Map.of()).points()).isEqualTo(10);
    }

    @Test
    @DisplayName("MoneyBack+: wallet loads earn nothing even at a 10X merchant")
    void moneyBackWalletExcluded() {
        SpendContext ctx = new SpendContext(new BigDecimal("2000"), "Other", "Amazon wallet load", "6540", null, TUESDAY, null);
        assertThat(earn("HDFC_MONEYBACK_PLUS", ctx, Map.of()).points()).isZero();
    }

    @Test
    @DisplayName("IndusInd Legend: weekends earn double, and only whole ₹100 blocks count")
    void legendWeekend() {
        assertThat(earn("INDUSIND_LEGEND", spend("499", "Other", null, TUESDAY), Map.of()).points()).isEqualTo(4);
        assertThat(earn("INDUSIND_LEGEND", spend("499", "Other", null, SATURDAY), Map.of()).points()).isEqualTo(8);
    }

    @Test
    @DisplayName("IndusInd Tiger: slab depends on annual spend, and falls to the lowest slab with a note when unknown")
    void tigerSlabs() {
        SpendContext unknown = spend("10000", "Other", null, TUESDAY);
        EarnResult low = earn("INDUSIND_TIGER", unknown, Map.of());
        assertThat(low.points()).isEqualTo(100);
        assertThat(low.notes()).anyMatch(n -> n.contains("lowest slab"));

        SpendContext mid = new SpendContext(new BigDecimal("10000"), "Other", null, null, null, TUESDAY, new BigDecimal("300000"));
        assertThat(earn("INDUSIND_TIGER", mid, Map.of()).points()).isEqualTo(400);
    }

    @Test
    @DisplayName("IDFC FIRST: 3 RP per ₹200, and nothing below the ₹200 minimum")
    void idfcBase() {
        assertThat(earn("IDFC_FIRST_REWARDS", spend("1000", "Other", null, TUESDAY), Map.of()).points()).isEqualTo(15);
        assertThat(earn("IDFC_FIRST_REWARDS", spend("150", "Other", null, TUESDAY), Map.of()).points()).isZero();
    }

    @Test
    @DisplayName("Federal Signet insurance is capped at 250 points a month")
    void federalInsuranceCap() {
        EarnResult r = earn("FEDERAL_SIGNET", spend("100000", "Insurance", null, TUESDAY), Map.of());
        assertThat(r.points()).isEqualTo(250);
    }

    @Test
    @DisplayName("A programme with no earn rules returns zero with an explanation rather than guessing")
    void noRules() {
        EarnResult r = EarnCalculator.compute(List.of(), spend("1000", "Other", null, TUESDAY), Map.of());
        assertThat(r.points()).isZero();
        assertThat(r.notes()).isNotEmpty();
    }
}
