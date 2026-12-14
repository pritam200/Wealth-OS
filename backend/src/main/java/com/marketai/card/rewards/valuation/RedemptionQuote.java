package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.domain.RedemptionType;
import com.marketai.card.rewards.domain.RewardDataStatus;

import java.math.BigDecimal;

/**
 * What redeeming a balance through one route yields.
 *
 * @param redeemedPoints   points that go through this route (the whole balance, spread over
 *                         {@code redemptions} requests when a monthly cap forces it)
 * @param partnerUnits     miles / hotel points received, for a transfer
 * @param gross            rupee value before fees
 * @param fee              redemption fees including GST across all requests
 * @param net              gross minus fee, never below zero
 * @param netPerPoint      net divided by redeemedPoints: the figure rankings use
 * @param usesEstimate     the value rests on an assumed rupee-per-mile rather than an issuer-stated rate
 * @param redeemableNow    false when the balance is below the route's minimum
 */
public record RedemptionQuote(String optionKey, String label, RedemptionType type,
                              RedemptionType.Liquidity liquidity, String partnerKey, String partnerName,
                              long redeemedPoints, long partnerUnits, String unitName, BigDecimal assumedInrPerUnit,
                              BigDecimal ratioPointsIn, BigDecimal ratioUnitsOut,
                              BigDecimal gross, BigDecimal fee, BigDecimal net, BigDecimal netPerPoint,
                              int redemptions, boolean usesEstimate, boolean redeemableNow,
                              RewardDataStatus status, String sourceUrl, String note) {
}
