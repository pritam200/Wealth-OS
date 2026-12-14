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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** One failure that repeats for one sender template waits as one item, not one per email. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ParserGapCollapseTest {

    static final String SENDER = "Acme Bank <alerts@mail.acmebank.in>";

    @Autowired private UserRepository users;
    @Autowired private EmailReviewService review;
    @Autowired private EmailReviewItemRepository items;
    @Autowired private ParserGapService gaps;

    private User user;

    @BeforeEach
    void fixture() {
        user = users.save(User.builder().email("gap-" + System.nanoTime() + "@test.local").password("h").name("T").build());
    }

    private void queue(String msg, String sender, String subject, String reason) {
        review.enqueue(user.getId(), msg, 0, sender, subject, EmailIntelResult.builder()
            .outcome(EmailIntelResult.Outcome.REVIEW_REQUIRED).type(EmailIntelType.UNKNOWN).reviewReason(reason)
            .evidence("Rs 100.00 credited to A/c 50100123456789 on 19-11-2026").build());
    }

    private static String notInLine(int amount) {
        return "The amount ₹" + amount + ".00 does not appear in the line it was read from, so it was not trusted.";
    }

    @Test
    @DisplayName("four emails failing the same way become one waiting item and one gap with a count")
    void collapsesRepeats() {
        for (int i = 1; i <= 4; i++) queue("m" + i, SENDER, "Account activity for " + i + " Nov 2026", notInLine(100 * i));

        List<EmailReviewItem> pending = review.listPending(user.getId());
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).getGmailMessageId()).isEqualTo("m1");

        List<EmailReviewItem> grouped = items.findByUserIdAndStatusAndResolutionNoteContaining(user.getId(), ReviewStatus.REJECTED, ParserGapService.NOTE_MARK);
        assertThat(grouped).hasSize(3);
        assertThat(grouped).allSatisfy(i -> assertThat(i.getResolutionNote()).startsWith(EmailReviewService.AUTO_IGNORED)
            .contains("Grouped with item #" + pending.get(0).getId()));

        ParserGap gap = gaps.list(user.getId()).get(0);
        assertThat(gaps.list(user.getId())).hasSize(1);
        assertThat(gap.getOpenCount()).isEqualTo(4);
        assertThat(gap.getReasonCode()).isEqualTo("AMOUNT_NOT_IN_LINE");
        assertThat(gap.getSample()).as("account numbers are masked, last four kept").contains("••••6789").doesNotContain("50100123456789");
        assertThat(gap.getStatus()).isEqualTo(ParserGap.Status.OPEN);
    }

    @Test
    @DisplayName("reading the same email again neither adds to the count nor queues it twice")
    void sameEmailIsCountedOnce() {
        queue("m1", SENDER, "Account activity for 1 Nov 2026", notInLine(100));
        queue("m2", SENDER, "Account activity for 2 Nov 2026", notInLine(200));
        queue("m2", SENDER, "Account activity for 2 Nov 2026", notInLine(200));
        queue("m1", SENDER, "Account activity for 1 Nov 2026", notInLine(100));

        assertThat(gaps.list(user.getId()).get(0).getOpenCount()).isEqualTo(2);
        assertThat(review.listPending(user.getId())).hasSize(1);
    }

    @Test
    @DisplayName("failures that differ by sender template, or by reason that is not about the template, are not grouped")
    void differentFailuresAreNotGrouped() {
        queue("m1", SENDER, "Account activity for 1 Nov 2026", notInLine(100));
        queue("m2", "Other <alerts@mail.otherbank.in>", "Account activity for 2 Nov 2026", notInLine(200));
        queue("m3", SENDER, "Something else entirely", notInLine(300));
        queue("m4", SENDER, "Account activity for 4 Nov 2026", "The scheme could not be matched to an AMFI fund.");
        queue("m5", SENDER, "Account activity for 5 Nov 2026", "The scheme could not be matched to an AMFI fund.");

        assertThat(review.listPending(user.getId())).hasSize(5);
        assertThat(gaps.list(user.getId())).hasSize(3);
    }

    @Test
    @DisplayName("deciding the waiting item settles the gap, so the grouped ones can be read again; a later failure starts a new gap")
    void decisionSettlesTheGap() {
        for (int i = 1; i <= 3; i++) queue("m" + i, SENDER, "Account activity for " + i + " Nov 2026", notInLine(100 * i));
        EmailReviewItem rep = review.listPending(user.getId()).get(0);
        String note = items.findByUserIdAndStatusAndResolutionNoteContaining(user.getId(), ReviewStatus.REJECTED, ParserGapService.NOTE_MARK)
            .get(0).getResolutionNote();
        assertThat(gaps.isSettled(user.getId(), note)).isFalse();

        ReviewDecisionRequest req = new ReviewDecisionRequest();
        req.setDecision("REJECT");
        review.decide(user, rep.getId(), req);

        assertThat(gaps.isSettled(user.getId(), note)).isTrue();
        assertThat(gaps.list(user.getId()).get(0).getStatus()).isEqualTo(ParserGap.Status.RESOLVED);

        queue("m9", SENDER, "Account activity for 9 Nov 2026", notInLine(900));
        ParserGap gap = gaps.list(user.getId()).get(0);
        assertThat(gap.getStatus()).isEqualTo(ParserGap.Status.OPEN);
        assertThat(gap.getOpenCount()).isEqualTo(1);
        assertThat(review.listPending(user.getId())).hasSize(1);
    }

    @Test
    @DisplayName("the reason's code does not change when its figures or wording around them do")
    void reasonCodeIsStable() {
        assertThat(com.marketai.ai.review.service.ReviewReasonCode.of(notInLine(100)))
            .isEqualTo(com.marketai.ai.review.service.ReviewReasonCode.of(notInLine(98765)))
            .isEqualTo("AMOUNT_NOT_IN_LINE");
        assertThat(com.marketai.ai.review.service.ReviewReasonCode.of("No transaction date could be read for this transaction."))
            .isEqualTo("DATE_NOT_STATED");
        assertThat(com.marketai.ai.review.service.ReviewReasonCode.of("The date 2026-11-19 is not stated in the document, so it was not trusted."))
            .isEqualTo("DATE_NOT_STATED");
    }
}
