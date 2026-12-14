package com.marketai.gmail.service;

import com.marketai.ai.intel.EmailIntelResult;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.entity.ReviewStatus;
import com.marketai.ai.review.repository.EmailReviewItemRepository;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.learning.DocKindRule;
import com.marketai.learning.DocKindRuleService;
import com.marketai.learning.LearningStatus;
import com.marketai.learning.ParserGapService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** The queue is read again under what has been learned: closed by a rule, and given back when the rule is forgotten. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LearningReevaluationTest {

    static final String SENDER = "Acme Bank <alerts@mail.acmebank.in>";
    static final String UNREADABLE = "No readable payee could be determined for this transaction.";

    @Autowired private UserRepository users;
    @Autowired private EmailReviewService review;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private ReviewReevaluationService reevaluation;
    @Autowired private DocKindRuleService docKinds;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("reeval-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private void queue(String msg, String subject, String reason) {
        review.enqueue(user.getId(), msg, 0, SENDER, subject, EmailIntelResult.builder()
            .outcome(EmailIntelResult.Outcome.REVIEW_REQUIRED).type(EmailIntelType.UNKNOWN).reviewReason(reason)
            .evidence("Rs 100.00 credited on 19-11-2026").build());
    }

    @Test
    @DisplayName("a learned rule closes the waiting mail of its kind with a reason that names the rule, and forgetting it gives the mail back")
    void ruleClosesAndForgettingReopens() {
        queue("m1", "Newsletter for Nov 2026", UNREADABLE);
        queue("m2", "Account activity for Nov 2026", UNREADABLE);
        DocKindRule rule = docKinds.learn(user.getId(), SENDER, "Newsletter for Oct 2026", DocKindRule.Kind.NOT_A_TRANSACTION, 1L, true).orElseThrow();

        reevaluation.run(user);

        EmailReviewItem closed = items.findByUserIdAndGmailMessageIdAndItemIndex(user.getId(), "m1", 0).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(closed.getResolutionNote()).startsWith(EmailReviewService.AUTO_IGNORED)
            .contains("Learned from your earlier answer (document rule #" + rule.getId() + ")");
        assertThat(items.findByUserIdAndGmailMessageIdAndItemIndex(user.getId(), "m2", 0).orElseThrow().getStatus())
            .as("another kind of mail stays").isEqualTo(ReviewStatus.PENDING);

        assertThat(reevaluation.reopenWithdrawnClosures(user)).as("the rule still holds").isZero();

        docKinds.setStatus(user.getId(), rule.getId(), LearningStatus.REVOKED);
        assertThat(reevaluation.reopenWithdrawnClosures(user)).isEqualTo(1);
        EmailReviewItem back = items.findByUserIdAndGmailMessageIdAndItemIndex(user.getId(), "m1", 0).orElseThrow();
        assertThat(back.getStatus()).isEqualTo(ReviewStatus.PENDING);
        assertThat(back.getResolutionNote()).startsWith("Reopened:");
    }

    @Test
    @DisplayName("what a person decided is never reopened by a forgotten rule")
    void personsDecisionStays() {
        queue("m1", "Newsletter for Nov 2026", UNREADABLE);
        Long id = review.listPending(user.getId()).get(0).getId();
        ReviewDecisionRequest req = new ReviewDecisionRequest();
        req.setDecision("REJECT");
        req.setNote("document rule #999) mentioned by the person");
        review.decide(user, id, req);

        assertThat(reevaluation.reopenWithdrawnClosures(user)).isZero();
        assertThat(items.findById(id).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
    }

    @Test
    @DisplayName("items grouped under a waiting one come back for a fresh read once that one is decided")
    void groupedItemsComeBack() {
        String reason = "The amount ₹100.00 does not appear in the line it was read from, so it was not trusted.";
        for (int i = 1; i <= 3; i++) queue("m" + i, "Account activity for " + i + " Nov 2026", reason);
        assertThat(review.listPending(user.getId())).hasSize(1);

        assertThat(reevaluation.reopenWithdrawnClosures(user)).as("the waiting item is still undecided").isZero();

        ReviewDecisionRequest req = new ReviewDecisionRequest();
        req.setDecision("REJECT");
        review.decide(user, review.listPending(user.getId()).get(0).getId(), req);

        assertThat(reevaluation.reopenWithdrawnClosures(user)).isEqualTo(2);
        assertThat(review.listPending(user.getId())).hasSize(2);
        assertThat(items.findByUserIdAndStatusAndResolutionNoteContaining(user.getId(), ReviewStatus.REJECTED, ParserGapService.NOTE_MARK)).isEmpty();
    }
}
