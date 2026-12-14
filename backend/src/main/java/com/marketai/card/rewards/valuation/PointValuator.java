package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.domain.RedemptionType;
import com.marketai.card.rewards.domain.RedemptionType.Liquidity;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.spi.RedemptionOptionView;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.spi.TransferPartnerView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Turns a number of points into rupees under a chosen valuation mode.
 *
 * <p>The modes answer different questions and are deliberately not blended:
 * <ul>
 *   <li>{@code CASH_FLOOR}: what you are certain to get. Only routes that pay against money you
 *       already owe. If a programme has none, the nearest flexible route is shown and flagged.</li>
 *   <li>{@code BEST_AVAILABLE}: the highest value across all routes, transfers included at an assumed
 *       rupee-per-mile that is always labelled an estimate.</li>
 *   <li>{@code USER_GOAL}: the best route that matches what the user wants (cashback, vouchers,
 *       travel, or one named partner). When the card has no such route it falls back to the cash
 *       floor and says so rather than inventing a route.</li>
 * </ul>
 *
 * <p>Fees and caps are part of the value, not footnotes. A ₹149 + GST fee is nothing on 5,000 points
 * and most of the value of 300, so every quote is computed at a stated redemption size.
 */
public final class PointValuator {

    private PointValuator() {}

    /**
     * @param points            balance (or reference batch) to value
     * @param partnerOverrides  the user's own rupee-per-unit for partners, by partner key; may be null
     * @param topUpToMinimum    true when {@code points} is a reference batch (valuing future earn), so a
     *                          batch below a route's minimum is valued as if topped up to it; false when
     *                          it is a real balance, which is valued as it stands and flagged if too small
     */
    public static PointValuation value(RewardProgramView program, Map<String, TransferPartnerView> partners,
                                       Map<String, BigDecimal> partnerOverrides, long points,
                                       ValuationMode mode, String goal, boolean topUpToMinimum) {
        List<RedemptionQuote> quotes = new ArrayList<>();
        List<String> caveats = new ArrayList<>();
        if (program == null || program.options() == null) {
            return new PointValuation(mode, goal, null, null, null, List.of(),
                List.of("No redemption data is stored for this card."));
        }
        for (RedemptionOptionView o : program.options()) {
            if (o.isTransfer() && isUnvaluedPartner(o, partners, partnerOverrides)) {
                TransferPartnerView p = partners.get(o.partnerKey());
                caveats.add(String.format("%s is left out: no value is set for %s. Enter a rupee value per %s to include it.",
                    o.label(), p == null ? o.partnerKey() : p.partnerName(), p == null ? "unit" : p.unitName()));
                continue;
            }
            RedemptionQuote q = quote(o, points, partners, partnerOverrides, topUpToMinimum);
            if (q != null) quotes.add(q);
            else caveats.add(String.format("%s: the issuer's official pages do not state a rupee value, so it is not counted.",
                o.label()));
        }

        RedemptionQuote cashFloor = pickBest(quotes, q -> q.liquidity() == Liquidity.CASH);
        RedemptionQuote nearestFlexible = cashFloor != null ? null
            : pickBest(quotes, q -> q.liquidity() == Liquidity.FLEXIBLE);
        if (cashFloor == null && nearestFlexible != null) {
            caveats.add("This programme has no route that pays against your bill; the guaranteed floor shown is "
                + nearestFlexible.label() + ", which needs you to buy something.");
            cashFloor = nearestFlexible;
        }
        RedemptionQuote best = pickBest(quotes, q -> true);

        RedemptionQuote chosen;
        switch (mode) {
            case CASH_FLOOR -> chosen = cashFloor;
            case USER_GOAL -> {
                chosen = pickGoal(quotes, goal);
                if (chosen == null) {
                    chosen = cashFloor;
                    caveats.add(String.format("No route for the goal \"%s\" exists on this card; showing its cash value instead.",
                        goal == null || goal.isBlank() ? "(none set)" : goal));
                }
            }
            default -> chosen = best;
        }

        for (RedemptionQuote q : quotes) {
            if (q.usesEstimate() && (q == chosen || q == best)) {
                caveats.add(String.format("%s assumes ₹%s per %s, an estimate (not issuer-stated) you can change.",
                    q.label(), q.assumedInrPerUnit().stripTrailingZeros().toPlainString(), q.unitName()));
                break;
            }
        }
        return new PointValuation(mode, goal, chosen, cashFloor, best, quotes, caveats);
    }

    /** A transfer partner with no stated value and no user override: its route must not be valued. */
    private static boolean isUnvaluedPartner(RedemptionOptionView o, Map<String, TransferPartnerView> partners,
                                             Map<String, BigDecimal> overrides) {
        if (overrides != null && overrides.get(o.partnerKey()) != null) return false;
        TransferPartnerView p = partners.get(o.partnerKey());
        return p != null && !p.valued();
    }

