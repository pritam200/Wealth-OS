package com.marketai.card.benefits.service;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitSource;
import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.SourceFormat;
import com.marketai.card.benefits.fetch.FetchPolicy;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.product.SourceSeed;
import com.marketai.card.benefits.repo.CardBenefitSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@DisplayName("Source registry and seeder")
class SourceSeederTest {

    private static final String OLD_MB_PAGE = "https://www.hdfcbank.com/personal/pay/cards/credit-cards/moneyback-plus";
    private static final String OLD_IDFC_WEALTH = "https://www.idfcfirstbank.com/credit-card/wealth-credit-card";

    @Autowired private CardBenefitSourceRepository sources;
    private SourceSeeder seeder;

    @BeforeEach
    void setUp() {
        seeder = new SourceSeeder(sources, new CardBenefitsProperties());
    }

    private static List<SourceSeed> verified() {
        return CardProductRegistry.SOURCE_SEEDS.stream().filter(SourceSeed::verified).toList();
    }

    private static Set<String> verifiedProducts() {
        return verified().stream().map(SourceSeed::productKey).filter(k -> k != null).collect(Collectors.toSet());
    }

    @Test
    void everyResearchedProductHasAVerifiedPageOnItsIssuersOfficialDomain() {
        assertThat(verifiedProducts()).contains(
            "INDUSIND_LEGEND", "INDUSIND_TIGER", "INDUSIND_PINNACLE", "HDFC_MONEYBACK_PLUS", "HDFC_REGALIA_GOLD",
            "IDFC_FIRST_WEALTH", "IDFC_FIRST_SELECT", "IDFC_FIRST_CLASSIC", "IDFC_FIRST_MILLENNIA",
            "ICICI_CORAL", "ICICI_SAPPHIRO", "ICICI_RUBYX", "ICICI_AMAZON_PAY");
        for (String key : verifiedProducts()) {
            assertThat(verified()).as(key).anyMatch(s -> key.equals(s.productKey()) && s.kind() == DocumentKind.PRODUCT_PAGE);
        }
    }

    @Test
    void productsWithNoResearchStayUnverifiedPlaceholders() {
        assertThat(verifiedProducts()).doesNotContain("FEDERAL_SIGNET", "FEDERAL_CELESTA", "FEDERAL_IMPERIO");
        assertThat(CardProductRegistry.SOURCE_SEEDS).filteredOn(s -> "FEDERAL".equals(s.issuer())).isNotEmpty().noneMatch(SourceSeed::verified);
    }

    @Test
    void regaliaGoldHasItsProductPageTermsBoardingEdgeAndRedemptionDocuments() {
        assertThat(CardProductRegistry.SOURCE_SEEDS).filteredOn(s -> "HDFC_REGALIA_GOLD".equals(s.productKey()))
            .allMatch(SourceSeed::verified)
            .extracting(s -> s.url().substring(s.url().lastIndexOf('/') + 1))
            .containsExactlyInAnyOrder("regalia-gold-credit-card", "terms-and-conditions.pdf",
                "regalia-gold-travel-edge-tnc.pdf", "reward-points-redemption-through-smartbuy.pdf");
    }

    @Test
    void theResearchedDocumentsAreRegisteredWithTheirDocumentNamedInTheLabel() {
        Map<String, String> labelByFile = verified().stream().collect(Collectors.toMap(
            s -> s.url().substring(s.url().lastIndexOf('/') + 1), SourceSeed::label, (a, b) -> a));
        assertThat(labelByFile).containsKeys(
            "MBPlus-TnCs.pdf", "mitc-in-english.pdf", "quarterly-spends-milestone-program-mb.pdf",
            "MITC-Document-Customer.pdf", "FIRST-Wealth-Privileges.pdf", "Insurance-Privileges-Documents-24-06-24-V2.pdf",
            "Credit-Card-Communication-13-Sep-26.pdf", "mitc_cc.pdf", "mitc-cc-gk-t.pdf", "domestic_consolidated_lounge_list-1.pdf");
        assertThat(labelByFile.get("mitc-in-english.pdf")).contains("MITC");
        assertThat(labelByFile.get("MBPlus-TnCs.pdf")).contains("T&C");
        assertThat(labelByFile.get("domestic_consolidated_lounge_list-1.pdf")).contains("lounge");
    }

    @Test
    void everySeedIsHttpsOnItsOwnAllowedDomainAndTheDefaultAllowlist() {
        FetchPolicy policy = new FetchPolicy(new CardBenefitsProperties());
        for (SourceSeed s : CardProductRegistry.SOURCE_SEEDS) {
            assertThat(policy.rejectStatic(URI.create(s.url()), s.domain())).as(s.url()).isEmpty();
            assertThat(s.format()).as(s.url()).isEqualTo(s.url().toLowerCase().endsWith(".pdf") ? SourceFormat.PDF : SourceFormat.HTML);
        }
        assertThat(CardProductRegistry.SOURCE_SEEDS.stream().map(SourceSeed::url)).doesNotHaveDuplicates();
    }

