package com.marketai.rebalancing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Drift from a target asset mix and what it would take to close it. Pure arithmetic on values the
 * caller measured and targets the user set; it never invents either.
 *
 * <p>A class is out of band when it is further from its target than the 5/25 rule allows: 5
 * percentage points, or 25% of the target, whichever is smaller — so a 60% target tolerates 55–65%
 * and a 10% target 7.5–12.5%. New money is the first remedy: it can close underweights without a
 * sale, so without tax or exit load.
 */
public final class AllocationPlanner {

    public enum AssetClass { EQUITY, DEBT, GOLD, CASH, OTHER }

    static final BigDecimal ABSOLUTE_BAND_PTS = new BigDecimal("5");
    static final BigDecimal RELATIVE_BAND = new BigDecimal("0.25");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /**
     * @param driftPts actual minus target, in percentage points
     * @param gap      rupees to add (positive) or remove (negative) to sit exactly on target
     */
    public record Drift(AssetClass assetClass, BigDecimal value, BigDecimal actualPct, BigDecimal targetPct,
                        BigDecimal bandPts, BigDecimal driftPts, boolean outOfBand, BigDecimal gap) {}

    /**
     * @param split         rupees of the new money per class
     * @param after         the mix once it is invested
     * @param toReachTarget new money that would put every class on target with no sale; null when a
     *                      class held above a 0% target makes that impossible
     */
    public record NewMoneyPlan(BigDecimal amount, Map<AssetClass, BigDecimal> split, List<Drift> after,
                               BigDecimal toReachTarget) {}

    public static BigDecimal band(BigDecimal targetPct) {
        return ABSOLUTE_BAND_PTS.min(targetPct.multiply(RELATIVE_BAND)).setScale(2, RoundingMode.HALF_UP);
    }

    public static List<Drift> drift(Map<AssetClass, BigDecimal> values, Map<AssetClass, BigDecimal> targets) {
        BigDecimal total = total(values);
        List<Drift> out = new ArrayList<>();
        for (AssetClass c : AssetClass.values()) {
            BigDecimal v = values.getOrDefault(c, BigDecimal.ZERO);
            BigDecimal t = targets.getOrDefault(c, BigDecimal.ZERO);
            if (v.signum() == 0 && t.signum() == 0) continue;
            BigDecimal actual = total.signum() > 0 ? v.multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            BigDecimal d = actual.subtract(t);
            BigDecimal band = band(t);
            BigDecimal gap = total.multiply(t).divide(HUNDRED, 2, RoundingMode.HALF_UP).subtract(v);
            out.add(new Drift(c, v.setScale(2, RoundingMode.HALF_UP), actual, t.setScale(2, RoundingMode.HALF_UP), band,
                d.setScale(2, RoundingMode.HALF_UP), d.abs().compareTo(band) > 0, gap));
        }
        return out;
    }

    /**
     * Splits {@code newMoney} across underweight classes: each gets what it needs to reach its target
     * at the new total; if that is more than there is, the money goes in proportion to those needs.
     * Anything left over follows the target mix.
     */
    public static NewMoneyPlan allocate(Map<AssetClass, BigDecimal> values, Map<AssetClass, BigDecimal> targets,
                                        BigDecimal newMoney) {
        BigDecimal amount = newMoney == null ? BigDecimal.ZERO : newMoney.max(BigDecimal.ZERO);
        BigDecimal newTotal = total(values).add(amount);
        Map<AssetClass, BigDecimal> need = new EnumMap<>(AssetClass.class);
        BigDecimal needSum = BigDecimal.ZERO;
        for (AssetClass c : AssetClass.values()) {
            BigDecimal t = targets.getOrDefault(c, BigDecimal.ZERO);
            BigDecimal n = newTotal.multiply(t).divide(HUNDRED, 2, RoundingMode.HALF_UP)
                .subtract(values.getOrDefault(c, BigDecimal.ZERO)).max(BigDecimal.ZERO);
            if (n.signum() > 0) { need.put(c, n); needSum = needSum.add(n); }
        }
        Map<AssetClass, BigDecimal> split = new EnumMap<>(AssetClass.class);
        if (amount.signum() > 0 && needSum.signum() > 0) {
            if (needSum.compareTo(amount) >= 0) {
                for (var e : need.entrySet()) {
                    split.put(e.getKey(), amount.multiply(e.getValue()).divide(needSum, 2, RoundingMode.HALF_UP));
                }
            } else {
                BigDecimal rest = amount.subtract(needSum);
                for (AssetClass c : AssetClass.values()) {
                    BigDecimal t = targets.getOrDefault(c, BigDecimal.ZERO);
                    BigDecimal s = need.getOrDefault(c, BigDecimal.ZERO).add(rest.multiply(t).divide(HUNDRED, 2, RoundingMode.HALF_UP));
                    if (s.signum() > 0) split.put(c, s);
                }
            }
        } else if (amount.signum() > 0) {
            for (AssetClass c : AssetClass.values()) {
                BigDecimal t = targets.getOrDefault(c, BigDecimal.ZERO);
                if (t.signum() > 0) split.put(c, amount.multiply(t).divide(HUNDRED, 2, RoundingMode.HALF_UP));
            }
        }
        Map<AssetClass, BigDecimal> after = new EnumMap<>(AssetClass.class);
        for (AssetClass c : AssetClass.values()) {
            BigDecimal v = values.getOrDefault(c, BigDecimal.ZERO).add(split.getOrDefault(c, BigDecimal.ZERO));
            if (v.signum() != 0) after.put(c, v);
        }
        return new NewMoneyPlan(amount.setScale(2, RoundingMode.HALF_UP), split, drift(after, targets), toReachTarget(values, targets));
    }

    /** The smallest new money that lands every class on target without selling anything. */
    static BigDecimal toReachTarget(Map<AssetClass, BigDecimal> values, Map<AssetClass, BigDecimal> targets) {
        BigDecimal needed = total(values);
        for (AssetClass c : AssetClass.values()) {
            BigDecimal v = values.getOrDefault(c, BigDecimal.ZERO);
            BigDecimal t = targets.getOrDefault(c, BigDecimal.ZERO);
            if (v.signum() <= 0) continue;
            if (t.signum() <= 0) return null;
            needed = needed.max(v.multiply(HUNDRED).divide(t, 2, RoundingMode.UP));
        }
        return needed.subtract(total(values)).max(BigDecimal.ZERO).setScale(0, RoundingMode.UP);
    }

    static BigDecimal total(Map<AssetClass, BigDecimal> values) {
        return values.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private AllocationPlanner() {}
}
