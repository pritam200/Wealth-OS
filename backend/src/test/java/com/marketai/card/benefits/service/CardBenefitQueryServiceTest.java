package com.marketai.card.benefits.service;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.api.BenefitDtos.CardBenefitsDto;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.repo.*;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@DataJpaTest
@DisplayName("Benefit reads are scoped to the user's own cards; refreshed data beats the stale catalog")
class CardBenefitQueryServiceTest {

    @Autowired private CreditCardRepository cards;
    @Autowired private CardBenefitRepository benefits;
    @Autowired private CardBenefitVersionRepository versions;
    @Autowired private CardBenefitRefreshRunRepository runs;
    @Autowired private CardVariantChoiceRepository choices;
    @Autowired private CardBenefitSourceRepository sources;

    private CardBenefitQueryService query;
    private CardBenefitLookup lookup;
    private CreditCard legend;
    private CreditCard unknownIndusind;
    private CreditCard othersCard;

    @BeforeEach
    void setUp() {
        CardProductResolver resolver = new CardProductResolver(choices);
        query = new CardBenefitQueryService(cards, resolver, benefits, versions, runs, choices, sources,
            mock(CardBenefitRefreshService.class), new CardBenefitsProperties());
        lookup = new CardBenefitLookup(benefits, resolver);
        legend = cards.save(CreditCard.builder().userId(1L).name("IndusInd Legend").issuer("IndusInd Bank").build());
        unknownIndusind = cards.save(CreditCard.builder().userId(1L).name("IndusInd").issuer("IndusInd Bank").lastFour("2166").build());
        othersCard = cards.save(CreditCard.builder().userId(2L).name("IndusInd Legend").issuer("IndusInd Bank").build());
        save("INDUSIND_LEGEND", "Domestic lounge access", BenefitCategory.LOUNGE, "2 per quarter", VerificationStatus.VERIFIED);
        save("INDUSIND_LEGEND", "Unconfirmed perk", BenefitCategory.LIFESTYLE, "x", VerificationStatus.UNVERIFIED);
        save("INDUSIND_TIGER", "Tiger lounge access", BenefitCategory.LOUNGE, "4 per year", VerificationStatus.PARTIAL);
    }

    private void save(String product, String name, BenefitCategory cat, String value, VerificationStatus status) {
        benefits.save(CardBenefit.builder().productKey(product).benefitKey(cat + ":" + name).cardName("c").benefitName(name)
            .benefitCategory(cat).benefitValue(value).verificationStatus(status).lastVerifiedAt(Instant.now()).build());
    }

    @Test
    void aSettledCardShowsItsOwnProductsBenefitsAsConfirmed() {
        CardBenefitsDto dto = query.card(1L, legend.getId());

        assertThat(dto.variantConfirmed()).isTrue();
        assertThat(dto.productKey()).isEqualTo("INDUSIND_LEGEND");
        assertThat(dto.products()).singleElement().satisfies(p -> {
            assertThat(p.candidate()).isFalse();
            assertThat(p.benefits()).extracting(b -> b.benefitName()).contains("Domestic lounge access");
            assertThat(p.lastRefreshedAt()).isNotNull();
        });
    }

    @Test
    void anUnknownVariantListsEveryCandidateAsUnconfirmedUntilTheUserChooses() {
        CardBenefitsDto before = query.card(1L, unknownIndusind.getId());
        assertThat(before.variantConfirmed()).isFalse();
        assertThat(before.candidates()).hasSize(3);
        assertThat(before.products()).hasSize(3).allMatch(p -> p.candidate());

        CardBenefitsDto after = query.chooseVariant(1L, unknownIndusind.getId(), "INDUSIND_TIGER");

        assertThat(after.variantConfirmed()).isTrue();
        assertThat(after.productKey()).isEqualTo("INDUSIND_TIGER");
        assertThat(after.products()).singleElement().satisfies(p -> assertThat(p.candidate()).isFalse());
    }

    @Test
    void aVariantFromAnotherBankIsRefused() {
        assertThatThrownBy(() -> query.chooseVariant(1L, unknownIndusind.getId(), "HDFC_REGALIA_GOLD"))
            .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> query.chooseVariant(1L, unknownIndusind.getId(), "NOPE"))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void anotherUsersCardIsNotFoundForReadsHistoryAndVariantChoice() {
        for (Runnable r : List.<Runnable>of(
            () -> query.card(1L, othersCard.getId()),
            () -> query.history(1L, othersCard.getId(), 10),
            () -> query.chooseVariant(1L, othersCard.getId(), "INDUSIND_TIGER"))) {
            assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
        assertThat(query.allCards(1L)).extracting(CardBenefitsDto::cardId).doesNotContain(othersCard.getId());
    }

    @Test
    void historyIsLimitedToTheCardsProducts() {
        benefits.findByProductKey("INDUSIND_LEGEND").forEach(b -> versions.save(CardBenefitVersion.builder()
            .benefitId(b.getId()).productKey("INDUSIND_LEGEND").benefitKey(b.getBenefitKey()).benefitName(b.getBenefitName())
            .benefitCategory(b.getBenefitCategory()).changeType(BenefitChangeType.ADDED).material(true).snapshotJson("{}").build()));
        benefits.findByProductKey("INDUSIND_TIGER").forEach(b -> versions.save(CardBenefitVersion.builder()
            .benefitId(b.getId()).productKey("INDUSIND_TIGER").benefitKey(b.getBenefitKey()).benefitName(b.getBenefitName())
            .benefitCategory(b.getBenefitCategory()).changeType(BenefitChangeType.ADDED).material(true).snapshotJson("{}").build()));

        assertThat(query.history(1L, legend.getId(), 50)).hasSize(2).allMatch(v -> v.productKey().equals("INDUSIND_LEGEND"));
    }

    @Test
    void lookupPrefersRefreshedVerifiedBenefitsAndIgnoresUnverifiedOnes() {
        assertThat(lookup.forCard(legend)).hasValueSatisfying(lines ->
            assertThat(lines).containsExactly("Domestic lounge access — 2 per quarter"));
    }

    @Test
    void lookupFallsBackToTheCatalogWhenNothingWasRefreshedOrTheVariantIsUnconfirmed() {
        assertThat(lookup.forCard(unknownIndusind)).isEmpty();
        List<String> catalog = List.of("stale catalog line");
        assertThat(lookup.forCatalogEntry("HDFC Regalia Gold", "HDFC", catalog)).isEqualTo(catalog);
        assertThat(lookup.forCatalogEntry("IndusInd Legend", "IndusInd", catalog)).containsExactly("Domestic lounge access — 2 per quarter");
    }
}
