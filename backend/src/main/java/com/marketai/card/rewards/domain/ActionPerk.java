package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A benefit that is only worth anything if the cardholder does something: upload a boarding pass
 * within a window, enrol in a programme, claim a voucher. Stored apart from spend milestones because
 * missing the action, not the spend, is what loses it. Read from issuer documents with a source and
 * a verification status; a value the issuer does not state is left null.
 */
@Entity
@Table(name = "reward_action_perk")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ActionPerk {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60)
    private String programKey;

    @Column(name = "perk_key", nullable = false, length = 80)
    private String perkKey;

    @Column(nullable = false, length = 200)
    private String name;

    /** What the cardholder has to do, and where. */
    @Column(name = "trigger_action", nullable = false, length = 600)
    private String triggerAction;

    /** Days before the triggering event the action may be taken (3 for "3 days before travel"). */
    @Column(name = "window_days_before")
    private Integer windowDaysBefore;

    @Column(name = "window_days_after")
    private Integer windowDaysAfter;

    /** How many uses per {@link #quotaWindow}; null when unlimited or not stated. */
    private Integer quota;

    @Enumerated(EnumType.STRING)
    @Column(name = "quota_window", length = 24)
    private WindowKind quotaWindow;

    /** What can be chosen on each use. */
    @Column(length = 600)
    private String choices;

    /** Rupee value of one use where the issuer states one; null otherwise. */
    @Column(name = "value_per_use_inr", precision = 12, scale = 2)
    private BigDecimal valuePerUseInr;

    @Column(name = "value_note", length = 300)
    private String valueNote;

    @Column(name = "eligible_locations", length = 600)
    private String eligibleLocations;

    @Column(length = 1000)
    private String exclusions;

    /** Spend categories (comma-separated) a purchase in which should remind the user of this perk. */
    @Column(name = "trigger_categories", length = 200)
    private String triggerCategories;

    @Column(name = "primary_only", nullable = false)
    private boolean primaryOnly;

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

    public boolean inForce(LocalDate on) {
        return active && (effectiveFrom == null || !on.isBefore(effectiveFrom)) && (effectiveTo == null || !on.isAfter(effectiveTo));
    }
}
