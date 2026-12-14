package com.marketai.card.rewards.spi;

import com.marketai.card.rewards.domain.MilestoneKind;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.WindowKind;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Read model of one milestone definition; see {@link com.marketai.card.rewards.domain.RewardMilestone}. */
public record MilestoneView(String milestoneKey, String name, MilestoneKind kind, WindowKind windowKind,
                            Integer windowDays, Integer windowAnchorDay, BigDecimal thresholdInr,
                            String rewardBasis, BigDecimal rewardInr, Long rewardPoints, boolean rewardIsCash,
                            String rewardLabel, String excludedCategories, String excludedMccs,
                            String excludedKeywords, boolean countsEmi, boolean countsCash,
                            String appliesKeywords, String appliesNote, LocalDate effectiveFrom,
                            LocalDate effectiveTo, RewardDataStatus status, String sourceUrl,
                            LocalDate lastVerifiedAt, String notes) {

    public boolean effectiveOn(LocalDate date) {
        if (effectiveFrom != null && date.isBefore(effectiveFrom)) return false;
        return effectiveTo == null || !date.isAfter(effectiveTo);
    }

    public List<String> categoryList() { return split(excludedCategories); }

    public List<String> keywordList() { return split(excludedKeywords); }

    public List<String> appliesList() { return split(appliesKeywords); }

    private static List<String> split(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return Arrays.stream(csv.split(",")).map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).toList();
    }
}
