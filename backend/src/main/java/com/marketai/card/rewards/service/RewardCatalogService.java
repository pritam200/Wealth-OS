package com.marketai.card.rewards.service;

import com.marketai.card.rewards.spi.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Merges every {@link RedemptionOptionProvider} into one view. Providers are applied in order, so a
 * later one overrides an earlier one at the level of a single option or earn rule (matched by key),
 * while keys it does not mention are kept. A refresh pipeline can therefore correct one redemption
 * rate without having to restate the programme.
 */
@Service
@RequiredArgsConstructor
public class RewardCatalogService {

    private final List<RedemptionOptionProvider> providers;

    public RewardCatalog load() {
        Map<String, RewardProgramView> programs = new LinkedHashMap<>();
        Map<String, TransferPartnerView> partners = new LinkedHashMap<>();
        for (RedemptionOptionProvider provider : providers) {
            for (RewardProgramView incoming : provider.programs()) {
                RewardProgramView existing = programs.get(incoming.programKey());
                programs.put(incoming.programKey(), existing == null ? incoming : merge(existing, incoming));
            }
            for (TransferPartnerView p : provider.partners()) partners.put(p.partnerKey(), p);
        }
        return new RewardCatalog(programs, partners);
    }

    static RewardProgramView merge(RewardProgramView base, RewardProgramView over) {
        Map<String, RedemptionOptionView> options = new LinkedHashMap<>();
        base.options().forEach(o -> options.put(o.optionKey(), o));
        over.options().forEach(o -> options.put(o.optionKey(), o));
        Map<String, EarnRuleView> rules = new LinkedHashMap<>();
        base.earnRules().forEach(r -> rules.put(r.ruleKey(), r));
        over.earnRules().forEach(r -> rules.put(r.ruleKey(), r));
        Map<String, MilestoneView> milestones = new LinkedHashMap<>();
        base.milestones().forEach(m -> milestones.put(m.milestoneKey(), m));
        over.milestones().forEach(m -> milestones.put(m.milestoneKey(), m));
        return new RewardProgramView(over.programKey(), over.programName(), over.currencyName(), over.issuer(),
            over.issuerKeywords(), over.nameKeywords(), over.excludeKeywords(), over.variantGroup(),
            over.groupDefault(), over.cashbackLike(), over.expiryMonths(), over.status(), over.sourceUrl(),
            over.lastVerifiedAt(), over.notes(), List.copyOf(options.values()), List.copyOf(rules.values()), List.copyOf(milestones.values()));
    }
}
