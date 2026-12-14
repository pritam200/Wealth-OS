package com.marketai.card.benefits.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Benefit JSON validation")
class BenefitJsonValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String LEGEND_URL = "https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html";

    private CardProduct legend;
    private List<SourceDocument> docs;

    @BeforeEach
    void setUp() throws IOException {
        legend = CardProductRegistry.byKey("INDUSIND_LEGEND").orElseThrow();
        String page = new String(Files.readAllBytes(Path.of("src/test/resources/fixtures/card-benefits/legend-page.html")))
            .replaceAll("<[^>]+>", " ");
        docs = List.of(new SourceDocument(1L, LEGEND_URL, "IndusInd Legend product page", DocumentKind.PRODUCT_PAGE, page));
    }

    private JsonNode fixtureJson() throws IOException {
        return MAPPER.readTree(Files.readAllBytes(Path.of("src/test/resources/fixtures/card-benefits/legend-extraction.json")));
    }

    @Test
    void keepsValidBenefitsAndDropsUnusableOnes() throws IOException {
        var v = BenefitJsonValidator.validate(fixtureJson(), legend, docs);

        assertThat(v.benefits()).extracting(ExtractedBenefit::benefitName)
            .containsExactly("Domestic airport lounge access", "Annual fee", "Invented golf privilege");
        assertThat(v.warnings()).anyMatch(w -> w.contains("NOT_A_CATEGORY")).anyMatch(w -> w.contains("no benefit_name"));
    }

    @Test
    void aQuoteFoundInADocumentMakesTheBenefitVerifiedAndFillsItsSource() throws IOException {
        ExtractedBenefit lounge = BenefitJsonValidator.validate(fixtureJson(), legend, docs).benefits().getFirst();

        assertThat(lounge.verificationStatus()).isEqualTo(VerificationStatus.VERIFIED);
        assertThat(lounge.benefitCategory()).isEqualTo(BenefitCategory.LOUNGE);
        assertThat(lounge.officialSourceUrl()).isEqualTo(LEGEND_URL);
        assertThat(lounge.sourceDocument()).isEqualTo("IndusInd Legend product page");
        assertThat(lounge.benefitValue()).isEqualTo("2 visits per quarter");
    }

    @Test
    void notFoundOnOfficialSourceBecomesNullNeverAStoredValue() throws IOException {
        ExtractedBenefit lounge = BenefitJsonValidator.validate(fixtureJson(), legend, docs).benefits().getFirst();

        assertThat(lounge.eligibilityRequirements()).isNull();
        assertThat(lounge.redemptionProcess()).isNull();
        assertThat(lounge.expiryDate()).isNull();
        assertThat(lounge.applicableExclusions()).isNull();
    }

    @Test
    void aFabricatedBenefitWhoseQuoteIsNotInTheDocumentsIsUnverified() throws IOException {
        var v = BenefitJsonValidator.validate(fixtureJson(), legend, docs);
        ExtractedBenefit invented = v.benefits().get(2);

        assertThat(invented.verificationStatus()).isEqualTo(VerificationStatus.UNVERIFIED);
        assertThat(invented.officialSourceUrl()).isNull();
        assertThat(v.warnings()).anyMatch(w -> w.contains("Invented golf privilege") && w.contains("not found in the sources"));
    }

    @Test
    void cardNameAndVariantComeFromOurProductTableNotTheModel() throws IOException {
        JsonNode root = MAPPER.readTree("""
            {"benefits":[{"benefit_name":"Annual fee","benefit_category":"fee and renewal","card_name":"Some Other Card",
            "card_variant":"Platinum","benefit_value":"Rs. 9,999 plus GST"}]}""");
        ExtractedBenefit b = BenefitJsonValidator.validate(root, legend, docs).benefits().getFirst();

        assertThat(b.cardName()).isEqualTo("IndusInd Legend");
        assertThat(b.cardVariant()).isEqualTo("Legend");
        assertThat(b.benefitCategory()).isEqualTo(BenefitCategory.FEE_AND_RENEWAL);
    }

    @Test
    void aClaimedDiscontinuationWithoutAQuoteIsNotBelieved() throws IOException {
        JsonNode root = MAPPER.readTree("""
            {"benefits":[{"benefit_name":"Golf rounds","benefit_category":"GOLF","verification_status":"DISCONTINUED",
            "evidence_quote":"This benefit has been withdrawn with effect from today for all customers."}]}""");
        ExtractedBenefit b = BenefitJsonValidator.validate(root, legend, docs).benefits().getFirst();

        assertThat(b.verificationStatus()).isEqualTo(VerificationStatus.UNVERIFIED);
    }

    @Test
    void aDiscontinuationQuotedFromTheDocumentIsKept() throws IOException {
        List<SourceDocument> withNotice = List.of(new SourceDocument(2L, "https://www.indusind.bank.in/important-updates.html",
            "Important updates", DocumentKind.IMPORTANT_UPDATES,
            "Notice: The golf privilege on Legend cards is discontinued with effect from 1 April and no further rounds are available."));
        JsonNode root = MAPPER.readTree("""
            {"benefits":[{"benefit_name":"Golf privilege","benefit_category":"GOLF","verification_status":"DISCONTINUED",
            "evidence_quote":"The golf privilege on Legend cards is discontinued with effect from 1 April"}]}""");

        ExtractedBenefit b = BenefitJsonValidator.validate(root, legend, withNotice).benefits().getFirst();

        assertThat(b.verificationStatus()).isEqualTo(VerificationStatus.DISCONTINUED);
        assertThat(b.officialSourceUrl()).endsWith("important-updates.html");
    }

    @Test
    void aConflictNoteOrMissingCoreFieldsMakesItPartial() throws IOException {
        JsonNode root = MAPPER.readTree("""
            {"benefits":[
             {"benefit_name":"Annual fee","benefit_category":"FEE_AND_RENEWAL","benefit_value":"Rs. 9,999",
              "conflict_note":"Product page says Rs. 9,999 but MITC says Rs. 12,500",
              "verification_status":"VERIFIED","evidence_quote":"Annual fee Rs. 9,999 plus GST, waived on annual spends of Rs. 10,00,000"},
             {"benefit_name":"Reward points","benefit_category":"REWARDS","benefit_description":"not found on official source",
              "benefit_value":"not found on official source",
              "evidence_quote":"Earn 2 reward points for every Rs. 100 spent on retail purchases."}]}""");

        var list = BenefitJsonValidator.validate(root, legend, docs).benefits();

        assertThat(list.get(0).verificationStatus()).isEqualTo(VerificationStatus.PARTIAL);
        assertThat(list.get(0).conflictNote()).contains("MITC");
        assertThat(list.get(1).verificationStatus()).isEqualTo(VerificationStatus.PARTIAL);
    }

    @Test
    void aTooShortQuoteCannotVerifyAnything() throws IOException {
        JsonNode root = MAPPER.readTree("""
            {"benefits":[{"benefit_name":"Lounge","benefit_category":"LOUNGE","benefit_value":"2","verification_status":"VERIFIED",
            "evidence_quote":"lounge"}]}""");
        assertThat(BenefitJsonValidator.validate(root, legend, docs).benefits().getFirst().verificationStatus())
            .isEqualTo(VerificationStatus.UNVERIFIED);
    }

    @Test
    void badDatesAreIgnoredNotGuessed() throws IOException {
        JsonNode root = MAPPER.readTree("""
            {"benefits":[{"benefit_name":"Offer","benefit_category":"PARTNER_OFFER","effective_from":"1st April 2025","effective_to":"2026-03-31"}]}""");
        var v = BenefitJsonValidator.validate(root, legend, docs);

        assertThat(v.benefits().getFirst().effectiveFrom()).isNull();
        assertThat(v.benefits().getFirst().effectiveTo()).hasToString("2026-03-31");
        assertThat(v.warnings()).anyMatch(w -> w.contains("effective_from"));
    }

    @Test
    void outputWithoutABenefitsArrayYieldsNothing() throws IOException {
        var v = BenefitJsonValidator.validate(MAPPER.readTree("{\"answer\": \"hello\"}"), legend, docs);
        assertThat(v.benefits()).isEmpty();
        assertThat(v.warnings()).isNotEmpty();
    }
}
