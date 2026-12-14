package com.marketai.card.benefits.detect;

import com.marketai.card.benefits.domain.BenefitCategory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BenefitKeysTest {

    @Test
    void rewordedTitlesOfTheSameBenefitShareAKey() {
        assertThat(BenefitKeys.of(BenefitCategory.LOUNGE, "Complimentary Domestic Lounge Access"))
            .isEqualTo(BenefitKeys.of(BenefitCategory.LOUNGE, "domestic lounge access"))
            .isEqualTo(BenefitKeys.of(BenefitCategory.LOUNGE, "Domestic Lounges"));
    }

    @Test
    void differentBenefitsOrCategoriesDoNotCollide() {
        assertThat(BenefitKeys.of(BenefitCategory.LOUNGE, "Domestic lounge access"))
            .isNotEqualTo(BenefitKeys.of(BenefitCategory.LOUNGE, "International lounge access"))
            .isNotEqualTo(BenefitKeys.of(BenefitCategory.AIRPORT_PRIVILEGE, "Domestic lounge access"));
    }

    @Test
    void aNameOfOnlyFillerWordsStillGetsAKey() {
        assertThat(BenefitKeys.of(BenefitCategory.REWARDS, "Free Benefit")).startsWith("REWARDS:").isNotEqualTo("REWARDS:");
    }
}
