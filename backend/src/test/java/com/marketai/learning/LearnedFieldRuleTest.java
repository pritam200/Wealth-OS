package com.marketai.learning;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Corrections generalised to the same template: names and kinds after one edit, figures and dates only when sure. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LearnedFieldRuleTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String SENDER = "Acme Bank <alerts@mail.acmebank.in>";
    static final String SUBJECT = "Account activity for 12 Nov 2026";

    @Autowired private UserRepository users;
    @Autowired private LearnedFieldRuleService rules;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("field-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private static String txn(String merchant, String amount, String date, String evidence) {
        return "{\"instrument_type\":\"BANK\",\"transaction_type\":\"CREDIT\",\"merchant\":\"" + merchant + "\",\"amount_inr\":" + amount
            + ",\"transaction_date\":\"" + date + "\",\"evidence\":\"" + evidence + "\"}";
    }

    private EmailReviewItem item(long id, String fields, String evidence) {
        return EmailReviewItem.builder().id(id).userId(user.getId()).sender(SENDER).subject(SUBJECT).proposedType("OTHER_INCOME")
            .evidence(evidence).extractedFields(fields).amount(new BigDecimal("100")).transactionDate(LocalDate.of(2026, 11, 19)).build();
    }

    private static LearnedFieldRuleService.Before before() {
        return new LearnedFieldRuleService.Before(EmailIntelType.OTHER_INCOME, new BigDecimal("100"), LocalDate.of(2026, 11, 19), "ACH D- BD_HDFCMF");
    }

    private static ReviewDecisionRequest edit() {
        ReviewDecisionRequest r = new ReviewDecisionRequest();
        r.setDecision("EDIT");
        return r;
    }

    private ObjectNode node(String json) throws Exception {
        return (ObjectNode) JSON.readTree(json);
    }

    private List<Long> apply(ObjectNode n) {
        return rules.apply(user.getId(), SENDER, "Account activity for 20 Nov 2026", n, "", d -> true);
    }

    @Test
    @DisplayName("a merchant name corrected once is applied to the next email of that template, and not to another sender")
    void merchantAfterOneEdit() throws Exception {
        String line = "19-11-2026 NEFT CR 5122.51 ACH D- BD_HDFCMF";
        ReviewDecisionRequest req = edit();
        req.setCorrectedCounterparty("HDFC Mutual Fund");
        var learned = rules.learnFromEdit(user.getId(), item(1, txn("ACH D- BD_HDFCMF", "5122.51", "2026-11-19", line), line), before(), req, false);
        assertThat(learned).hasSize(1);
        assertThat(learned.get(0).getConfirmCount()).isEqualTo(1);

        ObjectNode next = node(txn("ach d- bd_hdfcmf", "999.00", "2026-11-26", "26-11-2026 NEFT CR 999.00 ACH D- BD_HDFCMF"));
        assertThat(apply(next)).hasSize(1);
        assertThat(next.get("merchant").asText()).isEqualTo("HDFC Mutual Fund");
        assertThat(next.get("learned_rules")).as("which rule did it, so it can be undone").isNotNull();

        ObjectNode elsewhere = node(txn("ACH D- BD_HDFCMF", "5.00", "2026-11-26", "x 5.00"));
        assertThat(rules.apply(user.getId(), "other@elsewhere.com", SUBJECT, elsewhere, "", d -> true)).isEmpty();
        assertThat(elsewhere.get("merchant").asText()).isEqualTo("ACH D- BD_HDFCMF");
    }

    @Test
    @DisplayName("an amount slot is learned after one edit but only applied after a second consistent one")
    void amountNeedsTwoEdits() throws Exception {
        String line = "19-11-2026 NEFT CR 100.00 5122.51 98765.00";
        ReviewDecisionRequest req = edit();
        req.setCorrectedAmount(new BigDecimal("5122.51"));
        EmailReviewItem first = item(1, txn("Fund", "98765.00", "2026-11-19", line), line);

        var one = rules.learnFromEdit(user.getId(), first, before(), req, false);
        assertThat(one).hasSize(1);
        assertThat(one.get(0).getSlotIndex()).isEqualTo(1);
        ObjectNode afterOne = node(txn("Fund", "98765.00", "2026-11-26", "26-11-2026 NEFT CR 100.00 777.00 98765.00"));
        assertThat(apply(afterOne)).as("one edit is not enough for a figure").isEmpty();
        assertThat(afterOne.get("amount_inr").decimalValue()).isEqualByComparingTo("98765.00");

        String line2 = "20-11-2026 NEFT CR 100.00 310.10 98000.00";
        rules.learnFromEdit(user.getId(), item(2, txn("Fund", "98000.00", "2026-11-20", line2), line2), before(),
            correctedAmount("310.10"), false);
        ObjectNode afterTwo = node(txn("Fund", "98765.00", "2026-11-26", "26-11-2026 NEFT CR 100.00 777.00 98765.00"));
        assertThat(apply(afterTwo)).hasSize(1);
        assertThat(afterTwo.get("amount_inr").decimalValue()).isEqualByComparingTo("777.00");

        ObjectNode otherLayout = node(txn("Fund", "98765.00", "2026-11-26", "26-11-2026 NEFT CR 777.00"));
        assertThat(apply(otherLayout)).as("a line laid out differently is a different question").isEmpty();
    }

    private static ReviewDecisionRequest correctedAmount(String v) {
        ReviewDecisionRequest r = edit();
        r.setCorrectedAmount(new BigDecimal(v));
        return r;
    }

    @Test
    @DisplayName("an explicit 'always do this' makes a figure rule apply at once")
    void explicitAmountRule() throws Exception {
        String line = "19-11-2026 NEFT CR 100.00 5122.51 98765.00";
        rules.learnFromEdit(user.getId(), item(1, txn("Fund", "98765.00", "2026-11-19", line), line), before(), correctedAmount("5122.51"), true);
        ObjectNode next = node(txn("Fund", "98765.00", "2026-11-26", "26-11-2026 NEFT CR 100.00 777.00 98765.00"));
        assertThat(apply(next)).hasSize(1);
        assertThat(next.get("amount_inr").decimalValue()).isEqualByComparingTo("777.00");
    }

    @Test
    @DisplayName("an edited figure that is on no slot of its line teaches nothing")
    void ambiguousSignalIsNotLearned() {
        String line = "19-11-2026 NEFT CR 100.00 98765.00";
        var learned = rules.learnFromEdit(user.getId(), item(1, txn("Fund", "98765.00", "2026-11-19", line), line), before(),
            correctedAmount("123.45"), true);
        assertThat(learned).isEmpty();
    }

    @Test
    @DisplayName("a sub-type the person changed the classification to is learned for that template")
    void subTypeFromReclassification() throws Exception {
        String line = "Rs 250.00 credited on 19-11-2026 Amazon";
        ReviewDecisionRequest req = edit();
        req.setCorrectedType("REFUND");
        rules.learnFromEdit(user.getId(), item(1, txn("Amazon", "250.00", "2026-11-19", line), line), before(), req, false);

        ObjectNode next = node(txn("Amazon", "90.00", "2026-11-26", "Rs 90.00 credited on 26-11-2026 Amazon"));
        assertThat(apply(next)).hasSize(1);
        assertThat(next.get("sub_type").asText()).isEqualTo("REFUND");
    }

    @Test
    @DisplayName("a header date a person picked once dates the rows of that statement, marked as derived")
    void headerDateAfterOneConfirmation() throws Exception {
        String source = "Statement Date: 30-Nov-2026\nStatement Period: 01-Nov-2026 to 30-Nov-2026\n12 Rs 500.00 Dr Coffee";
        ObjectNode t = node(txn("Coffee", "500.00", "2026-01-01", "12 Rs 500.00 Dr Coffee"));
        LearnedFieldRuleService.attachHeaderDates(t, source);
        assertThat(t.get(LearnedFieldRuleService.HEADER_DATES_FIELD)).hasSize(3);

        EmailReviewItem it = item(1, t.toString(), "12 Rs 500.00 Dr Coffee");
        ReviewDecisionRequest req = edit();
        req.setCorrectedDate(LocalDate.of(2026, 11, 30));
        var learned = rules.learnFromEdit(user.getId(), it, new LearnedFieldRuleService.Before(EmailIntelType.OTHER_EXPENSE, null, null, null), req, false);
        assertThat(learned).hasSize(1);
        assertThat(learned.get(0).getDerivation()).isEqualTo("HEADER_DATE");
        assertThat(learned.get(0).getToValue()).isEqualTo("STATEMENT_DATE");

        ObjectNode row = node(txn("Tea", "40.00", "2026-01-01", "14 Rs 40.00 Dr Tea"));
        List<Long> applied = rules.apply(user.getId(), SENDER, SUBJECT, row, source, d -> false);
        assertThat(applied).hasSize(1);
        assertThat(row.get("transaction_date").asText()).isEqualTo("2026-11-30");
        assertThat(row.get("date_derived").asBoolean()).isTrue();

        ObjectNode supported = node(txn("Tea", "40.00", "2026-11-14", "14-11-2026 Rs 40.00 Dr Tea"));
        assertThat(rules.apply(user.getId(), SENDER, SUBJECT, supported, source, d -> true)).as("a date the line supports is left alone").isEmpty();
    }

    @Test
    @DisplayName("a forgotten rule stops applying")
    void revoked() throws Exception {
        String line = "19-11-2026 NEFT CR 5122.51 ACH D- BD_HDFCMF";
        ReviewDecisionRequest req = edit();
        req.setCorrectedCounterparty("HDFC Mutual Fund");
        var learned = rules.learnFromEdit(user.getId(), item(1, txn("ACH D- BD_HDFCMF", "5122.51", "2026-11-19", line), line), before(), req, false);
        assertThat(rules.setStatus(user.getId(), learned.get(0).getId(), LearningStatus.REVOKED)).isTrue();

        ObjectNode next = node(txn("ACH D- BD_HDFCMF", "9.00", "2026-11-26", "x 9.00"));
        assertThat(apply(next)).isEmpty();
        JsonNode merchant = next.get("merchant");
        assertThat(merchant.asText()).isEqualTo("ACH D- BD_HDFCMF");
    }

    @Test
    @DisplayName("the parser applies a learned correction before its checks, so the corrected line passes")
    void parserAppliesRules() throws Exception {
        String line = "19-11-2026 NEFT CR 100.00 5122.51 98765.00";
        rules.learnFromEdit(user.getId(), item(1, txn("Fund", "98765.00", "2026-11-19", line), line), before(), correctedAmount("5122.51"), true);

        ParserHarness h = new ParserHarness(user.getId()).with("fieldRuleService", rules);
        String evidence = "26-11-2026 NEFT CR 100.00 777.00 98765.00";
        h.run(SENDER, SUBJECT, "Account activity\n" + evidence + "\n", txn("Fund", "98765.00", "2026-11-26", evidence));
        var booked = h.booked();
        assertThat(booked).isNotNull();
        assertThat(booked.getAmount()).isEqualByComparingTo("777.00");
    }
}
