package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * A correction a person made to one field, generalised to the same template: the merchant a bank prints
 * as "ACH D- BD_HDFCMF" is "HDFC Mutual Fund"; a statement row's amount is its second figure; a statement's
 * rows take the statement's header date. Non-money fields apply after one confirmed edit; amounts and
 * line dates only after two consistent edits or one explicit "always do this".
 */
@Entity
@Table(name = "learned_field_rules",
       uniqueConstraints = @UniqueConstraint(name = "uk_learned_field_rule", columnNames = {"user_id", "rule_key"}),
       indexes = @Index(name = "idx_learned_field_user", columnList = "user_id, sender_domain, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class LearnedFieldRule {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "rule_key", nullable = false, length = 64)
    private String ruleKey;

    @Column(name = "sender_domain", nullable = false, length = 120)
    private String senderDomain;

    @Column(name = "subject_shape", nullable = false, length = 200)
    private String subjectShape;

    /** The extractor's instrument and transaction type ("BANK/CREDIT"), so a rule for credits never touches debits. */
    @Column(name = "doc_type", length = 40)
    private String docType;

    /** The extractor field the rule sets: merchant, sub_type, amount_inr or transaction_date. */
    @Column(name = "field_name", nullable = false, length = 30)
    private String fieldName;

    /** CONSTANT_MAP, EVIDENCE_AMOUNT_SLOT, EVIDENCE_DATE_SLOT or HEADER_DATE. */
    @Column(nullable = false, length = 30)
    private String derivation;

    @Column(name = "from_value", length = 200)
    private String fromValue;

    /** The value to set; for HEADER_DATE, which header date (STATEMENT_DATE, PERIOD_START, PERIOD_END). */
    @Column(name = "to_value", length = 200)
    private String toValue;

    @Column(name = "slot_index")
    private Integer slotIndex;

    /** The line's shape (dates D, figures N, words W) — never its content. */
    @Column(name = "line_shape", length = 200)
    private String lineShape;

    @Column(name = "confirm_count", nullable = false)
    private int confirmCount;

    @Column(name = "explicit_rule", nullable = false)
    private boolean explicitRule;

    @Column(name = "source_review_item_id")
    private Long sourceReviewItemId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LearningStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public boolean isMoneyField() {
        return "amount_inr".equals(fieldName) || ("transaction_date".equals(fieldName) && !"HEADER_DATE".equals(derivation));
    }

    public boolean applies() {
        return status == LearningStatus.ACTIVE && (!isMoneyField() || explicitRule || confirmCount >= LearnedFieldRuleService.CONFIRMATIONS_FOR_MONEY);
    }
}
