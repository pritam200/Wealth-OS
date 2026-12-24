package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;
import com.marketai.card.rewards.repo.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads {@link RewardSeedData} on start-up. Idempotent: a missing row is inserted; a row still owned
 * by the seed ({@code data_source = SEED}) is refreshed when the bundled revision is newer; a row a
 * person or the refresh pipeline has written is never touched.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RewardDataSeeder implements ApplicationRunner {

    private final RewardProgramRepository programs;
    private final RewardRedemptionOptionRepository options;
    private final RewardEarnRuleRepository rules;
    private final RewardTransferPartnerRepository partners;
    private final RewardMilestoneRepository milestones;
    private final ActionPerkRepository perks;
    private final FrictionChargeRepository charges;

    @Override
    public void run(ApplicationArguments args) {
        try {
            seed();
        } catch (RuntimeException e) {
            // Reference data must never stop the application booting; the valuation degrades to catalog rates.
            log.warn("Reward data seeding failed: {}", e.getMessage());
        }
    }

    @Transactional
    public void seed() {
        RewardSeedData.Bundle bundle = RewardSeedData.build();
        int changed = 0;
        for (RewardProgram p : bundle.programs()) {
            changed += upsert(programs.findByProgramKey(p.getProgramKey()).orElse(null), p, programs);
        }
        for (RewardRedemptionOption o : bundle.options()) {
            changed += upsert(options.findByProgramKeyAndOptionKey(o.getProgramKey(), o.getOptionKey()).orElse(null), o, options);
        }
        for (RewardEarnRule r : bundle.rules()) {
            changed += upsert(rules.findByProgramKeyAndRuleKey(r.getProgramKey(), r.getRuleKey()).orElse(null), r, rules);
        }
        for (RewardTransferPartner t : bundle.partners()) {
            changed += upsert(partners.findByPartnerKey(t.getPartnerKey()).orElse(null), t, partners);
        }
        for (RewardMilestone m : bundle.milestones()) {
            changed += upsert(milestones.findByProgramKeyAndMilestoneKey(m.getProgramKey(), m.getMilestoneKey()).orElse(null), m, milestones);
        }
        for (ActionPerk a : CardTermsSeedData.perks()) {
            changed += upsert(perks.findByProgramKeyAndPerkKey(a.getProgramKey(), a.getPerkKey()).orElse(null), a, perks);
        }
        for (FrictionCharge c : CardTermsSeedData.charges()) {
            changed += upsert(charges.findByProgramKeyAndChargeKey(c.getProgramKey(), c.getChargeKey()).orElse(null), c, charges);
        }
        if (changed > 0) log.info("Reward valuation seed r{} applied: {} rows inserted or refreshed", RewardSeedData.REVISION, changed);
    }

    private <T> int upsert(T existing, T seed, org.springframework.data.jpa.repository.JpaRepository<T, Long> repo) {
        if (existing == null) {
            repo.save(seed);
            return 1;
        }
        if (!"SEED".equals(dataSource(existing)) || revision(existing) >= RewardSeedData.REVISION) return 0;
        BeanUtils.copyProperties(seed, existing, "id");
        repo.save(existing);
        return 1;
    }

    private static String dataSource(Object o) {
        if (o instanceof RewardProgram p) return p.getDataSource();
        if (o instanceof RewardRedemptionOption p) return p.getDataSource();
        if (o instanceof RewardEarnRule p) return p.getDataSource();
        if (o instanceof RewardMilestone p) return p.getDataSource();
        if (o instanceof ActionPerk p) return p.getDataSource();
        if (o instanceof FrictionCharge p) return p.getDataSource();
        return ((RewardTransferPartner) o).getDataSource();
    }

    private static int revision(Object o) {
        if (o instanceof RewardProgram p) return p.getSeedRevision();
        if (o instanceof RewardRedemptionOption p) return p.getSeedRevision();
        if (o instanceof RewardEarnRule p) return p.getSeedRevision();
        if (o instanceof RewardMilestone p) return p.getSeedRevision();
        if (o instanceof ActionPerk p) return p.getSeedRevision();
        if (o instanceof FrictionCharge p) return p.getSeedRevision();
        return ((RewardTransferPartner) o).getSeedRevision();
    }
}
