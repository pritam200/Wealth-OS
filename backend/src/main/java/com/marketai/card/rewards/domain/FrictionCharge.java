package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A cost of using the card a certain way (forex markup, DCC, cash advance, a fee on rent or fuel
 * above a threshold, a lounge visit outside the free quota). Read from the issuer's MITC or product
 * page with a source and a verification status; a figure the issuer does not state is left null.
 */
@Entity
@Table(name = "reward_friction_charge")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class FrictionCharge {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60)
    private String programKey;

    @Column(name = "charge_key", nullable = false, length = 80)
    private String chargeKey;

    @Column(nullable = false, length = 200)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ChargeKind kind;

    /** Spend category (one of CardCatalog.CATEGORIES) a CATEGORY_FEE applies to; null when none matches (wallet loads). */
    @Column(length = 60)
    private String category;

    /** Percent of the amount. */
    @Column(name = "rate_pct", precision = 6, scale = 3)
    private BigDecimal ratePct;

    /** Flat fee, or the minimum when a rate also applies. */
    @Column(name = "min_inr", precision = 12, scale = 2)
    private BigDecimal minInr;

    @Column(name = "cap_inr", precision = 12, scale = 2)
    private BigDecimal capInr;

    /** The fee applies only to spend above this, per {@link #thresholdBasis}. */
    @Column(name = "threshold_inr", precision = 14, scale = 2)
    private BigDecimal thresholdInr;

    /** TRANSACTION or CALENDAR_MONTH; null when there is no threshold. */
    @Column(name = "threshold_basis", length = 20)
    private String thresholdBasis;

    /** In USD where the issuer prices it so (Priority Pass visits). */
    @Column(name = "usd_amount", precision = 10, scale = 2)
    private BigDecimal usdAmount;

    @Column(name = "gst_applies", nullable = false)
    private boolean gstApplies;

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
