package com.marketai.card.rewards.valuation;

import java.math.BigDecimal;
import java.util.List;

/**
 * Points a spend earns, and why.
 *
 * @param basePoints        what the spend would earn with no accelerated rule or cap (context for "5X")
 * @param surchargeInr      issuer fee on this kind of spend including GST, in rupees
 * @param capReached        the cap clipped the points
 * @param capRemainingAfter allowance left in the cap group after this spend, null when uncapped
 * @param unverified        rule labels used that are not backed by an official source
 */
public record EarnResult(long points, long basePoints, String ruleKey, String ruleLabel,
                         boolean excluded, String exclusionReason, boolean capReached,
                         Long capRemainingAfter, BigDecimal surchargeInr,
                         List<String> unverified, List<String> notes) {

    public static EarnResult none(String reason) {
        return new EarnResult(0, 0, null, null, false, null, false, null, BigDecimal.ZERO,
            List.of(), List.of(reason));
    }
}
