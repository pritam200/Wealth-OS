package com.marketai.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.prompt.PromptLibrary;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Confirmed readings, kept masked: at most three go to the extractor, and all of them replay as regression fixtures. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ExtractionExampleTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String SENDER = "Acme Bank <alerts@mail.acmebank.in>";
    static final String SUBJECT = "Account activity for 12 Nov 2026";

    @Autowired private UserRepository users;
    @Autowired private ExtractionExampleService examples;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("example-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private EmailReviewItem item(long id, String subject, String evidence, String amount) {
        String fields = "{\"instrument_type\":\"BANK\",\"transaction_type\":\"DEBIT\",\"merchant\":\"Swiggy\",\"amount_inr\":" + amount
            + ",\"transaction_date\":\"2026-11-19\",\"folio_number\":\"123456789\",\"learned_rules\":[3],\"evidence\":\"" + evidence + "\"}";
        return EmailReviewItem.builder().id(id).userId(user.getId()).sender(SENDER).subject(subject).evidence(evidence)
            .extractedFields(fields).build();
    }

    private static ReviewDecisionRequest corrected(String amount) {
        ReviewDecisionRequest r = new ReviewDecisionRequest();
        r.setDecision("EDIT");
        r.setCorrectedAmount(new BigDecimal(amount));
        return r;
    }

    @Test
    @DisplayName("the stored line hides account numbers and references but keeps the figures a reading is about")
    void storedExamplesAreMasked() throws Exception {
        String evidence = "Rs 349.00 debited from A/c 50100123456789 on 19-11-2026 to swiggy@icici UTR 123456789012 mail me@example.com";
        assertThat(examples.record(user.getId(), item(1, SUBJECT, evidence, "9999"), corrected("349.00"), ExtractionExample.USER_EDIT)).isTrue();

        ExtractionExample e = examples.list(user.getId()).get(0);
        assertThat(e.getInputText()).contains("349.00", "19-11-2026").contains("••••6789")
            .doesNotContain("50100123456789").doesNotContain("123456789012").doesNotContain("me@example.com");
        JsonNode expected = JSON.readTree(e.getExpectedJson());
        assertThat(expected.get("amount_inr").decimalValue()).as("the corrected figure, not the model's").isEqualByComparingTo("349.00");
        assertThat(expected.get("evidence").asText()).doesNotContain("50100123456789");
        assertThat(expected.get("folio_number").asText()).isEqualTo("••••6789");
        assertThat(expected.has("learned_rules")).isFalse();
        assertThat(e.getSource()).isEqualTo("USER_EDIT");
        assertThat(e.getSourceReviewItemId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("an example is stored once, and an item with no source line stores none")
    void deduplicatesAndNeedsEvidence() {
        String evidence = "Rs 349.00 debited on 19-11-2026 to Swiggy";
        assertThat(examples.record(user.getId(), item(1, SUBJECT, evidence, "9999"), corrected("349.00"), ExtractionExample.USER_EDIT)).isTrue();
        assertThat(examples.record(user.getId(), item(2, SUBJECT, evidence, "9999"), corrected("349.00"), ExtractionExample.USER_EDIT)).isFalse();
        assertThat(examples.record(user.getId(), item(3, SUBJECT, "", "9999"), corrected("349.00"), ExtractionExample.USER_EDIT)).isFalse();
        assertThat(examples.list(user.getId())).hasSize(1);
    }

    @Test
    @DisplayName("at most three examples reach the prompt, newest first, and only for that sender template")
    void promptGetsAtMostThree() {
        for (int i = 1; i <= 5; i++) {
            examples.record(user.getId(), item(i, SUBJECT, "Rs " + (100 + i) + ".00 debited on 19-11-2026 to Swiggy " + i, "9999"),
                corrected((100 + i) + ".00"), ExtractionExample.USER_EDIT);
        }
        String block = examples.promptBlock(user.getId(), SENDER, "Account activity for 30 Nov 2026");
        assertThat(block.split("Example line:", -1)).hasSize(4);
        assertThat(block).contains("Rs 105.00", "Rs 104.00", "Rs 103.00").doesNotContain("Rs 102.00").contains("Example output:");

        assertThat(examples.promptBlock(user.getId(), SENDER, "A different kind of email")).isEmpty();
        assertThat(examples.promptBlock(user.getId(), "x@other.com", SUBJECT)).isEmpty();
        assertThat(examples.promptBlock(user.getId() + 1, SENDER, SUBJECT)).isEmpty();
    }

    @Test
    @DisplayName("the extractor's instructions carry the examples for its template, and only for it")
    void parserInjectsExamples() throws Exception {
        examples.record(user.getId(), item(1, SUBJECT, "Rs 349.00 debited on 19-11-2026 to Swiggy", "9999"), corrected("349.00"), ExtractionExample.USER_EDIT);
        String line = "Rs 50.00 debited on 20-11-2026 to Tea";
        String tea = "{\"instrument_type\":\"BANK\",\"transaction_type\":\"DEBIT\",\"merchant\":\"Tea\",\"amount_inr\":50,"
            + "\"transaction_date\":\"2026-11-20\",\"evidence\":\"" + line + "\"}";

        ParserHarness plain = new ParserHarness(user.getId()).with("exampleService", examples);
        plain.run("Other <alerts@mail.otherbank.in>", SUBJECT, line, tea);
        assertThat(plain.lastPrompt().system()).isEqualTo(PromptLibrary.TRANSACTION_EXTRACTION.system());

        ParserHarness learned = new ParserHarness(user.getId()).with("exampleService", examples);
        learned.run(SENDER, "Account activity for 20 Nov 2026", line, tea);
        assertThat(learned.lastPrompt().system()).startsWith(PromptLibrary.TRANSACTION_EXTRACTION.system())
            .contains("Example line: Rs 349.00 debited on 19-11-2026 to Swiggy").contains("\"amount_inr\":349.00");
        assertThat(learned.lastPrompt().id()).isEqualTo(PromptLibrary.TRANSACTION_EXTRACTION.id());
    }

    @Test
    @DisplayName("a forgotten example leaves the prompt")
    void revokedExampleIsNotInjected() {
        examples.record(user.getId(), item(1, SUBJECT, "Rs 349.00 debited on 19-11-2026 to Swiggy", "9999"), corrected("349.00"), ExtractionExample.USER_EDIT);
        assertThat(examples.setStatus(user.getId(), examples.list(user.getId()).get(0).getId(), LearningStatus.REVOKED)).isTrue();
        assertThat(examples.promptBlock(user.getId(), SENDER, SUBJECT)).isEmpty();
        assertThat(examples.export(user.getId())).isEmpty();
    }

    @Test
    @DisplayName("exported examples replay: the corrected JSON passes today's checks on its own masked line")
    void exportReplays() throws Exception {
        examples.record(user.getId(), item(1, SUBJECT, "Rs 349.00 debited from A/c XX3801 on 19-11-2026 to VPA swiggy@icici Swiggy", "9999"),
            corrected("349.00"), ExtractionExample.USER_EDIT);

        List<ExtractionExampleService.Fixture> fixtures = examples.export(user.getId());
        assertThat(fixtures).hasSize(1);
        for (var f : fixtures) ExampleReplay.replay(user.getId(), f);
    }

    @Test
    @DisplayName("every fixture checked into the repository replays")
    void checkedInFixturesReplay() throws Exception {
        JsonNode all = JSON.readTree(new ClassPathResource("fixtures/learning/extraction-examples.json").getInputStream());
        assertThat(all.size()).isGreaterThan(0);
        for (JsonNode f : all) {
            ExampleReplay.replay(user.getId(), new ExtractionExampleService.Fixture(f.get("senderDomain").asText(),
                f.get("subjectShape").asText(), f.get("input").asText(), f.get("expected").toString(), f.get("source").asText()));
        }
    }
}
