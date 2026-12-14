package com.marketai.card.benefits.detect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.extract.ExtractedBenefit;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.benefits.repo.CardBenefitVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@DisplayName("Benefit change detection")
class BenefitChangeDetectorTest {

    @Autowired private CardBenefitRepository benefits;
    @Autowired private CardBenefitVersionRepository versions;

    private final ObjectMapper mapper = new ObjectMapper();
    private BenefitChangeDetector detector;
    private CardProduct legend;
    private Instant t0;

    @BeforeEach
    void setUp() {
        detector = new BenefitChangeDetector(benefits, versions, mapper, new CardBenefitsProperties());
        legend = CardProductRegistry.byKey("INDUSIND_LEGEND").orElseThrow();
        t0 = Instant.parse("2026-12-06T21:30:00Z");
    }

    private ExtractedBenefit eb(String name, BenefitCategory cat, String value, String description) {
        return new ExtractedBenefit("IndusInd Legend", "Legend", name, cat, description, value, null, null, null, null,
            null, null, null, "https://www.indusind.bank.in/legend.html", "Legend page", null, null,
            VerificationStatus.VERIFIED, "quote of at least twenty characters", null);
    }

    private ExtractedBenefit lounge(String value) {
        return eb("Domestic lounge access", BenefitCategory.LOUNGE, value, "Complimentary access to domestic airport lounges.");
    }

    private ExtractedBenefit fee(String value) {
        return eb("Annual fee", BenefitCategory.FEE_AND_RENEWAL, value, "Annual membership fee.");
    }

    private DetectionResult apply(boolean complete, int dayOffset, ExtractedBenefit... items) {
        return detector.apply(legend, List.of(items), complete, 7L, t0.plusSeconds(86400L * dayOffset));
    }

    private List<CardBenefitVersion> history() {
        return versions.findAll().stream().sorted(java.util.Comparator.comparing(CardBenefitVersion::getId)).toList();
    }

