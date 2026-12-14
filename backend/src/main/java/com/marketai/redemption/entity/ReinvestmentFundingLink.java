package com.marketai.redemption.entity;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * How much of one purchase was paid from one redemption. A purchase can be funded by several
 * redemptions and a redemption can fund several purchases, so this is the many-to-many record
 * behind a single {@link Reinvestment} tranche: "which sales paid for this buy" is answered from
 * here, not from the redemption's own tranche list.
 */
@Entity
@Table(name = "reinvestment_funding_links",
    uniqueConstraints = @UniqueConstraint(name = "uk_funding_link", columnNames = {"redemption_id", "transaction_id"}),
    indexes = @Index(name = "idx_funding_link_tx", columnList = "user_id, transaction_id"))
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ReinvestmentFundingLink {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "redemption_id", nullable = false)
    private Long redemptionId;

    /** The BUY transaction in the portfolio ledger that the redemption paid for. */
    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal amount;

    @Builder.Default
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
