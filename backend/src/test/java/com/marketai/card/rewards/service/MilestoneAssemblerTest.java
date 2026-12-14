package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.milestone.*;
import com.marketai.card.rewards.spi.MilestoneProgressProvider;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.valuation.PointValuation;
import com.marketai.card.rewards.valuation.PointValuator;
import com.marketai.card.rewards.valuation.SpendContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class MilestoneAssemblerTest {

    private static final LocalDate ON = LocalDate.of(2026, 12, 8);

    private static MilestoneAssembler assembler(String cardName, List<CardTxn> ledger, boolean hasData) {
        MilestoneProgressProvider p = (user, card, program, on, assumed) -> SeedViews.program(program).milestones().stream()
            .map(m -> MilestoneCalculator.compute(m, ledger, on,
                new MilestoneWindows.Inputs(m.windowDays(), m.windowAnchorDay(), 5, LocalDate.of(2026, 3, 1)),
                MilestoneTracker.applicability(m, cardName, assumed), hasData))
            .collect(Collectors.toList());
        return new MilestoneAssembler(List.of(p));
    }

    private static PointValuation valuation(String program, ValuationMode mode) {
        RewardProgramView v = SeedViews.program(program);
        return PointValuator.value(v, SeedViews.partners(), null, 10_000, mode, null, true);
    }

    private static SpendContext spend(String amount) {
        return new SpendContext(new BigDecimal(amount), "Other", null, null, null, ON, null);
    }

    private static CardTxn txn(String amount) {
        return new CardTxn(LocalDate.of(2026, 11, 10), new BigDecimal(amount), TxnKind.SPEND, "Other", "Store", "Store", null, false);
    }

    @Test
    @DisplayName("An unconfirmed variant is never counted, however close the card is to the threshold")
    void variantAssumedNeverCounted() {
        MilestoneAssembler.Result r = assembler("IndusInd", List.of(txn("495000")), true)
            .assemble(1L, 1L, "INDUSIND_LEGEND", true, ON, valuation("INDUSIND_LEGEND", ValuationMode.BEST_AVAILABLE),
                ValuationMode.BEST_AVAILABLE, spend("10000"));
        assertThat(r.countedValue()).isEqualByComparingTo("0");
        assertThat(r.milestones()).isNotEmpty().allSatisfy(m -> {
            assertThat(m.applicability()).isEqualTo("DEPENDS_ON_VARIANT");
            assertThat(m.counted()).isFalse();
        });
        assertThat(r.milestones().get(0).conditionNote()).contains("Depends on card variant");
    }

    @Test
    @DisplayName("A points reward is valued through the programme: Legend's 3,000 bonus points show a rupee value at stake")
    void pointsRewardValuedThroughProgramme() {
        MilestoneAssembler.Result r = assembler("IndusInd Legend", List.of(txn("100000")), true)
            .assemble(1L, 1L, "INDUSIND_LEGEND", false, ON, valuation("INDUSIND_LEGEND", ValuationMode.BEST_AVAILABLE),
                ValuationMode.BEST_AVAILABLE, null);
        var bonus = r.milestones().stream().filter(m -> m.key().equals("first_year_bonus")).findFirst().orElseThrow();
        assertThat(bonus.rewardPoints()).isEqualTo(3000L);
        assertThat(bonus.rewardValueInr()).isNotNull().isGreaterThan(new BigDecimal("300"));
        assertThat(bonus.counted()).isFalse();
        assertThat(r.countedValue()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("Listing progress for the wallet (no prospective spend) counts nothing")
    void walletListingCountsNothing() {
        MilestoneAssembler.Result r = assembler("HDFC MoneyBack+", List.of(txn("49000")), true)
            .assemble(1L, 1L, "HDFC_MONEYBACK_PLUS", false, ON, valuation("HDFC_MONEYBACK_PLUS", ValuationMode.BEST_AVAILABLE),
                ValuationMode.BEST_AVAILABLE, null);
        assertThat(r.countedValue()).isEqualByComparingTo("0");
        assertThat(r.milestones()).anySatisfy(m -> assertThat(m.rewardValueInr()).isEqualByComparingTo("500.00"));
    }

    @Test
    @DisplayName("A programme with no stored milestones yields an empty result and no caveat")
    void noMilestonesNoNoise() {
        MilestoneAssembler.Result r = assembler("IndusInd Tiger", List.of(txn("100")), true)
            .assemble(1L, 1L, "INDUSIND_TIGER", false, ON, null, ValuationMode.BEST_AVAILABLE, spend("1000"));
        assertThat(r.milestones()).isEmpty();
        assertThat(r.caveats()).isEmpty();
    }
}