    /** Value of {@code points} through one route; null when the route has no usable rupee value. */
    static RedemptionQuote quote(RedemptionOptionView o, long points, Map<String, TransferPartnerView> partners,
                                 Map<String, BigDecimal> overrides, boolean topUpToMinimum) {
        if (!o.valuable() || points <= 0) return null;

        long partnerUnitsTotal = 0;
        String unitName = null;
        String partnerName = null;
        BigDecimal inrPerUnit = null;
        boolean estimate = false;
        long chunkLimit = Long.MAX_VALUE;
        if (o.maxPointsPerMonth() != null) chunkLimit = Math.min(chunkLimit, o.maxPointsPerMonth());
        if (o.maxBalanceFraction() != null && o.maxBalanceFraction().signum() > 0) {
            chunkLimit = Math.min(chunkLimit,
                BigDecimal.valueOf(points).multiply(o.maxBalanceFraction()).setScale(0, RoundingMode.DOWN).longValue());
        }
        long min = o.minPoints() == null ? 0 : o.minPoints();
        long chunk = Math.min(points, chunkLimit);
        if (chunk <= 0) chunk = points;
        boolean redeemableNow = chunk >= min && chunkLimit > 0;
        long valuedPoints = points;
        if (!redeemableNow && topUpToMinimum && min > 0) {
            // A reference batch below the minimum is valued as if topped up to it, so the fee is
            // spread over a redeemable size instead of an impossible one.
            chunk = Math.max(chunk, min);
            valuedPoints = Math.max(points, min);
            redeemableNow = true;
        }

        int redemptions = (int) Math.max(1, (valuedPoints + chunk - 1) / chunk);

        BigDecimal gross;
        if (o.isTransfer()) {
            TransferPartnerView p = partners.get(o.partnerKey());
            if (p == null) return null;
            partnerName = p.partnerName();
            unitName = p.unitName();
            estimate = p.estimate();
            inrPerUnit = overrides != null && overrides.containsKey(o.partnerKey())
                ? overrides.get(o.partnerKey()) : p.assumedInrPerUnit();
            if (overrides != null && overrides.containsKey(o.partnerKey())) estimate = true;
            BigDecimal unitsPerPoint = o.unitsOut().divide(o.pointsIn(), 8, RoundingMode.HALF_UP);
            BigDecimal perChunkUnits = BigDecimal.valueOf(chunk).multiply(unitsPerPoint).setScale(0, RoundingMode.DOWN);
            long lastChunk = valuedPoints - chunk * (redemptions - 1L);
            BigDecimal lastUnits = BigDecimal.valueOf(Math.max(lastChunk, 0)).multiply(unitsPerPoint)
                .setScale(0, RoundingMode.DOWN);
            BigDecimal totalUnits = perChunkUnits.multiply(BigDecimal.valueOf(redemptions - 1L)).add(lastUnits);
            partnerUnitsTotal = totalUnits.longValue();
            gross = totalUnits.multiply(inrPerUnit);
        } else {
            gross = BigDecimal.valueOf(valuedPoints).multiply(o.valuePerPoint());
        }

        BigDecimal feeOne = o.feeFlat() == null ? BigDecimal.ZERO
            : o.feeFlat().multiply(BigDecimal.ONE.add(o.feeGstRate() == null ? BigDecimal.ZERO : o.feeGstRate()));
        BigDecimal fee = feeOne.multiply(BigDecimal.valueOf(redemptions));
        BigDecimal net = gross.subtract(fee).max(BigDecimal.ZERO);
        BigDecimal netPerPoint = net.divide(BigDecimal.valueOf(valuedPoints), 6, RoundingMode.HALF_UP);

        return new RedemptionQuote(o.optionKey(), o.label(), o.type(), o.type().liquidity(), o.partnerKey(),
            partnerName, valuedPoints, partnerUnitsTotal, unitName, inrPerUnit, o.pointsIn(), o.unitsOut(),
            gross.setScale(2, RoundingMode.HALF_UP), fee.setScale(2, RoundingMode.HALF_UP),
            net.setScale(2, RoundingMode.HALF_UP), netPerPoint, redemptions, estimate, redeemableNow,
            o.status(), o.sourceUrl(), o.notes());
    }

    private static RedemptionQuote pickBest(List<RedemptionQuote> quotes,
                                            java.util.function.Predicate<RedemptionQuote> filter) {
        return quotes.stream().filter(filter)
            .max(Comparator.comparing(RedemptionQuote::netPerPoint)
                // On equal value prefer the route backed by an official source and not resting on an estimate.
                .thenComparing(q -> !q.usesEstimate())
                .thenComparing(q -> q.status() == RewardDataStatus.VERIFIED))
            .orElse(null);
    }

    private static RedemptionQuote pickGoal(List<RedemptionQuote> quotes, String goal) {
        if (goal == null || goal.isBlank()) return null;
        String g = goal.trim().toUpperCase(Locale.ROOT);
        if (g.startsWith("PARTNER:")) {
            String key = g.substring("PARTNER:".length()).trim();
            return pickBest(quotes, q -> q.partnerKey() != null && q.partnerKey().equalsIgnoreCase(key));
        }
        return switch (g) {
            case "CASHBACK", "CASH" -> pickBest(quotes, q -> q.liquidity() == Liquidity.CASH);
            case "VOUCHERS" -> pickBest(quotes, q -> q.liquidity() == Liquidity.FLEXIBLE || q.liquidity() == Liquidity.CASH);
            case "TRAVEL" -> pickBest(quotes, q -> q.liquidity() == Liquidity.TRAVEL);
            case "AIRLINE", "MILES" -> pickBest(quotes, q -> q.type() == RedemptionType.TRANSFER_AIRLINE);
            case "HOTEL" -> pickBest(quotes, q -> q.type() == RedemptionType.TRANSFER_HOTEL);
            default -> null;
        };
    }
}
