package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * How many points a spend earns. A rule matches a spend when every non-blank selector agrees
 * (channel, day type, annual-spend slab) and at least one of category / merchant / MCC matches,
 * or none of those three is set (a catch-all). The matching rule with the highest priority wins,
 * so a specific rule beats a general one regardless of which pays more.
 */
@Entity
@Table(name = "reward_earn_rule")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RewardEarnRule {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60)
    private String programKey;

    @Column(name = "rule_key", nullable = false, length = 80)
    private String ruleKey;

    @Column(nullable = false, length = 200)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(name = "rule_kind", nullable = false, length = 12)
    private RuleKind ruleKind;

    /** One of CardCatalog.CATEGORIES, or blank. */
    @Column(length = 60)
    private String category;

    /** Comma-separated lower-case merchant fragments. */
    @Column(name = "merchant_keywords", length = 300)
    private String merchantKeywords;

    /** Comma-separated MCCs or ranges, e.g. "5812-5814,4511". */
    @Column(name = "mcc_ranges", length = 300)
    private String mccRanges;

    /** ANY, ONLINE or OFFLINE. */
    @Column(nullable = false, length = 10)
    private String channel;

    /** ANY, WEEKDAY or WEEKEND. */
    @Column(name = "day_type", nullable = false, length = 10)
    private String dayType;

    @Column(name = "points_per_block", precision = 10, scale = 4)
    private BigDecimal pointsPerBlock;

    /** Rupees of spend that earn {@code pointsPerBlock}; partial blocks earn nothing. */
    @Column(name = "block_amount", precision = 12, scale = 2)
    private BigDecimal blockAmount;

    /** Transactions below this earn nothing under this rule. */
    @Column(name = "min_txn_amount", precision = 12, scale = 2)
    private BigDecimal minTxnAmount;

    @Column(name = "monthly_cap_points")
    private Long monthlyCapPoints;

    /** Rules sharing a cap group draw on one monthly allowance. */
    @Column(name = "cap_group", length = 60)
    private String capGroup;

    @Enumerated(EnumType.STRING)
    @Column(name = "cap_mode", length = 12)
    private CapMode capMode;

    /** Anniversary-year spend band this rule applies to (inclusive from, exclusive to). */
    @Column(name = "annual_spend_from", precision = 14, scale = 2)
    private BigDecimal annualSpendFrom;

    @Column(name = "annual_spend_to", precision = 14, scale = 2)
    private BigDecimal annualSpendTo;

    /** Issuer fee on this kind of spend, percent of the amount (GST on it is added by the engine). */
    @Column(name = "surcharge_pct", precision = 6, scale = 3)
    private BigDecimal surchargePct;

    @Column(nullable = false)
    private int priority;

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

    @Column(length = 1500)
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
