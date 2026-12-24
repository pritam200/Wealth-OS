package com.marketai.card.counter;

import com.marketai.card.route.CardNetwork;
import com.marketai.card.route.PaymentRoute;
import com.marketai.card.route.RouteEligibility;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Values a card for one specific purchase, at the margin rather than on average.
 *
 * <p>The research conclusion this implements: the right answer to "which card for this ₹X?" is
 *
 * <pre>
 *   argmax of  (capped category rate)
 *            + Δ(probability-weighted milestone value)
 *            + Δ(fee-waiver value)
 *            − surcharge
 * </pre>
 *
 * <p>The consequence is counter-intuitive and is the point: in December, a card whose reward
 * caps are exhausted but which is ₹40,000 short of a ₹2,00,000 fee waiver is the correct
 * recommendation <b>at a 0% reward rate</b>, because spending on it is worth the whole annual
 * fee. No static rate table can express that, which is why every competitor that ranks on rate
 * gets this case wrong.
 */
@Component
public class MarginalValueEngine {

    public record Valuation(boolean eligible, String ineligibleReason,
                            BigDecimal rewardValue, BigDecimal milestoneValue,
                            BigDecimal feeWaiverValue, BigDecimal surcharge,
                            BigDecimal total, String explanation) {

        public static Valuation ineligible(String reason) {
            return new Valuation(false, reason, null, null, null, null, BigDecimal.ZERO, reason);
        }
    }

    /**
     * @param acceleratedRate rate within the category cap, as a fraction
     * @param baseRate        rate once the cap is exhausted
     * @param rewardCap       the category counter, null when uncapped
     * @param feeWaiver       progress toward the annual-fee waiver, null when not applicable
     * @param annualFee       the fee that waiver would avoid
     */
    public Valuation value(CardNetwork network, PaymentRoute route, String mcc, String txnType,
                           BigDecimal spend,
                           BigDecimal acceleratedRate, BigDecimal baseRate,
                           UtilizationCounter rewardCap,
                           UtilizationCounter feeWaiver, BigDecimal annualFee,
                           BigDecimal surchargeRate) {

        RouteEligibility.Verdict verdict =
            RouteEligibility.check(network, route, mcc, txnType, spend);
        if (!verdict.eligible()) return Valuation.ineligible(verdict.reason());

        BigDecimal accelerated = rewardCap == null ? spend : rewardCap.acceleratedPortion(spend);
        BigDecimal atBaseRate = spend.subtract(accelerated);

        BigDecimal rewardValue = accelerated.multiply(nz(acceleratedRate))
            .add(atBaseRate.multiply(nz(baseRate)))
            .setScale(2, RoundingMode.HALF_UP);

        // Fee-waiver value: only the portion of this spend that actually closes the remaining
        // gap is worth anything, and it is worth the whole fee it avoids.
        BigDecimal feeWaiverValue = BigDecimal.ZERO;
        if (feeWaiver != null && annualFee != null && feeWaiver.remaining() != null) {
            BigDecimal gap = feeWaiver.remaining();
            if (gap.signum() > 0) {
                BigDecimal closes = spend.min(gap);
                feeWaiverValue = annualFee.multiply(closes)
                    .divide(gap, 2, RoundingMode.HALF_UP);
            }
        }

        BigDecimal surcharge = spend.multiply(nz(surchargeRate)).setScale(2, RoundingMode.HALF_UP);
        String pastCap = atBaseRate.signum() > 0
            ? " (₹" + atBaseRate.toPlainString() + " of this spend is past the cap and earns the base rate)"
            : "";
        return compose(rewardValue, BigDecimal.ZERO, feeWaiverValue, surcharge, pastCap);
    }

    /**
     * The same gate and sum for callers that already priced each term, such as best-card ranking
     * from issuer earn tables. Milestone value here already includes any fee waiver this purchase
     * completes, so {@code feeWaiverValue} is only for waivers valued separately.
     */
    public Valuation combine(CardNetwork network, PaymentRoute route, String mcc, String txnType,
                             BigDecimal spend, BigDecimal rewardValue, BigDecimal milestoneValue,
                             BigDecimal feeWaiverValue, BigDecimal surcharge) {
        RouteEligibility.Verdict verdict = RouteEligibility.check(network, route, mcc, txnType, spend);
        if (!verdict.eligible()) return Valuation.ineligible(verdict.reason());
        return compose(scale(rewardValue), scale(milestoneValue), scale(feeWaiverValue), scale(surcharge), "");
    }

    private static Valuation compose(BigDecimal rewardValue, BigDecimal milestoneValue, BigDecimal feeWaiverValue,
                                     BigDecimal surcharge, String rewardNote) {
        BigDecimal total = rewardValue.add(milestoneValue).add(feeWaiverValue).subtract(surcharge);
        StringBuilder why = new StringBuilder();
        why.append("₹").append(rewardValue.toPlainString()).append(" in rewards").append(rewardNote);
        if (milestoneValue.signum() > 0) {
            why.append("; ₹").append(milestoneValue.toPlainString()).append(" from a milestone this purchase completes");
        }
        if (feeWaiverValue.signum() > 0) {
            why.append("; ₹").append(feeWaiverValue.toPlainString())
               .append(" of annual-fee waiver progress");
        }
        if (surcharge.signum() > 0) {
            why.append("; less ₹").append(surcharge.toPlainString()).append(" surcharge");
        }
        return new Valuation(true, null, rewardValue, milestoneValue, feeWaiverValue,
            surcharge, total.setScale(2, RoundingMode.HALF_UP), why.toString());
    }

    private static BigDecimal scale(BigDecimal v) { return nz(v).setScale(2, RoundingMode.HALF_UP); }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
