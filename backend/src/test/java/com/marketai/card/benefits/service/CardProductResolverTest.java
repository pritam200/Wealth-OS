package com.marketai.card.benefits.service;

import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.product.ProductResolution;
import com.marketai.card.entity.CreditCard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Card product resolution from the stored name")
class CardProductResolverTest {

    private static CreditCard card(String name, String issuer) {
        return CreditCard.builder().id(1L).userId(1L).name(name).issuer(issuer).build();
    }

    private static ProductResolution resolve(String name, String issuer) {
        return CardProductResolver.resolve(card(name, issuer), null);
    }

    @Test
    void aNameThatNamesTheVariantSettlesIt() {
        ProductResolution r = resolve("HDFC Regalia Gold", "HDFC");
        assertThat(r.confirmed()).isTrue();
        assertThat(r.product().key()).isEqualTo("HDFC_REGALIA_GOLD");

        assertThat(resolve("HDFC MoneyBack+", "HDFC").product().key()).isEqualTo("HDFC_MONEYBACK_PLUS");
        assertThat(resolve("Money Back Plus", "HDFC Bank").product().key()).isEqualTo("HDFC_MONEYBACK_PLUS");
        assertThat(resolve("IndusInd Legend", null).product().key()).isEqualTo("INDUSIND_LEGEND");
        assertThat(resolve("INDUSIND TIGER Credit Card", "IndusInd Bank").product().key()).isEqualTo("INDUSIND_TIGER");
    }

    @Test
    void anIssuerOnlyNameLeavesEveryVariantAsACandidateAndUnconfirmed() {
        ProductResolution r = resolve("IndusInd", "IndusInd Bank");

        assertThat(r.confirmed()).isFalse();
        assertThat(r.product()).isNull();
        assertThat(r.productKeys()).containsExactlyInAnyOrder("INDUSIND_LEGEND", "INDUSIND_TIGER", "INDUSIND_PINNACLE");
        assertThat(r.supported()).isTrue();
    }

    @Test
    void theUsersOtherCardsAreCandidatesTooUntilConfirmed() {
        for (String[] c : new String[][] {{"IDFC FIRST", "IDFC FIRST Bank"}, {"Federal Bank", "Federal Bank"}, {"ICICI", "ICICI Bank"}}) {
            ProductResolution r = resolve(c[0], c[1]);
            assertThat(r.confirmed()).as(c[0]).isFalse();
            assertThat(r.candidates()).as(c[0]).hasSizeGreaterThan(1);
        }
    }

    @Test
    void anAmbiguousNameStaysUnconfirmed() {
        ProductResolution r = resolve("HDFC Regalia", "HDFC");
        assertThat(r.confirmed()).isFalse();
        assertThat(r.candidates()).hasSize(CardProductRegistry.forIssuer("HDFC").size());
    }

    @Test
    void theUsersChoiceWins() {
        var tiger = CardProductRegistry.byKey("INDUSIND_TIGER").orElseThrow();
        ProductResolution r = CardProductResolver.resolve(card("IndusInd", "IndusInd Bank"), tiger);
        assertThat(r.confirmed()).isTrue();
        assertThat(r.product()).isEqualTo(tiger);
        assertThat(r.productKeys()).containsExactly("INDUSIND_TIGER");
    }

    @Test
    void anIssuerWeDoNotCoverIsUnsupported() {
        ProductResolution r = resolve("Axis Magnus", "Axis");
        assertThat(r.supported()).isFalse();
        assertThat(r.productKeys()).isEmpty();
    }

    @Test
    void everySeedUrlIsHttpsOnItsIssuersOwnDomain() {
        for (var s : CardProductRegistry.SOURCE_SEEDS) {
            var uri = java.net.URI.create(s.url());
            assertThat(uri.getScheme()).isEqualTo("https");
            assertThat(uri.getHost()).endsWith(s.domain());
            assertThat(s.domain()).isEqualTo(CardProductRegistry.ISSUER_DOMAINS.get(s.issuer()));
            if (s.productKey() != null) assertThat(CardProductRegistry.byKey(s.productKey()).orElseThrow().issuer()).isEqualTo(s.issuer());
        }
        assertThat(CardProductRegistry.SOURCE_SEEDS).extracting(s -> s.url()).doesNotHaveDuplicates()
            .noneMatch(u -> u.contains("indusind.com"));
    }
}
