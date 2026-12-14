package com.marketai.charges.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One bank or institution charge found in the user's own records. It is derived data: the source
 * record is never changed, and a refresh rebuilds this row from it (keyed on the source) so detection
 * is idempotent. {@code gstAmount} is the GST line paired with this charge, shown apart from it.
 */
@Entity
@Table(name = "detected_charges",
    uniqueConstraints = @UniqueConstraint(name = "uq_detected_charge_source", columnNames = {"user_id", "source_type", "source_id"}),
    indexes = {
        @Index(name = "idx_detected_charge_user_date", columnList = "user_id, charge_date"),
        @Index(name = "idx_detected_charge_user_cat", columnList = "user_id, category")
    })
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class DetectedCharge {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 20)
    private ChargeSourceType sourceType;

    @Column(name = "source_id", nullable = false)
    private Long sourceId;

    /** The GST lines merged into this charge, as "TYPE:id" separated by commas. */
    @Column(name = "gst_source_key", length = 200)
    private String gstSourceKey;

    @Column(length = 120)
    private String institution;

    @Column(name = "account_mask", length = 30)
    private String accountMask;

    /** What the user sees for the account, such as "HDFC Millennia ••1234". */
    @Column(name = "account_label", length = 200)
    private String accountLabel;

    @Column(name = "card_id")
    private Long cardId;

    @Column(length = 500)
    private String description;

    @Column(name = "charge_date", nullable = false)
    private LocalDate chargeDate;

    @Column(name = "base_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal baseAmount;

    @Column(name = "gst_amount", nullable = false, precision = 14, scale = 2)
    @Builder.Default
    private BigDecimal gstAmount = BigDecimal.ZERO;

    @Column(name = "total_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private ChargeCategory category;

    /** The rule that matched and the text it matched on, so every classification can be explained. */
    @Column(name = "rule_id", nullable = false, length = 60)
    private String ruleId;

    @Column(length = 300)
    private String evidence;

    @Column(nullable = false)
    private double confidence;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ChargeStatus status;

    /** Normalised description, used to carry a confirm or reject decision to similar charges. */
    @Column(name = "pattern_key", length = 200)
    private String patternKey;

    @Column(nullable = false)
    private boolean recurring;

    @Column(nullable = false)
    private boolean expected;

    /** Comma-separated {@link ChargeFlag} names. */
    @Column(length = 120)
    private String flags;

    /** One "FLAG: reason" per line. */
    @Column(name = "flag_reasons", length = 2000)
    private String flagReasons;

    @Column(name = "statement_id")
    private Long statementId;

    @Column(name = "detected_at", nullable = false)
    @Builder.Default
    private Instant detectedAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();
}
