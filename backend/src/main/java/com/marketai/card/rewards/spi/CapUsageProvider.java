package com.marketai.card.rewards.spi;

import java.time.LocalDate;
import java.util.Map;

/**
 * Hook for how many points a card has already earned this month under each capped earn rule, keyed
 * by the rule's cap group (e.g. {@code HDFC_MB_10X}). Without an implementation every cap is assumed
 * untouched this month and the ranking says so, because a capped card is only as good as the headroom
 * it has left.
 */
public interface CapUsageProvider {

    Map<String, Long> pointsUsedThisMonth(Long userId, Long cardId, String programKey, LocalDate on);

    /**
     * Whether this card's month-to-date usage is actually known, as opposed to empty because nothing is
     * recorded for it. When false the ranking keeps its "assumed untouched" caveat.
     */
    default boolean tracked(Long userId, Long cardId, LocalDate on) { return true; }
}
