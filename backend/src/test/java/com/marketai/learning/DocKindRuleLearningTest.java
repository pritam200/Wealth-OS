package com.marketai.learning;

import com.marketai.ai.intel.EmailIntelResult;
import com.marketai.ai.intel.EmailIntelType;
import com.marketai.ai.review.dto.ReviewDecisionRequest;
import com.marketai.ai.review.entity.EmailReviewItem;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** "This is not a transaction", said enough times about one kind of email, is remembered and applied before reading. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DocKindRuleLearningTest {

    static final String SENDER = "Acme Bank <alerts@mail.acmebank.in>";
    static final String UNREADABLE = "No readable payee could be determined for this transaction.";

    @Autowired private UserRepository users;
    @Autowired private DocKindRuleService docKinds;
    @Autowired private ReviewLearningService learning;
    @Autowired private EmailReviewService reviewService;
    @Autowired private EmailReviewItemRepository items;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("dockind-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private EmailReviewItem item(long id, String subject, String reason) {
        return EmailReviewItem.builder().id(id).userId(user.getId()).sender(SENDER).subject(subject)
            .proposedType("OTHER_EXPENSE").reviewReason(reason).build();
    }

    private static ReviewDecisionRequest reject(boolean notATransaction) {
        ReviewDecisionRequest r = new ReviewDecisionRequest();
        r.setDecision("REJECT");
        r.setNotATransaction(notATransaction ? Boolean.TRUE : null);
        return r;
    }

    @Test
    @DisplayName("one plain rejection is not a rule; the second, of the same kind of email, is")
    void needsTwoRejections() {
        learning.afterDecision(user.getId(), item(1, "Your e-statement for Oct 2026", UNREADABLE), "REJECT", reject(false), null);
        assertThat(docKinds.reasonFor(user.getId(), SENDER, "Your e-statement for Nov 2026")).isEmpty();

        learning.afterDecision(user.getId(), item(2, "Your e-statement for Nov 2026", UNREADABLE), "REJECT", reject(false), null);
        assertThat(docKinds.reasonFor(user.getId(), SENDER, "Your e-statement for Dec 2026"))
            .hasValueSatisfying(r -> assertThat(r).contains("Learned from your earlier answer (document rule #").contains("not a transaction"));
        assertThat(docKinds.reasonFor(user.getId(), SENDER, "Payment received")).as("another kind of email").isEmpty();
        assertThat(docKinds.reasonFor(user.getId() + 1, SENDER, "Your e-statement for Dec 2026")).as("another user").isEmpty();
    }

    @Test
    @DisplayName("saying so explicitly makes one rejection a rule")
    void explicitRuleAppliesAtOnce() {
        learning.afterDecision(user.getId(), item(1, "Newsletter for Oct 2026", UNREADABLE), "REJECT", reject(true), null);
        assertThat(docKinds.reasonFor(user.getId(), SENDER, "Newsletter for Nov 2026")).isPresent();
    }

    @Test
    @DisplayName("a rejected duplicate or an unverified sender never teaches that its kind of mail is not a transaction")
    void unsafeRejectionsTeachNothing() {
        learning.afterDecision(user.getId(), item(1, "Payment of Rs 500", "Already recorded as an identical transaction"), "REJECT", reject(false), null);
        learning.afterDecision(user.getId(), item(2, "Payment of Rs 600", "Already recorded as an identical transaction"), "REJECT", reject(false), null);
        learning.afterDecision(user.getId(), item(3, "Payment of Rs 700", "The sender could not be verified"), "REJECT", reject(false), null);
        learning.afterDecision(user.getId(), item(4, "Payment of Rs 800", "The sender could not be verified"), "REJECT", reject(false), null);
        assertThat(docKinds.list(user.getId())).isEmpty();
    }

    @Test
    @DisplayName("a learned rule skips the email before the model reads it, and forgetting it reads mail again")
    void ruleSkipsReadingAndRevokes() throws Exception {
        learning.afterDecision(user.getId(), item(1, "Newsletter for Oct 2026", UNREADABLE), "REJECT", reject(true), null);
        ParserHarness h = new ParserHarness(user.getId()).with("docKindRules", docKinds);

        var skipped = h.run(SENDER, "Newsletter for Nov 2026", "Rs 500 debited from your account on 10-11-2026", "{}");
        assertThat(skipped.getOutcome()).isEqualTo(com.marketai.gmail.service.EmailLLMParserService.Outcome.NOT_FINANCIAL);
        assertThat(skipped.getDetail()).contains("document rule #");
        verify(h.llm, never()).complete(any(), any(), anyString());

        Long id = docKinds.list(user.getId()).get(0).getId();
        assertThat(docKinds.setStatus(user.getId(), id, LearningStatus.REVOKED)).isTrue();
        h.run(SENDER, "Newsletter for Dec 2026", "Rs 500 debited from your account on 10-12-2026", "{}");
        verify(h.llm).complete(any(), any(), anyString());
    }

    @Test
    @DisplayName("deciding through the review service learns, and an answer a rule took itself does not count")
    void decideTeachesButRuleDecisionsDoNot() {
        for (int i = 1; i <= 2; i++) {
            reviewService.enqueue(user.getId(), "m" + i, 0, SENDER, "Your e-statement for Oct 2026 #" + i,
                EmailIntelResult.builder().outcome(EmailIntelResult.Outcome.REVIEW_REQUIRED).type(EmailIntelType.UNKNOWN)
                    .reviewReason(UNREADABLE).build());
        }
        var pending = reviewService.listPending(user.getId());
        assertThat(pending).hasSize(2);

        ReviewDecisionRequest byRule = reject(false);
        byRule.setNote("Decided like the earlier reject of the same kind from this sender.");
        reviewService.decide(user, pending.get(0).getId(), byRule);
        assertThat(docKinds.list(user.getId())).as("a rule's own decision is not a fresh answer").isEmpty();

        reviewService.decide(user, pending.get(1).getId(), reject(false));
        assertThat(docKinds.list(user.getId())).hasSize(1);
        assertThat(docKinds.list(user.getId()).get(0).getSourceReviewItemId()).isEqualTo(pending.get(1).getId());
        assertThat(items.findById(pending.get(1).getId()).orElseThrow().getStatus()).isEqualTo(ReviewStatus.REJECTED);
    }

    @Test
    @DisplayName("a statement kind is kept apart from a not-a-transaction kind")
    void statementOnlyKind() {
        EmailReviewItem statement = item(1, "Statement of account for Oct 2026", UNREADABLE);
        statement.setProposedType("STATEMENT_ONLY");
        learning.afterDecision(user.getId(), statement, "REJECT", reject(true), null);
        assertThat(docKinds.ruleFor(user.getId(), SENDER, "Statement of account for Nov 2026").orElseThrow().getDocKind())
            .isEqualTo(DocKindRule.Kind.STATEMENT_ONLY);
    }
}