    @Test
    void noGuessedAddressRemainsAmongTheVerifiedSeeds() {
        assertThat(verified().stream().map(SourceSeed::url)).doesNotContainAnyElementsOf(CardProductRegistry.RETIRED_GUESSED_URLS);
        assertThat(CardProductRegistry.SOURCE_SEEDS.stream().map(SourceSeed::url)).doesNotContainAnyElementsOf(CardProductRegistry.RETIRED_GUESSED_URLS);
    }

    @Test
    void seedingStoresTheVerifiedFlagFromTheRegistryAndIsIdempotent() {
        int first = seeder.seed();
        assertThat(first).isEqualTo(CardProductRegistry.SOURCE_SEEDS.size());
        assertThat(seeder.seed()).isZero();

        assertThat(sources.findAll()).allSatisfy(s ->
            assertThat(s.isUrlVerified()).as(s.getUrl()).isEqualTo(
                CardProductRegistry.SOURCE_SEEDS.stream().filter(x -> x.url().equals(s.getUrl())).findFirst().orElseThrow().verified()));
        assertThat(sources.findAll().stream().filter(s -> !s.isUrlVerified()).map(CardBenefitSource::getUrl))
            .noneMatch(u -> u.contains("icici.bank.in") || u.contains("idfcfirst.bank.in"));
    }

    private CardBenefitSource legacy(String url, boolean seeded, Instant lastFetched) {
        Instant now = Instant.now();
        return sources.save(CardBenefitSource.builder().issuer("HDFC").productKey("HDFC_MONEYBACK_PLUS").documentKind(DocumentKind.PRODUCT_PAGE)
            .label("guess").url(url).sourceType(SourceFormat.HTML).allowedDomain("hdfcbank.com").enabled(true).urlVerified(false)
            .seeded(seeded).lastFetchedAt(lastFetched).createdAt(now).updatedAt(now).build());
    }

    @Test
    void guessedRowsFromAnEarlierVersionAreDeletedWhenNeverFetchedAndDisabledOtherwise() {
        legacy(OLD_MB_PAGE, true, null);
        CardBenefitSource fetched = legacy(OLD_IDFC_WEALTH, true, Instant.now());

        assertThat(seeder.retireGuessedSources()).isEqualTo(2);

        assertThat(sources.findByUrl(OLD_MB_PAGE)).isEmpty();
        assertThat(sources.findById(fetched.getId())).get().satisfies(s -> {
            assertThat(s.isEnabled()).isFalse();
            assertThat(s.isUrlVerified()).isFalse();
        });
    }

    @Test
    void aGuessedUrlThatAnAdminEditedOrVerifiedIsLeftAlone() {
        CardBenefitSource edited = legacy(OLD_MB_PAGE, false, null);
        CardBenefitSource confirmed = legacy(OLD_IDFC_WEALTH, true, null);
        confirmed.setUrlVerified(true);
        sources.save(confirmed);

        assertThat(seeder.retireGuessedSources()).isZero();

        assertThat(sources.findById(edited.getId())).get().satisfies(s -> assertThat(s.isEnabled()).isTrue());
        assertThat(sources.findById(confirmed.getId())).isPresent();
    }

    @Test
    void anExistingSeededRowIsMarkedVerifiedWhenItsUrlIsNowVerifiedButAnEditedRowIsNot() {
        SourceSeed verifiedSeed = verified().get(0);
        Instant now = Instant.now();
        CardBenefitSource row = sources.save(CardBenefitSource.builder().issuer(verifiedSeed.issuer()).productKey(verifiedSeed.productKey())
            .documentKind(verifiedSeed.kind()).label("old").url(verifiedSeed.url()).sourceType(verifiedSeed.format())
            .allowedDomain(verifiedSeed.domain()).enabled(true).urlVerified(false).seeded(true).createdAt(now).updatedAt(now).build());

        seeder.seed();
        assertThat(sources.findById(row.getId())).get().satisfies(s -> {
            assertThat(s.isUrlVerified()).isTrue();
            assertThat(s.getLabel()).isEqualTo(verifiedSeed.label());
        });

        row.setUrlVerified(false); row.setSeeded(false); row.setLabel("admin label");
        sources.save(row);
        seeder.seed();
        assertThat(sources.findById(row.getId())).get().satisfies(s -> {
            assertThat(s.isUrlVerified()).isFalse();
            assertThat(s.getLabel()).isEqualTo("admin label");
        });
    }
}
