package com.marketai.card.rewards.spi;

import com.marketai.card.rewards.domain.RewardDataStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * Everything the valuation needs to know about one reward programme. This is the unit a
 * {@link RedemptionOptionProvider} supplies.
 */
public record RewardProgramView(String programKey, String programName, String currencyName, String issuer,
                                String issuerKeywords, String nameKeywords, String excludeKeywords,
                                String variantGroup, boolean groupDefault, boolean cashbackLike,
                                Integer expiryMonths, RewardDataStatus status, String sourceUrl,
                                LocalDate lastVerifiedAt, String notes,
                                List<RedemptionOptionView> options, List<EarnRuleView> earnRules,
                                List<MilestoneView> milestones) {

    public List<MilestoneView> milestones() { return milestones == null ? List.of() : milestones; }

    public boolean hasEarnRules() { return earnRules != null && !earnRules.isEmpty(); }
}
