package com.marketai.rebalancing.dto;

import com.marketai.rebalancing.service.AllocationPlanner;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The user's target mix, how far the current mix has drifted from it, and how to close the gap —
 * new money first, sales (with their tax) only as the alternative.
 *
 * @param measuredTotal    value of the assets whose class is known; percentages are of this
 * @param unclassified     funds whose asset class cannot be told, left out of the mix
 * @param sellAlternatives sales that would close out-of-band overweights, lowest tax per rupee first
 */
public record AllocationPlanResponse(
    boolean targetsSet,
    Map<AllocationPlanner.AssetClass, BigDecimal> targets,
    BigDecimal measuredTotal,
    List<AllocationPlanner.Drift> drift,
    List<Unclassified> unclassified,
    AllocationPlanner.NewMoneyPlan newMoney,
    List<TrimSuggestionDto> sellAlternatives,
    List<String> notes) {

    public record Unclassified(String name, BigDecimal value, String reason) {}
}
