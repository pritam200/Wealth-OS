package com.marketai.learning;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Remembers that a kind of email is not a transaction. One rejection teaches the rule only when the person said
 * so explicitly ("not a transaction, ever"); otherwise it takes {@value #CONFIRMATIONS_NEEDED} rejections of the same
 * template, because a rejection can also mean "this one was a duplicate" and must not hide the next real payment.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DocKindRuleService {

    public static final int CONFIRMATIONS_NEEDED = 2;

    /** The wording items closed by a rule carry, so the screen can badge them and offer the undo. */
    public static final String LEARNED_NOTE = "Learned from your earlier answer (document rule #";

    private final DocKindRuleRepository repo;

    @Transactional
    public Optional<DocKindRule> learn(Long userId, String sender, String subject, DocKindRule.Kind kind, Long sourceItemId, boolean explicit) {
        String domain = TemplateShape.domain(sender);
        String shape = TemplateShape.subject(subject);
        if (userId == null || domain.isEmpty() || shape.isEmpty()) return Optional.empty();
        LocalDateTime now = LocalDateTime.now();
        DocKindRule r = repo.findByUserIdAndSenderDomainAndSubjectShape(userId, domain, shape).orElse(null);
        if (r == null) {
            r = DocKindRule.builder().userId(userId).senderDomain(domain).subjectShape(shape).docKind(kind).sourceReviewItemId(sourceItemId)
                .confirmCount(1).explicitRule(explicit).status(LearningStatus.ACTIVE).createdAt(now).updatedAt(now).build();
        } else {
            if (r.getDocKind() == kind) r.setConfirmCount(r.getConfirmCount() + 1);
            else { r.setDocKind(kind); r.setConfirmCount(1); r.setExplicitRule(false); }
            r.setExplicitRule(r.isExplicitRule() || explicit);
            r.setStatus(LearningStatus.ACTIVE);
            r.setUpdatedAt(now);
        }
        return Optional.of(repo.save(r));
    }

    /** The rule that says this sender's mail of this subject shape books nothing, when one applies. */
    public Optional<DocKindRule> ruleFor(Long userId, String sender, String subject) {
        if (userId == null) return Optional.empty();
        String domain = TemplateShape.domain(sender);
        String shape = TemplateShape.subject(subject);
        if (domain.isEmpty() || shape.isEmpty()) return Optional.empty();
        return repo.findByUserIdAndSenderDomainAndSubjectShape(userId, domain, shape).filter(DocKindRule::applies);
    }

    /** Why the email is skipped, or empty when no learned rule covers it. */
    public Optional<String> reasonFor(Long userId, String sender, String subject) {
        return ruleFor(userId, sender, subject).map(r -> LEARNED_NOTE + r.getId() + "): you told the importer that "
            + (r.getDocKind() == DocKindRule.Kind.STATEMENT_ONLY ? "a statement like this books nothing by itself" : "mail like this is not a transaction")
            + ". Forget that rule to read it again.");
    }

    /** Whether the rule a closed item names still applies; a rule that no longer exists does not. */
    public boolean stillApplies(Long userId, Long id) {
        return repo.findByIdAndUserId(id, userId).map(DocKindRule::applies).orElse(false);
    }

    public List<DocKindRule> list(Long userId) { return repo.findByUserIdOrderByUpdatedAtDesc(userId); }

    @Transactional
    public boolean setStatus(Long userId, Long id, LearningStatus status) {
        return repo.findByIdAndUserId(id, userId).map(r -> {
            r.setStatus(status);
            r.setUpdatedAt(LocalDateTime.now());
            repo.save(r);
            return true;
        }).orElse(false);
    }
}
