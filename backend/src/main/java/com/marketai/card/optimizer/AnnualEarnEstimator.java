package com.marketai.card.optimizer;

import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.service.BestCardService;
import com.marketai.card.rewards.spi.EarnRuleView;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.spi.TransferPartnerView;
import com.marketai.card.rewards.valuation.EarnCalculator;
import com.marketai.card.rewards.valuation.EarnResult;
import com.marketai.card.rewards.valuation.PointValuation;
import com.marketai.card.rewards.valuation.PointValuator;
import com.marketai.card.rewards.valuation.SpendContext;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * A year of a user's spend run through one programme's issuer earn table, the same rules the
 * per-purchase ranking uses, so keep/cancel verdicts and "which card for this purchase" cannot
 * disagree about what a card earns.
 *
 * <p>Each category's annual spend is treated as twelve equal monthly purchases, all sharing the
 * month's cap headroom. Points are valued at the cash floor, the figure that does not depend on a
 * trip or a transfer, because a keep/cancel verdict should not rest on an optimistic redemption.
 */
public final class AnnualEarnEstimator {

    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);

    private AnnualEarnEstimator() {}

    /** {@code value} is null when the programme has no cash-floor route, so the points cannot be priced. */
    public record Estimate(long annualPoints, BigDecimal value, BigDecimal surcharge, List<String> notes) {}

    public static Estimate estimate(RewardProgramView program, Map<String, TransferPartnerView> partners,
                                    List<SpendAggregator.CategorySpend> spend, LocalDate on) {
        Map<String, EarnRuleView> byKey = new HashMap<>();
        for (EarnRuleView r : program.earnRules()) byKey.put(r.ruleKey(), r);

        BigDecimal annualSpend = BigDecimal.ZERO;
        for (SpendAggregator.CategorySpend cs : spend) annualSpend = annualSpend.add(nz(cs.getProjectedAnnual()));

        Map<String, Long> capUsed = new HashMap<>();
        long monthlyPoints = 0;
        BigDecimal monthlySurcharge = BigDecimal.ZERO;
        boolean capped = false;
        for (SpendAggregator.CategorySpend cs : spend) {
            BigDecimal monthly = nz(cs.getProjectedAnnual()).divide(MONTHS, 2, RoundingMode.HALF_UP);
            if (monthly.signum() <= 0) continue;
            EarnResult earn = EarnCalculator.compute(program.earnRules(),
                new SpendContext(monthly, cs.getCategory(), null, null, null, on, annualSpend), capUsed);
            monthlyPoints += earn.points();
            monthlySurcharge = monthlySurcharge.add(earn.surchargeInr() == null ? BigDecimal.ZERO : earn.surchargeInr());
            capped |= earn.capReached();
            EarnRuleView rule = earn.ruleKey() == null ? null : byKey.get(earn.ruleKey());
            if (rule != null && rule.monthlyCapPoints() != null) {
                capUsed.merge(rule.effectiveCapGroup(), earn.points(), Long::sum);
            }
        }

        long annualPoints = monthlyPoints * 12;
        List<String> notes = new ArrayList<>();
        notes.add("Earned from " + program.programName() + "'s earn table, treating each category's spend as one purchase a month.");
        if (capped) notes.add("A monthly cap clips part of this spend's points.");

        PointValuation valuation = PointValuator.value(program, partners, null,
            Math.max(BestCardService.REFERENCE_BATCH, annualPoints), ValuationMode.CASH_FLOOR, null, true);
        BigDecimal value = null;
        if (valuation.cashFloor() != null) {
            value = valuation.cashFloor().netPerPoint().multiply(BigDecimal.valueOf(annualPoints))
                .setScale(2, RoundingMode.HALF_UP);
        } else if (annualPoints > 0) {
            notes.add("This programme has no cash redemption route stored, so its points are not priced.");
        }
        return new Estimate(annualPoints, value, monthlySurcharge.multiply(MONTHS).setScale(2, RoundingMode.HALF_UP), notes);
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
