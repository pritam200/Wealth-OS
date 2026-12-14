package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * An airline or hotel loyalty programme points can be transferred to, with the rupee value this
 * app assumes for one unit of it. Issuers publish the transfer ratio; nobody publishes what a mile
 * is worth, so the value is always an estimate and is stored as one.
 */
@Entity
@Table(name = "reward_transfer_partner")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RewardTransferPartner {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "partner_key", nullable = false, length = 60, unique = true)
    private String partnerKey;

    @Column(name = "partner_name", nullable = false, length = 120)
    private String partnerName;

    /** AIRLINE or HOTEL. */
    @Column(nullable = false, length = 10)
    private String kind;

    @Column(name = "unit_name", nullable = false, length = 30)
    private String unitName;

    /** Conservative rupee value of one unit (one mile / one hotel point); null for a placeholder. */
    @Column(name = "assumed_inr_per_unit", precision = 10, scale = 4)
    private BigDecimal assumedInrPerUnit;

    /**
     * No defensible value is known. The partner carries no rupee value and no transfer to it is
     * counted in any ranking until the user supplies one.
     */
    @Column(nullable = false)
    private boolean placeholder;

    @Column(nullable = false)
    private boolean estimate;

    @Column(name = "valuation_basis", length = 500)
    private String valuationBasis;

    @Column(name = "source_url", length = 600)
    private String sourceUrl;

    @Column(name = "last_reviewed_at")
    private LocalDate lastReviewedAt;

    @Column(name = "data_source", nullable = false, length = 20)
    private String dataSource;

    @Column(name = "seed_revision", nullable = false)
    private int seedRevision;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = LocalDateTime.now(); }
}
