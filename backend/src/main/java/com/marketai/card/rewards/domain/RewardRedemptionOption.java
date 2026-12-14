package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One way of redeeming a program's points. Either {@code valuePerPoint} (a rupee value the issuer
 * states) or a transfer ratio {@code pointsIn : unitsOut} to a partner (valued via the partner's
 * assumed rupee-per-unit) is set. A NULL value means the issuer's official pages do not state one.
 */
@Entity
@Table(name = "reward_redemption_option")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class RewardRedemptionOption {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "program_key", nullable = false, length = 60)
    private String programKey;

    @Column(name = "option_key", nullable = false, length = 80)
    private String optionKey;

    @Column(nullable = false, length = 200)
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(name = "option_type", nullable = false, length = 30)
    private RedemptionType optionType;

    @Column(name = "partner_key", length = 60)
    private String partnerKey;

    /** Transfer ratio numerator: this many points... */
    @Column(name = "points_in", precision = 12, scale = 4)
    private BigDecimal pointsIn;

    /** ...become this many partner units (2:1 is pointsIn=2, unitsOut=1). */
    @Column(name = "units_out", precision = 12, scale = 4)
    private BigDecimal unitsOut;

    /** Rupees one point is worth on this route, as the issuer states it. */
    @Column(name = "value_per_point", precision = 10, scale = 4)
    private BigDecimal valuePerPoint;

    @Column(name = "min_points")
    private Long minPoints;

    @Column(name = "max_points_per_month")
    private Long maxPointsPerMonth;

    /** Share of the balance redeemable at once (IndusInd cash credit allows 50%). */
    @Column(name = "max_balance_fraction", precision = 5, scale = 4)
    private BigDecimal maxBalanceFraction;

    /** Flat fee per redemption request, before GST. */
    @Column(name = "fee_flat", precision = 10, scale = 2)
    private BigDecimal feeFlat;

    @Column(name = "fee_gst_rate", precision = 5, scale = 4)
    private BigDecimal feeGstRate;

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
