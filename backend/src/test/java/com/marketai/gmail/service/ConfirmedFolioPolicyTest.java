package com.marketai.gmail.service;

import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewGroup;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** The "not your holding" policy never closes a redemption for a folio the user confirmed is theirs, and gives back what it closed. */
@SpringBootTest(properties = "app.mf.own-folio-suffixes=4720")
@ActiveProfiles("test")
@Transactional
class ConfirmedFolioPolicyTest {

    static final String REASON = "Redemption of 73.307 units of 'SBI Focused Fund' has no matching holding — import the purchase history first.";

    @Autowired private UserRepository users;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private EmailReviewService review;
    @Autowired private ReviewReevaluationService reevaluation;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("folio-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private EmailReviewItem item(String msg, String folio, ReviewStatus status, String note) {
        return items.save(EmailReviewItem.builder().userId(user.getId()).gmailMessageId(msg).itemIndex(0).sender("SBI Mutual Fund <donotreply@sbimf.com>")
            .subject("Redemption of units").proposedType("UNKNOWN").reviewReason(REASON).status(status).resolutionNote(note)
            .extractedFields("{\"instrument_type\":\"MF\",\"transaction_type\":\"REDEMPTION\",\"scheme_name\":\"SBI Focused Fund\",\"folio_number\":\""
                + folio + "\",\"units\":73.307,\"transaction_date\":\"2026-11-17\"}").build());
    }

    @Test
    @DisplayName("a folio ending 4720 is not closed as not-your-holding; another folio's identical redemption is")
    void policySkipsTheConfirmedFolio() {
        EmailReviewItem mine = item("m1", "XXXXX4720", ReviewStatus.PENDING, null);
        EmailReviewItem other = item("m2", "XXXXX1111", ReviewStatus.PENDING, null);

        assertThat(reevaluation.policyCloseReason(mine, ReviewGroup.of(REASON))).isEmpty();
        assertThat(reevaluation.policyCloseReason(other, ReviewGroup.of(REASON))).hasValueSatisfying(r -> assertThat(r).startsWith("not your holding"));
    }

    @Test
    @DisplayName("an item the policy closed earlier for the confirmed folio is reopened through the review service, and others stay closed")
    void reopensEarlierClosures() {
        EmailReviewItem mine = item("m1", "XXXXX4720", ReviewStatus.REJECTED, ReviewReevaluationService.NOT_YOUR_HOLDING + " — no position");
        EmailReviewItem other = item("m2", "XXXXX1111", ReviewStatus.REJECTED, ReviewReevaluationService.NOT_YOUR_HOLDING + " — no position");
        EmailReviewItem decidedByPerson = item("m3", "XXXXX4720", ReviewStatus.REJECTED, "Not a transaction (my note)");

        assertThat(reevaluation.reopenConfirmedFolioClosures(user)).isEqualTo(1);

        assertThat(items.findById(mine.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.PENDING);
        assertThat(items.findById(mine.getId()).orElseThrow().getResolutionNote()).startsWith("Reopened:").contains("assumed opening");
        assertThat(items.findById(other.getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(items.findById(decidedByPerson.getId()).orElseThrow().getStatus()).as("a person's decision is never reopened").isEqualTo(ReviewStatus.REJECTED);
        assertThat(review.reopenAutoClosed(decidedByPerson, "x")).isFalse();
    }
}
