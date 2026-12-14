package com.marketai.card.rewards.spi;

import com.marketai.card.rewards.domain.MilestoneKind;
import com.marketai.card.rewards.domain.RewardDataStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Hook for spend-milestone progress (welcome offers, quarterly vouchers, fee waivers, access gates).
 * Ranking adds a milestone's value to a card only when the milestone is verified, applies to the card,
 * and this one spend is what would reach the threshold; everything else is shown, labelled, but not
 * counted.
 */
public interface MilestoneProgressProvider {

    List<MilestoneProgress> progressFor(Long userId, Long cardId, String programKey, LocalDate on, boolean variantAssumed);

    /**
     * Progress on one milestone for one card.
     *
     * @param eligibleSpend    net spend counted toward the threshold in the current window (or the closed
     *                         window a welcome offer was measured over)
     * @param spendRemaining   rupees still needed; zero once met, null when no progress can be stated
     * @param progressPct      0..100
     * @param rewardInr        rupee value stated by the issuer (fixed vouchers, fee waivers); null for
     *                         points rewards, which callers value through the programme, and for
     *                         privileges with no stated value
     * @param unlockedNow      for an access gate: the previous window met the threshold, so the
     *                         privilege is available now
     * @param previousSpend    for an access gate: spend counted in the previous window
     * @param dataThrough      the date of the latest transaction counted, null when none
     */
    record MilestoneProgress(String milestoneKey, String name, MilestoneKind kind, MilestoneStatus status,
                             Applicability applicability, RewardDataStatus verification,
                             BigDecimal thresholdInr, BigDecimal eligibleSpend, BigDecimal spendRemaining,
                             BigDecimal progressPct, LocalDate windowStart, LocalDate windowEnd, Long daysLeft,
                             BigDecimal rewardInr, Long rewardPoints, boolean rewardIsCash, String rewardLabel,
                             boolean unlockedNow, BigDecimal previousSpend, LocalDate dataThrough,
                             List<String> exclusions, List<String> notes, String sourceUrl,
                             LocalDate lastVerifiedAt,
                             /** Which spend categories and keywords do not count, for matching a prospective spend. */
                             List<String> excludedCategories, List<String> excludedKeywords) {

        /** Whether progress can be stated at all. */
        public boolean hasProgress() {
            return status == MilestoneStatus.IN_PROGRESS || status == MilestoneStatus.ACHIEVED
                || status == MilestoneStatus.MISSED;
        }
    }
}
