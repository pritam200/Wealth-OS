package com.marketai.card.benefits.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDate;

/**
 * The current record of one benefit of one card product, in the 19-field benefit schema (plus the
 * bookkeeping the refresh needs). Shared by every user holding the product. Fields the official
 * sources do not state are null — the screen says "not found on official source" for them rather
 * than the database holding a guess.
 */
@Entity
@Table(name = "card_benefit",
    uniqueConstraints = @UniqueConstraint(name = "uq_card_benefit_product_key", columnNames = {"product_key", "benefit_key"}),
    indexes = @Index(name = "idx_card_benefit_product", columnList = "product_key"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CardBenefit {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product_key", nullable = false, length = 60)
    private String productKey;

    /** Normalised identity of the benefit within the product; see {@code BenefitKeys}. */
    @Column(name = "benefit_key", nullable = false, length = 160)
    private String benefitKey;

    @Column(name = "card_name", nullable = false, length = 160)
    private String cardName;

    @Column(name = "card_variant", length = 80)
    private String cardVariant;

    @Column(name = "benefit_name", nullable = false, length = 300)
    private String benefitName;

    @Enumerated(EnumType.STRING)
    @Column(name = "benefit_category", nullable = false, length = 30)
    private BenefitCategory benefitCategory;

    @Column(name = "benefit_description", columnDefinition = "TEXT")
    private String benefitDescription;

    @Column(name = "benefit_value", columnDefinition = "TEXT")
    private String benefitValue;

    @Column(name = "eligibility_requirements", columnDefinition = "TEXT")
    private String eligibilityRequirements;

    @Column(name = "minimum_spending_requirement", columnDefinition = "TEXT")
    private String minimumSpendingRequirement;

    @Column(name = "spending_period", length = 200)
    private String spendingPeriod;

    @Column(name = "usage_frequency", length = 200)
    private String usageFrequency;

    @Column(name = "redemption_process", columnDefinition = "TEXT")
    private String redemptionProcess;

    /** As the source words it ("31 March 2027", "12 months from activation"); not always a date. */
    @Column(name = "expiry_date", length = 200)
    private String expiryDate;

    @Column(name = "applicable_exclusions", columnDefinition = "TEXT")
    private String applicableExclusions;

    @Column(name = "official_source_url", length = 600)
    private String officialSourceUrl;

    @Column(name = "source_document", length = 300)
    private String sourceDocument;

    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "last_verified_at")
    private Instant lastVerifiedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 20)
    private VerificationStatus verificationStatus;

    /** The sentence in the official source this record rests on. */
    @Column(name = "evidence_quote", columnDefinition = "TEXT")
    private String evidenceQuote;

    /** Set when official sources disagreed; the record is then PARTIAL. */
    @Column(name = "conflict_note", columnDefinition = "TEXT")
    private String conflictNote;

    /** Consecutive complete runs that did not find this benefit. Two means it is gone. */
    @Column(name = "missing_runs", nullable = false)
    private int missingRuns;

    @Column(name = "removed_at")
    private Instant removedAt;

    @Column(name = "first_seen_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant firstSeenAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();

    public boolean isActive() { return removedAt == null; }
}
