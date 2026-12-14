package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A spend threshold an issuer ties a benefit to: the quarterly voucher, the renewal fee waiver, the
 * welcome voucher, the lounge or golf gate. The numbers come from issuer documents and carry the
 * page they were read from and a verification status; a threshold that could not be confirmed is
 * stored as such and shown as unverified, never guessed.
 */
@Entity
@Table(name = "reward_milestone")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RewardMilestone {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60)
    private String programKey;

    @Column(name = "milestone_key", nullable = false, length = 80)
    private String milestoneKey;

    @Column(nullable = false, length = 200)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MilestoneKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "window_kind", nullable = false, length = 24)
    private WindowKind windowKind;

    /** Length of a DAYS_FROM_ISSUE window. */
    @Column(name = "window_days")
    private Integer windowDays;

    /** Day of the month an OFFSET_QUARTER starts on. */
    @Column(name = "window_anchor_day")
    private Integer windowAnchorDay;

    @Column(name = "threshold_inr", precision = 14, scale = 2)
    private BigDecimal thresholdInr;

    /** FIXED_INR, POINTS or NONE (no rupee value is stated, as for a lounge visit). */
    @Column(name = "reward_basis", nullable = false, length = 12)
    private String rewardBasis;

    @Column(name = "reward_inr", precision = 12, scale = 2)
    private BigDecimal rewardInr;

    @Column(name = "reward_points")
    private Long rewardPoints;

    /** Whether the reward is money (a fee saved, points redeemable as cash) rather than a voucher. */
    @Column(name = "reward_is_cash", nullable = false)
    private boolean rewardIsCash;

    @Column(name = "reward_label", length = 300)
    private String rewardLabel;

    /** Comma-separated CardCatalog-style categories whose spend does not count. */
    @Column(name = "excluded_categories", length = 300)
    private String excludedCategories;

    /** Comma-separated MCCs or ranges; applied only where a transaction carries an MCC. */
    @Column(name = "excluded_mccs", length = 400)
    private String excludedMccs;

    /** Comma-separated lower-case fragments of a merchant or description that do not count. */
    @Column(name = "excluded_keywords", length = 400)
    private String excludedKeywords;

    @Column(name = "counts_emi", nullable = false)
    private boolean countsEmi;

    @Column(name = "counts_cash", nullable = false)
    private boolean countsCash;

    /** Comma-separated lower-case card-name fragments of the variants this applies to; blank means all. */
    @Column(name = "applies_keywords", length = 200)
    private String appliesKeywords;

    @Column(name = "applies_note", length = 300)
    private String appliesNote;

    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 40)
    private RewardDataStatus verificationStatus;

    @Column(name = "source_url", length = 600)
    private String sourceUrl;

    @Column(name = "last_verified_at")
    private LocalDate lastVerifiedAt;

    @Column(length = 2000)
    private String notes;

    @Column(name = "data_source", nullable = false, length = 20)
    private String dataSource;

    @Column(name = "seed_revision", nullable = false)
    private int seedRevision;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = LocalDateTime.now(); }
}
