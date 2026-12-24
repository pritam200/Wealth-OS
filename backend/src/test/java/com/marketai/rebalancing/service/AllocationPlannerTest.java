package com.marketai.rebalancing.service;

import com.marketai.rebalancing.service.AllocationPlanner.AssetClass;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AllocationPlannerTest {

    private static Map<AssetClass, BigDecimal> m(Object... kv) {
        Map<AssetClass, BigDecimal> out = new EnumMap<>(AssetClass.class);
        for (int i = 0; i < kv.length; i += 2) out.put((AssetClass) kv[i], new BigDecimal(kv[i + 1].toString()));
        return out;
    }

    @Test
    @DisplayName("5/25 band: the smaller of 5 points and a quarter of the target")
    void band() {
        assertThat(AllocationPlanner.band(new BigDecimal("60"))).isEqualByComparingTo("5");
        assertThat(AllocationPlanner.band(new BigDecimal("10"))).isEqualByComparingTo("2.5");
        assertThat(AllocationPlanner.band(new BigDecimal("20"))).isEqualByComparingTo("5");
    }

    @Test
    void driftFlagsOnlyClassesOutsideTheirBand() {
        // 70 / 24 / 6 against 60 / 30 / 10
        var d = AllocationPlanner.drift(m(AssetClass.EQUITY, 700000, AssetClass.DEBT, 240000, AssetClass.GOLD, 60000),
            m(AssetClass.EQUITY, 60, AssetClass.DEBT, 30, AssetClass.GOLD, 10));
        var eq = d.stream().filter(x -> x.assetClass() == AssetClass.EQUITY).findFirst().orElseThrow();
        var debt = d.stream().filter(x -> x.assetClass() == AssetClass.DEBT).findFirst().orElseThrow();
        var gold = d.stream().filter(x -> x.assetClass() == AssetClass.GOLD).findFirst().orElseThrow();
        assertThat(eq.outOfBand()).isTrue();          // +10 > 5
        assertThat(eq.gap()).isEqualByComparingTo("-100000");
        assertThat(debt.outOfBand()).isTrue();        // −6 > 5
        assertThat(gold.outOfBand()).isTrue();        // −4 > 2.5
        assertThat(gold.bandPts()).isEqualByComparingTo("2.5");

        var inBand = AllocationPlanner.drift(m(AssetClass.EQUITY, 640000, AssetClass.DEBT, 360000),
            m(AssetClass.EQUITY, 60, AssetClass.DEBT, 40));
        assertThat(inBand).noneMatch(AllocationPlanner.Drift::outOfBand);
    }

    @Test
    @DisplayName("new money goes to the underweights first and reports what would reach target without selling")
    void newMoneyFillsUnderweights() {
        var values = m(AssetClass.EQUITY, 700000, AssetClass.DEBT, 300000);
        var targets = m(AssetClass.EQUITY, 60, AssetClass.DEBT, 40);

        var plan = AllocationPlanner.allocate(values, targets, new BigDecimal("100000"));
        // new total 11,00,000: debt needs 4,40,000 − 3,00,000 = 1,40,000 > 1,00,000 → all to debt
        assertThat(plan.split().get(AssetClass.DEBT)).isEqualByComparingTo("100000");
        assertThat(plan.split()).doesNotContainKey(AssetClass.EQUITY);
        // 7,00,000 / 60% = 11,66,667 → 1,66,667 of new money reaches target exactly
        assertThat(plan.toReachTarget()).isEqualByComparingTo("166667");
        var equityAfter = plan.after().stream().filter(x -> x.assetClass() == AssetClass.EQUITY).findFirst().orElseThrow();
        assertThat(equityAfter.actualPct()).isEqualByComparingTo("63.64");
        assertThat(equityAfter.outOfBand()).isFalse();
    }

    @Test
    void leftoverNewMoneyFollowsTheTargetMix() {
        var plan = AllocationPlanner.allocate(m(AssetClass.EQUITY, 60, AssetClass.DEBT, 40),
            m(AssetClass.EQUITY, 60, AssetClass.DEBT, 40), new BigDecimal("100"));
        assertThat(plan.split().get(AssetClass.EQUITY)).isEqualByComparingTo("60");
        assertThat(plan.split().get(AssetClass.DEBT)).isEqualByComparingTo("40");
    }

    @Test
    void aHeldClassWithAZeroTargetCannotBeFixedByNewMoney() {
        var plan = AllocationPlanner.allocate(m(AssetClass.EQUITY, 100, AssetClass.OTHER, 10),
            m(AssetClass.EQUITY, 100), BigDecimal.ZERO);
        assertThat(plan.toReachTarget()).isNull();
    }
}
