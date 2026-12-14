package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;
import com.marketai.card.rewards.repo.*;
import com.marketai.card.rewards.spi.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/** Serves the programmes stored in {@code reward_*} tables: the seeded rows plus anything written through {@link RewardDataUpsertService}. */
@Component
@Order(0)
@RequiredArgsConstructor
public class DbRedemptionOptionProvider implements RedemptionOptionProvider {

    private final RewardProgramRepository programs;
    private final RewardRedemptionOptionRepository options;
    private final RewardEarnRuleRepository rules;
    private final RewardTransferPartnerRepository partners;
    private final RewardMilestoneRepository milestones;

    @Override
    public String sourceName() { return "database"; }

    @Override
    public Collection<RewardProgramView> programs() {
        Map<String, List<RedemptionOptionView>> optionsByProgram = options.findByActiveTrue().stream()
            .collect(Collectors.groupingBy(RewardRedemptionOption::getProgramKey,
                Collectors.mapping(DbRedemptionOptionProvider::toView, Collectors.toList())));
        Map<String, List<EarnRuleView>> rulesByProgram = rules.findByActiveTrue().stream()
            .collect(Collectors.groupingBy(RewardEarnRule::getProgramKey,
                Collectors.mapping(DbRedemptionOptionProvider::toView, Collectors.toList())));
        Map<String, List<MilestoneView>> milestonesByProgram = milestones.findByActiveTrue().stream()
            .collect(Collectors.groupingBy(RewardMilestone::getProgramKey,
                Collectors.mapping(DbRedemptionOptionProvider::toView, Collectors.toList())));
        return programs.findByActiveTrueOrderByProgramKey().stream().map(p -> new RewardProgramView(
            p.getProgramKey(), p.getProgramName(), p.getCurrencyName(), p.getIssuer(), p.getIssuerKeywords(),
            p.getNameKeywords(), p.getExcludeKeywords(), p.getVariantGroup(), p.isGroupDefault(), p.isCashbackLike(),
            p.getExpiryMonths(), p.getVerificationStatus(), p.getSourceUrl(), p.getLastVerifiedAt(), p.getNotes(),
            optionsByProgram.getOrDefault(p.getProgramKey(), List.of()),
            rulesByProgram.getOrDefault(p.getProgramKey(), List.of()),
            milestonesByProgram.getOrDefault(p.getProgramKey(), List.of()))).toList();
    }

    @Override
    public Collection<TransferPartnerView> partners() {
        return partners.findAll().stream().map(p -> new TransferPartnerView(p.getPartnerKey(), p.getPartnerName(),
            p.getKind(), p.getUnitName(), p.getAssumedInrPerUnit(), p.isEstimate(), p.getValuationBasis(),
            p.getSourceUrl(), p.getLastReviewedAt(), p.isPlaceholder())).toList();
    }

    static RedemptionOptionView toView(RewardRedemptionOption o) {
        return new RedemptionOptionView(o.getOptionKey(), o.getLabel(), o.getOptionType(), o.getPartnerKey(),
            o.getPointsIn(), o.getUnitsOut(), o.getValuePerPoint(), o.getMinPoints(), o.getMaxPointsPerMonth(),
            o.getMaxBalanceFraction(), o.getFeeFlat(), o.getFeeGstRate(), o.getVerificationStatus(), o.getSourceUrl(),
            o.getLastVerifiedAt(), o.getNotes());
    }

    static MilestoneView toView(RewardMilestone m) {
        return new MilestoneView(m.getMilestoneKey(), m.getName(), m.getKind(), m.getWindowKind(), m.getWindowDays(),
            m.getWindowAnchorDay(), m.getThresholdInr(), m.getRewardBasis(), m.getRewardInr(), m.getRewardPoints(),
            m.isRewardIsCash(), m.getRewardLabel(), m.getExcludedCategories(), m.getExcludedMccs(),
            m.getExcludedKeywords(), m.isCountsEmi(), m.isCountsCash(), m.getAppliesKeywords(), m.getAppliesNote(),
            m.getEffectiveFrom(), m.getEffectiveTo(), m.getVerificationStatus(), m.getSourceUrl(),
            m.getLastVerifiedAt(), m.getNotes());
    }

    static EarnRuleView toView(RewardEarnRule r) {
        return new EarnRuleView(r.getRuleKey(), r.getLabel(), r.getRuleKind(), r.getCategory(), r.getMerchantKeywords(),
            r.getMccRanges(), r.getChannel(), r.getDayType(), r.getPointsPerBlock(), r.getBlockAmount(),
            r.getMinTxnAmount(), r.getMonthlyCapPoints(), r.getCapGroup(), r.getCapMode(), r.getAnnualSpendFrom(),
            r.getAnnualSpendTo(), r.getSurchargePct(), r.getPriority(), r.getEffectiveFrom(), r.getEffectiveTo(),
            r.getVerificationStatus(), r.getSourceUrl(), r.getNotes());
    }
}
