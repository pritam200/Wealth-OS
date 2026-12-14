package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * What a person said an email template is: not a transaction, or a statement that books nothing by itself.
 * Learned from a rejection and applied before the email is read, so the same kind of mail never reaches the
 * queue again. Keyed on the sending domain and the shape of the subject.
 */
@Entity
@Table(name = "doc_kind_rules",
       uniqueConstraints = @UniqueConstraint(name = "uk_doc_kind_rule", columnNames = {"user_id", "sender_domain", "subject_shape"}),
       indexes = @Index(name = "idx_doc_kind_rule_user", columnList = "user_id, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class DocKindRule {

    public enum Kind { NOT_A_TRANSACTION, STATEMENT_ONLY }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "sender_domain", nullable = false, length = 120)
    private String senderDomain;

    @Column(name = "subject_shape", nullable = false, length = 200)
    private String subjectShape;

    @Enumerated(EnumType.STRING)
    @Column(name = "doc_kind", nullable = false, length = 30)
    private Kind docKind;

    @Column(name = "source_review_item_id")
    private Long sourceReviewItemId;

    /** How many separate answers agreed. One is enough only when the person said so explicitly. */
    @Column(name = "confirm_count", nullable = false)
    private int confirmCount;

    @Column(name = "explicit_rule", nullable = false)
    private boolean explicitRule;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LearningStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public boolean applies() {
        return status == LearningStatus.ACTIVE && (explicitRule || confirmCount >= DocKindRuleService.CONFIRMATIONS_NEEDED);
    }
}
