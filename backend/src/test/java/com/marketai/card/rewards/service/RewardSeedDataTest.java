package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RewardSeedDataTest {

    private final RewardSeedData.Bundle b = RewardSeedData.build();

    @Test
    @DisplayName("keys are unique so the seeder's insert-if-absent cannot collide")
    void keysUnique() {
        Set<String> seen = new HashSet<>();
        b.programs().forEach(p -> assertThat(seen.add(p.getProgramKey())).as(p.getProgramKey()).isTrue());
        seen.clear();
        b.options().forEach(o -> assertThat(seen.add(o.getProgramKey() + "/" + o.getOptionKey())).as(o.getOptionKey()).isTrue());
        seen.clear();
        b.rules().forEach(r -> assertThat(seen.add(r.getProgramKey() + "/" + r.getRuleKey())).as(r.getRuleKey()).isTrue());
    }

    @Test
    @DisplayName("every row belongs to a stored programme and every transfer names a stored partner")
    void referencesResolve() {
        Set<String> programs = new HashSet<>();
        b.programs().forEach(p -> programs.add(p.getProgramKey()));
        Set<String> partners = new HashSet<>();
        b.partners().forEach(p -> partners.add(p.getPartnerKey()));
        b.options().forEach(o -> {
            assertThat(programs).contains(o.getProgramKey());
            if (o.getOptionType().isTransfer() && o.getPartnerKey() != null) assertThat(partners).contains(o.getPartnerKey());
        });
        b.rules().forEach(r -> assertThat(programs).contains(r.getProgramKey()));
    }

    @Test
    @DisplayName("a row marked VERIFIED cites its source, and nothing unknown is given an invented value")
    void verifiedRowsCiteSources() {
        b.options().forEach(o -> {
            assertThat(o.getVerificationStatus()).as(o.getOptionKey()).isNotNull();
            if (o.getVerificationStatus() == RewardDataStatus.VERIFIED) {
                assertThat(o.getSourceUrl()).as(o.getProgramKey() + "/" + o.getOptionKey()).startsWith("https://");
            }
            if (o.getVerificationStatus() == RewardDataStatus.NOT_FOUND_ON_OFFICIAL_SOURCE && !o.getOptionType().isTransfer()) {
                assertThat(o.getValuePerPoint()).as(o.getProgramKey() + "/" + o.getOptionKey()).isNull();
            }
            if (o.getOptionType().isTransfer() && o.getPartnerKey() == null) {
                assertThat(o.getPointsIn()).as(o.getOptionKey()).isNull();
            }
        });
        b.rules().forEach(r -> {
            assertThat(r.getVerificationStatus()).as(r.getRuleKey()).isNotNull();
            if (r.getVerificationStatus() == RewardDataStatus.VERIFIED) assertThat(r.getSourceUrl()).startsWith("https://");
        });
    }

    @Test
    @DisplayName("transfer partner values are always labelled estimates")
    void partnersAreEstimates() {
        b.partners().forEach(p -> assertThat(p.isEstimate()).as(p.getPartnerKey()).isTrue());
    }

    @Test
    @DisplayName("each variant group has exactly one default, so an unknown variant resolves deterministically")
    void oneDefaultPerGroup() {
        b.programs().stream().filter(p -> p.getVariantGroup() != null)
            .collect(java.util.stream.Collectors.groupingBy(RewardProgram::getVariantGroup))
            .forEach((g, list) -> assertThat(list.stream().filter(RewardProgram::isGroupDefault).count()).as(g).isEqualTo(1));
    }

    @Test
    @DisplayName("the IndusInd default is the variant with the lowest cash value, never an optimistic guess")
    void indusIndDefaultIsConservative() {
        RewardProgram def = b.programs().stream()
            .filter(p -> "INDUSIND".equals(p.getVariantGroup()) && p.isGroupDefault()).findFirst().orElseThrow();
        java.math.BigDecimal defCash = cash(def.getProgramKey());
        b.programs().stream().filter(p -> "INDUSIND".equals(p.getVariantGroup()))
            .forEach(p -> assertThat(cash(p.getProgramKey())).isGreaterThanOrEqualTo(defCash));
    }

    private java.math.BigDecimal cash(String program) {
        return b.options().stream().filter(o -> o.getProgramKey().equals(program) && o.getOptionKey().equals("cash_credit"))
            .map(RewardRedemptionOption::getValuePerPoint).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("milestones: unique keys, stored programmes, a source URL and a status on every row, and a threshold on every spend rule")
    void milestonesWellFormed() {
        Set<String> programs = new HashSet<>();
        b.programs().forEach(p -> programs.add(p.getProgramKey()));
        Set<String> seen = new HashSet<>();
        assertThat(b.milestones()).isNotEmpty();
        b.milestones().forEach(m -> {
            String id = m.getProgramKey() + "/" + m.getMilestoneKey();
            assertThat(seen.add(id)).as(id).isTrue();
            assertThat(programs).as(id).contains(m.getProgramKey());
            assertThat(m.getVerificationStatus()).as(id).isNotNull();
            assertThat(m.getSourceUrl()).as(id).startsWith("https://");
            assertThat(m.getLastVerifiedAt()).as(id).isNotNull();
            assertThat(m.getThresholdInr()).as(id).isNotNull().isPositive();
            if (m.getWindowKind() == WindowKind.DAYS_FROM_ISSUE) assertThat(m.getWindowDays()).as(id).isPositive();
            if (m.getWindowKind() == WindowKind.OFFSET_QUARTER) assertThat(m.getWindowAnchorDay()).as(id).isBetween(1, 28);
            if ("FIXED_INR".equals(m.getRewardBasis())) assertThat(m.getRewardInr()).as(id).isPositive();
            if ("POINTS".equals(m.getRewardBasis())) assertThat(m.getRewardPoints()).as(id).isPositive();
        });
    }

    @Test
    @DisplayName("milestones the user named are stored with the thresholds from the issuers' documents")
    void namedThresholds() {
        java.util.function.BiFunction<String, String, RewardMilestone> get = (prog, key) -> b.milestones().stream()
            .filter(m -> m.getProgramKey().equals(prog) && m.getMilestoneKey().equals(key)).findFirst().orElseThrow();
        assertThat(get.apply("HDFC_MONEYBACK_PLUS", "quarterly_voucher").getThresholdInr()).isEqualByComparingTo("50000");
        assertThat(get.apply("HDFC_MONEYBACK_PLUS", "quarterly_voucher").getRewardInr()).isEqualByComparingTo("500");
        assertThat(get.apply("HDFC_MONEYBACK_PLUS", "renewal_fee_waiver").getThresholdInr()).isEqualByComparingTo("50000");
        assertThat(get.apply("IDFC_FIRST_REWARDS", "welcome_voucher").getThresholdInr()).isEqualByComparingTo("5000");
        assertThat(get.apply("IDFC_FIRST_REWARDS", "welcome_voucher").getWindowDays()).isEqualTo(30);
        assertThat(get.apply("IDFC_FIRST_REWARDS", "lounge_domestic_gate").getThresholdInr()).isEqualByComparingTo("20000");
        assertThat(get.apply("ICICI_REWARDS", "lounge_domestic_gate").getThresholdInr()).isEqualByComparingTo("75000");
        assertThat(get.apply("ICICI_REWARDS", "bookmyshow_gate").getThresholdInr()).isEqualByComparingTo("25000");
        assertThat(get.apply("INDUSIND_LEGEND", "first_year_bonus").getThresholdInr()).isEqualByComparingTo("500000");
        assertThat(get.apply("INDUSIND_LEGEND", "first_year_bonus").getRewardPoints()).isEqualTo(3000L);
        assertThat(get.apply("INDUSIND_PINNACLE", "lounge_domestic_gate").getThresholdInr()).isEqualByComparingTo("150000");
        assertThat(get.apply("INDUSIND_PINNACLE", "golf_gate").getThresholdInr()).isEqualByComparingTo("25000");
    }

    @Test
    @DisplayName("thresholds the documents do not fully back are stored as such, never as VERIFIED")
    void unverifiedMarked() {
        b.milestones().stream().filter(m -> m.getMilestoneKey().equals("first_year_bonus") || m.getMilestoneKey().equals("bookmyshow_gate"))
            .forEach(m -> assertThat(m.getVerificationStatus()).as(m.getMilestoneKey()).isNotEqualTo(RewardDataStatus.VERIFIED));
    }

    @Test
    @DisplayName("the Air India Maharaja partner is a placeholder with no value, flagged and sourced as such")
    void maharajaIsPlaceholder() {
        RewardTransferPartner p = b.partners().stream().filter(x -> x.getPartnerKey().equals("AIR_INDIA_MAHARAJA")).findFirst().orElseThrow();
        assertThat(p.isPlaceholder()).isTrue();
        assertThat(p.getAssumedInrPerUnit()).isNull();
        assertThat(p.getValuationBasis()).contains("PLACEHOLDER");
        b.partners().stream().filter(x -> !x.getPartnerKey().equals("AIR_INDIA_MAHARAJA"))
            .forEach(x -> { assertThat(x.isPlaceholder()).isFalse(); assertThat(x.getAssumedInrPerUnit()).isNotNull(); });
    }
}
