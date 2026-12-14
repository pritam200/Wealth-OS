package com.marketai.tax.lot;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One FIFO parcel consumed when a sale or redemption settles against an {@link InvestmentLot}.
 * Allows ITR capital-gains exports and mixed STCG/LTCG MF redemptions to report exact per-lot
 * acquisition dates, quantities, cost basis, proceeds, and gain classification.
 */
@Entity
@Table(name = "lot_consumptions", indexes = {
    @Index(name = "idx_lot_cons_user", columnList = "user_id"),
    @Index(name = "idx_lot_cons_holding", columnList = "holding_id"),
    @Index(name = "idx_lot_cons_sale", columnList = "sale_transaction_id"),
    @Index(name = "idx_lot_cons_redemption", columnList = "redemption_id")
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LotConsumption {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "holding_id", nullable = false)
    private Long holdingId;

    @Column(name = "investment_lot_id")
    private Long investmentLotId;

    @Column(name = "sale_transaction_id")
    private Long saleTransactionId;

    @Column(name = "redemption_id")
    private Long redemptionId;

    @Column(name = "acquired_on")
    private LocalDate acquiredOn;

    @Column(name = "sold_on", nullable = false)
    private LocalDate soldOn;

    @Column(name = "acquisition_date_unknown", nullable = false, columnDefinition = "boolean not null default false")
    @Builder.Default
    private boolean acquisitionDateUnknown = false;

    @Column(name = "units_consumed", nullable = false, precision = 18, scale = 4)
    private BigDecimal unitsConsumed;

    @Column(name = "cost_basis", nullable = false, precision = 18, scale = 2)
    private BigDecimal costBasis;

    @Column(name = "sale_proceeds", nullable = false, precision = 18, scale = 2)
    private BigDecimal saleProceeds;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal gain;

    @Column(name = "long_term", nullable = false, columnDefinition = "boolean not null default false")
    private boolean longTerm;

    @Column(name = "holding_period_days")
    private Long holdingPeriodDays;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
