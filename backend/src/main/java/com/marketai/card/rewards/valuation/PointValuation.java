package com.marketai.card.rewards.valuation;

import com.marketai.card.rewards.domain.ValuationMode;

import java.util.List;

/**
 * A balance valued under one mode. {@code cashFloor} and {@code best} are always filled in when the
 * programme has any route that qualifies, so the caller can show the guaranteed figure next to the
 * optimistic one whatever mode picked {@code chosen}.
 */
public record PointValuation(ValuationMode mode, String goal, RedemptionQuote chosen, RedemptionQuote cashFloor,
                             RedemptionQuote best, List<RedemptionQuote> all, List<String> caveats) {
}
