package com.marketai.ai.review.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewGroupTest {

    @Test
    void groupsFollowTheReasonWording() {
        assertThat(ReviewGroup.of("Cannot sell 25 units of ATHERENERG.NS: only 17 are held.")).isEqualTo(ReviewGroup.MISSING_HISTORY);
        assertThat(ReviewGroup.of("This looks like a duplicate of a transaction already recorded.")).isEqualTo(ReviewGroup.DUPLICATE_SUSPECT);
        assertThat(ReviewGroup.of("No transaction date could be read for this transaction.")).isEqualTo(ReviewGroup.NEEDS_DETAILS);
        assertThat(ReviewGroup.of("The sender could not be verified — the display name claims CAMS.")).isEqualTo(ReviewGroup.UNVERIFIED_SENDER);
        assertThat(ReviewGroup.of("Could not be saved automatically (Unable to rollback against JDBC Connection) — accept to retry."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("The extractor was unavailable for the email, so it was left unprocessed — it will be retried on the next sync."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("Order confirmation for 'X Fund' (₹40000): the units and NAV are not known until the units are allotted."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("₹7000.0 arrived on 2026-11-20 from one of your own accounts, but the matching outgoing transfer isn't recorded. Nothing was booked — it is not income."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("HDFC MF SIP — scheme unverified: 3 debits (₹25000 in all) from bank account ending 2548 went to the fund house with no scheme named. They are counted as invested cash in transit and close by themselves when a CAS or allotment names the scheme."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("A refund of an earlier purchase — not income. (₹44570.0)"))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("A refund of ₹500.0 from Acme on 2026-10-12 matches no purchase from Acme of at least that amount in the previous 120 days, so it was not booked."))
            .isEqualTo(ReviewGroup.RETRY_PENDING);
        assertThat(ReviewGroup.of("Something nobody anticipated")).isEqualTo(ReviewGroup.OTHER);
        assertThat(ReviewGroup.of(null)).isEqualTo(ReviewGroup.OTHER);
    }

    @Test
    void reviewItemJsonKeepsItsFieldsAndAddsReviewGroup() throws Exception {
        EmailReviewItem item = EmailReviewItem.builder().id(5L).userId(1L).gmailMessageId("g1").itemIndex(0)
            .sender("a@b.com").subject("s").proposedType("EXPENSE").confidence(new BigDecimal("0.9500"))
            .reviewReason("Cannot sell 25 units of ATHERENERG.NS: only 17 are held.").amount(new BigDecimal("100.00"))
            .transactionDate(LocalDate.of(2026, 11, 19)).parsedPayload("{\"secret\":1}").build();

        JsonNode n = new ObjectMapper().findAndRegisterModules().valueToTree(item);

        assertThat(n.get("reviewGroup").asText()).isEqualTo("MISSING_HISTORY");
        assertThat(n.has("parsedPayload")).isFalse();
        assertThat(n.fieldNames()).toIterable().contains("id", "gmailMessageId", "itemIndex", "sender", "subject",
            "proposedType", "confidence", "reviewReason", "reasoning", "evidence", "extractedFields", "amount",
            "transactionDate", "counterparty", "status", "resolvedAt", "resolutionNote", "createdAt", "reviewGroup");
    }
}
