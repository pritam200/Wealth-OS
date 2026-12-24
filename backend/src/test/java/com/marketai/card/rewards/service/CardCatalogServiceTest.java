package com.marketai.card.rewards.service;

import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.CardBenefit;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.benefits.repo.CardBenefitVersionRepository;
import com.marketai.card.benefits.repo.CardVariantChoiceRepository;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CardCatalogServiceTest {

    private final CreditCardRepository cards = mock(CreditCardRepository.class);
    private final CardBenefitRepository benefits = mock(CardBenefitRepository.class);
    private final CardBenefitVersionRepository versions = mock(CardBenefitVersionRepository.class);
    private final CardVariantChoiceRepository choices = mock(CardVariantChoiceRepository.class);

    private CardCatalogService service() {
        return new CardCatalogService(cards, new RewardCatalogService(List.of(SeedViews.provider())),
            new RewardProgramResolver(List.of()), new CardProductResolver(choices), benefits, versions,
            BestCardServiceTest.seededTerms());
    }

    private CreditCard regalia() {
        CreditCard c = CreditCard.builder().id(1L).userId(7L).name("HDFC Regalia Gold").issuer("HDFC").network("Visa")
            .rewardRates(new HashMap<>()).build();
        when(cards.findByIdAndUserId(1L, 7L)).thenReturn(Optional.of(c));
        when(choices.findByUserIdAndCardId(any(), any())).thenReturn(Optional.empty());
        when(versions.findByProductKeyInOrderByCreatedAtDesc(any(), any())).thenReturn(List.of());
        return c;
    }

    @Test
    @DisplayName("Regalia Gold's terms land in all six buckets, each row sourced, with issuer changes in the changelog")
    void sixBuckets() {
        regalia();
        CardBenefit lounge = CardBenefit.builder().productKey("HDFC_REGALIA_GOLD").benefitKey("lounge_intl")
            .benefitName("International lounge access").benefitCategory(BenefitCategory.LOUNGE)
            .benefitDescription("6 visits a year via Priority Pass").verificationStatus(VerificationStatus.UNVERIFIED).build();
        when(benefits.findByProductKeyInOrderByProductKeyAscBenefitCategoryAscBenefitNameAsc(any())).thenReturn(List.of(lounge));

        CardCatalogResponse r = service().catalog(7L, 1L);

        assertThat(r.programKey()).isEqualTo("HDFC_REGALIA_GOLD");
        Map<String, CatalogBucket> byKey = r.buckets().stream().collect(Collectors.toMap(CatalogBucket::bucket, b -> b));
        assertThat(r.buckets()).extracting(CatalogBucket::bucket).containsExactly("EARN_RULES", "MILESTONES_WAIVERS", "ACCESS_PERKS",
            "ACTION_TRIGGERED_PERKS", "REDEMPTION_ROUTES", "FRICTION_COSTS");
        byKey.values().forEach(b -> assertThat(b.rows()).as(b.bucket()).isNotEmpty());

        assertThat(byKey.get("ACTION_TRIGGERED_PERKS").rows()).anyMatch(row -> row.key().equals("boarding_edge")
            && row.cycle().equals("CALENDAR_QUARTER") && row.status().equals("VERIFIED") && row.sourceUrl() != null);
        assertThat(byKey.get("ACCESS_PERKS").rows())
            .anyMatch(row -> row.key().equals("lounge_domestic_gate") && row.origin().equals("TERMS"))
            .anyMatch(row -> row.key().equals("lounge_intl") && row.status().equals("PENDING_VERIFICATION") && row.origin().equals("PIPELINE"));
        assertThat(byKey.get("MILESTONES_WAIVERS").rows())
            .anyMatch(row -> row.key().equals("annual_flight_voucher_500k") && row.status().equals("PARTIAL"));
        assertThat(byKey.get("FRICTION_COSTS").rows()).anyMatch(row -> row.key().equals("forex_markup") && row.detail().startsWith("2%"));
        assertThat(byKey.get("REDEMPTION_ROUTES").rows()).anyMatch(row -> row.key().equals("statement_credit") && row.status().equals("VERIFIED"));

        assertThat(r.changelog()).anyMatch(c -> c.kind().equals("SOURCE_CONFLICT") && c.title().contains("₹5 lakh"));
        assertThat(r.changelog()).extracting(CatalogChange::date).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    @DisplayName("Another user's card is not found")
    void scopedToOwner() {
        when(cards.findByIdAndUserId(1L, 8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service().catalog(8L, 1L)).isInstanceOf(ResponseStatusException.class);
    }
}