    @Test
    void newBenefitsAreAddedWithAVersionAndASnapshot() {
        DetectionResult r = apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));

        assertThat(r.added).isEqualTo(2);
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2)
            .allSatisfy(b -> {
                assertThat(b.isActive()).isTrue();
                assertThat(b.getLastVerifiedAt()).isEqualTo(t0);
                assertThat(b.getCardVariant()).isEqualTo("Legend");
            });
        assertThat(history()).extracting(CardBenefitVersion::getChangeType).containsOnly(BenefitChangeType.ADDED);
        assertThat(history()).allSatisfy(v -> {
            assertThat(v.isMaterial()).isTrue();
            assertThat(v.getRunId()).isEqualTo(7L);
            JsonNode snap = parse(v.getSnapshotJson());
            assertThat(snap.get("card_variant").asText()).isEqualTo("Legend");
            assertThat(snap.get("verification_status").asText()).isEqualTo("VERIFIED");
        });
        assertThat(r.materialEvents()).hasSize(2);
    }

    private JsonNode parse(String s) {
        try { return mapper.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    @Test
    void anIdenticalRunChangesNothingAndWritesNoVersion() {
        apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));
        long before = versions.count();

        DetectionResult r = apply(true, 7, lounge("2 per quarter"), fee("Rs. 9,999"));

        assertThat(r.events).isEmpty();
        assertThat(versions.count()).isEqualTo(before);
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).allSatisfy(b -> assertThat(b.getLastVerifiedAt()).isEqualTo(t0.plusSeconds(7 * 86400L)));
    }

    @Test
    void aChangedValueIsRecordedWithOldAndNewAndIsMaterial() {
        apply(true, 0, lounge("2 per quarter"));

        DetectionResult r = apply(true, 7, lounge("1 per quarter"));

        assertThat(r.changed).isEqualTo(1);
        CardBenefitVersion v = history().getLast();
        assertThat(v.getChangeType()).isEqualTo(BenefitChangeType.CHANGED);
        assertThat(v.isMaterial()).isTrue();
        JsonNode diff = parse(v.getChangedFieldsJson());
        assertThat(diff.get("benefit_value").get("old").asText()).isEqualTo("2 per quarter");
        assertThat(diff.get("benefit_value").get("new").asText()).isEqualTo("1 per quarter");
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND").getFirst().getBenefitValue()).isEqualTo("1 per quarter");
        assertThat(r.events.getFirst().summary()).contains("2 per quarter").contains("1 per quarter");
    }

    @Test
    void rewordingAloneIsNotAChange() {
        apply(true, 0, eb("Domestic lounge access", BenefitCategory.LOUNGE, "2 per quarter",
            "Complimentary access to domestic airport lounges for the primary cardholder every quarter."));

        DetectionResult r = apply(true, 7, eb("Complimentary Domestic Lounge Access", BenefitCategory.LOUNGE, "2 Per Quarter.",
            "Complimentary access to domestic airport lounges for the primary cardholder, every quarter"));

        assertThat(r.events).isEmpty();
        assertThat(history()).hasSize(1);
    }

    @Test
    void aRetitledBenefitIsMatchedToTheExistingOneNotAddedTwice() {
        apply(true, 0, eb("Domestic airport lounge access", BenefitCategory.LOUNGE, "2 per quarter", "d"));

        DetectionResult r = apply(true, 7, eb("Domestic airport lounge access program", BenefitCategory.LOUNGE, "2 per quarter", "d"));

        assertThat(r.added).isZero();
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(1);
    }

    @Test
    void wordingChangeIsMaterialOnlyForFeeAndSensitiveCategories() {
        apply(true, 0,
            eb("Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999", "Annual fee is charged on the card anniversary each year."),
            eb("Dining offers", BenefitCategory.DINING, "10% off", "Discount at partner restaurants on weekdays."));

        DetectionResult r = apply(true, 7,
            eb("Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999", "Annual fee is waived entirely for the first three years of membership."),
            eb("Dining offers", BenefitCategory.DINING, "10% off", "Offers are valid at selected outlets only, subject to availability on all days."));

        assertThat(r.changed).isEqualTo(2);
        assertThat(r.events).filteredOn(e -> e.category() == BenefitCategory.FEE_AND_RENEWAL).allMatch(DetectionResult.Event::material);
        assertThat(r.events).filteredOn(e -> e.category() == BenefitCategory.DINING).noneMatch(DetectionResult.Event::material);
    }

    @Test
    void aBenefitIsRemovedOnlyAfterTwoConsecutiveCompleteRunsMissThat() {
        apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));

        DetectionResult first = apply(true, 7, fee("Rs. 9,999"));
        CardBenefit afterOne = byName("Domestic lounge access");
        assertThat(first.removed).isZero();
        assertThat(afterOne.isActive()).isTrue();
        assertThat(afterOne.getMissingRuns()).isEqualTo(1);

        DetectionResult second = apply(true, 14, fee("Rs. 9,999"));
        CardBenefit afterTwo = byName("Domestic lounge access");
        assertThat(second.removed).isEqualTo(1);
        assertThat(afterTwo.isActive()).isFalse();
        assertThat(afterTwo.getRemovedAt()).isNotNull();
        assertThat(history().getLast().getChangeType()).isEqualTo(BenefitChangeType.REMOVED);
        assertThat(second.materialEvents()).singleElement().satisfies(e -> assertThat(e.type()).isEqualTo(BenefitChangeType.REMOVED));
    }

    @Test
    void aSingleMissFollowedByReappearanceResetsTheCounter() {
        apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));
        apply(true, 7, fee("Rs. 9,999"));

        DetectionResult back = apply(true, 14, lounge("2 per quarter"), fee("Rs. 9,999"));

        assertThat(back.events).isEmpty();
        assertThat(byName("Domestic lounge access").getMissingRuns()).isZero();
        apply(true, 21, fee("Rs. 9,999"));
        assertThat(byName("Domestic lounge access").isActive()).as("one miss after the reset is still not removal").isTrue();
    }

    @Test
    void incompleteRunsCountNoMisses() {
        apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));

        apply(false, 7, fee("Rs. 9,999"));
        apply(false, 14, fee("Rs. 9,999"));

        CardBenefit b = byName("Domestic lounge access");
        assertThat(b.isActive()).isTrue();
        assertThat(b.getMissingRuns()).isZero();
    }

    @Test
    void anImplausiblyShortExtractionCountsNoMisses() {
        apply(true, 0, lounge("1"), fee("2"),
            eb("Reward points", BenefitCategory.REWARDS, "2 points", "d"),
            eb("Welcome bonus", BenefitCategory.WELCOME, "500 points", "d"),
            eb("Golf", BenefitCategory.GOLF, "4 rounds", "d"));

        DetectionResult r = apply(true, 7, fee("2"));

        assertThat(r.warnings).anyMatch(w -> w.contains("treated as incomplete"));
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).allSatisfy(b -> assertThat(b.getMissingRuns()).isZero());
    }

    @Test
    void aRemovedBenefitThatReturnsIsAddedAgain() {
        apply(true, 0, lounge("2 per quarter"), fee("Rs. 9,999"));
        apply(true, 7, fee("Rs. 9,999"));
        apply(true, 14, fee("Rs. 9,999"));

        DetectionResult back = apply(true, 21, lounge("2 per quarter"), fee("Rs. 9,999"));

        assertThat(back.added).isEqualTo(1);
        CardBenefit b = byName("Domestic lounge access");
        assertThat(b.isActive()).isTrue();
        assertThat(b.getMissingRuns()).isZero();
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2);
        assertThat(history().getLast().getChangeType()).isEqualTo(BenefitChangeType.ADDED);
    }

    @Test
    void anExplicitDiscontinuationIsRecordedAtOnceNotAfterTwoMisses() {
        apply(true, 0, eb("Golf rounds", BenefitCategory.GOLF, "4 rounds per year", "Golf at partner courses."));

        ExtractedBenefit ended = new ExtractedBenefit("IndusInd Legend", "Legend", "Golf rounds", BenefitCategory.GOLF,
            "Golf at partner courses.", "4 rounds per year", null, null, null, null, null, null, null,
            "https://www.indusind.bank.in/important-updates.html", "Important updates", null, LocalDate.of(2026, 12, 31),
            VerificationStatus.DISCONTINUED, "The golf privilege is discontinued from 31 December.", null);
        DetectionResult r = apply(true, 7, ended);

        assertThat(r.discontinued).isEqualTo(1);
        CardBenefit b = byName("Golf rounds");
        assertThat(b.getVerificationStatus()).isEqualTo(VerificationStatus.DISCONTINUED);
        assertThat(b.isActive()).isTrue();
        assertThat(history().getLast().getChangeType()).isEqualTo(BenefitChangeType.DISCONTINUED);
        assertThat(r.materialEvents()).hasSize(1);

        DetectionResult again = apply(true, 14, ended);
        assertThat(again.events).as("already discontinued: nothing new to say").isEmpty();
    }

    @Test
    void aDiscontinuedBenefitThatDropsOffThePageIsNotAlsoRemoved() {
        apply(true, 0, eb("Golf rounds", BenefitCategory.GOLF, "4", "d"), fee("1"));
        ExtractedBenefit ended = new ExtractedBenefit("IndusInd Legend", "Legend", "Golf rounds", BenefitCategory.GOLF, "d", "4",
            null, null, null, null, null, null, null, null, null, null, null, VerificationStatus.DISCONTINUED, "quote of enough length here", null);
        apply(true, 7, ended, fee("1"));
        apply(true, 14, fee("1"));
        apply(true, 21, fee("1"));

        assertThat(history()).extracting(CardBenefitVersion::getChangeType).doesNotContain(BenefitChangeType.REMOVED);
    }

    @Test
    void aBenefitFirstSeenAlreadyDiscontinuedIsRecordedButNotAnnounced() {
        ExtractedBenefit ended = new ExtractedBenefit("IndusInd Legend", "Legend", "Old offer", BenefitCategory.PARTNER_OFFER, "d", null,
            null, null, null, null, null, null, null, null, null, null, null, VerificationStatus.DISCONTINUED, "quote of enough length here", null);

        DetectionResult r = apply(true, 0, ended);

        assertThat(r.materialEvents()).isEmpty();
        assertThat(history().getFirst().getChangeType()).isEqualTo(BenefitChangeType.DISCONTINUED);
    }

    @Test
    void verificationStatusChangesBetweenVerifiedAndPartialAreNotMaterial() {
        apply(true, 0, lounge("2 per quarter"));
        ExtractedBenefit partial = new ExtractedBenefit("IndusInd Legend", "Legend", "Domestic lounge access", BenefitCategory.LOUNGE,
            "Complimentary access to domestic airport lounges.", "2 per quarter", null, null, null, null, null, null, null,
            null, null, null, null, VerificationStatus.PARTIAL, "quote of enough length here", "sources differ");

        DetectionResult r = apply(true, 7, partial);

        assertThat(r.changed).isEqualTo(1);
        assertThat(r.materialEvents()).isEmpty();
        assertThat(byName("Domestic lounge access").getConflictNote()).isEqualTo("sources differ");
    }

    @Test
    void productsDoNotInterfereWithEachOther() {
        apply(true, 0, lounge("2 per quarter"), fee("1"));
        CardProduct tiger = CardProductRegistry.byKey("INDUSIND_TIGER").orElseThrow();

        detector.apply(tiger, List.of(lounge("4 per year")), true, 8L, t0.plusSeconds(86400));

        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2);
        assertThat(benefits.findByProductKey("INDUSIND_TIGER")).singleElement()
            .satisfies(b -> assertThat(b.getBenefitValue()).isEqualTo("4 per year"));
    }

    private CardBenefit byName(String name) {
        return benefits.findByProductKey("INDUSIND_LEGEND").stream().filter(b -> b.getBenefitName().equals(name)).findFirst().orElseThrow();
    }
}
