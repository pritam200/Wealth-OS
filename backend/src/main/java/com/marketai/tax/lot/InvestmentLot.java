package com.marketai.tax.lot;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Persisted tax & cost-basis lot for a single acquisition (BUY, BONUS, SWITCH_IN, OPENING_BALANCE)
 * of a mutual fund or equity holding. Tracks remaining units across partial redemptions/sells,
 * stamp duty, folio, ISIN, AMFI scheme code, and settlement date so STCG/LTCG and exit-load
 * windows are accurate per parcel instead of relying on a single holding-level buyDate.
 */
@Entity
@Table(name = "investment_lots", indexes = {
    @Index(name = "idx_inv_lot_user", columnList = "user_id"),
    @Index(name = "idx_inv_lot_holding", columnList = "holding_id"),
    @Index(name = "idx_inv_lot_txn", columnList = "source_transaction_id")
})
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InvestmentLot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "portfolio_id", nullable = false)
    private Long portfolioId;

    @Column(name = "holding_id", nullable = false)
    private Long holdingId;

    @Column(name = "source_transaction_id")
    private Long sourceTransactionId;

    @Column(nullable = false, length = 50)
    private String symbol;

    @Column(length = 20)
    private String isin;

    @Column(length = 60)
    private String folio;

    @Column(name = "amfi_scheme_code", length = 20)
    private String amfiSchemeCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "lot_type", nullable = false, length = 20)
    @Builder.Default
    private LotType lotType = LotType.PURCHASE;

    @Column(name = "purchase_date")
    private LocalDate purchaseDate;

    @Column(name = "settlement_date")
    private LocalDate settlementDate;

    @Column(name = "acquisition_date_unknown", nullable = false, columnDefinition = "boolean not null default false")
    @Builder.Default
    private boolean acquisitionDateUnknown = false;

    @Column(name = "original_units", nullable = false, precision = 18, scale = 4)
    private BigDecimal originalUnits;

    @Column(name = "remaining_units", nullable = false, precision = 18, scale = 4)
    private BigDecimal remainingUnits;

    @Column(name = "cost_per_unit", nullable = false, precision = 18, scale = 4)
    private BigDecimal costPerUnit;

    @Column(name = "stamp_duty", precision = 18, scale = 2)
    @Builder.Default
    private BigDecimal stampDuty = BigDecimal.ZERO;

    @Column(precision = 18, scale = 2)
    @Builder.Default
    private BigDecimal charges = BigDecimal.ZERO;

    @Column(name = "fmv_2018_01_31", precision = 18, scale = 4)
    private BigDecimal fmv20180131;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    public enum LotType {
        PURCHASE, BONUS, SWITCH_IN, OPENING_BALANCE, TRANSFER_IN
    }

    @Transient
    public boolean isLongTermAsOf(LocalDate asOf) {
        if (acquisitionDateUnknown || purchaseDate == null || asOf == null) return false;
        return CapitalGainsRates.isLongTerm(purchaseDate, asOf);
    }

    @Transient
    public boolean isWithinExitLoadWindow(LocalDate asOf) {
        if (acquisitionDateUnknown || purchaseDate == null || asOf == null) return false;
        return ChronoUnit.DAYS.between(purchaseDate, asOf) < 365;
    }

    @Transient
    public long daysToLongTerm(LocalDate asOf) {
        if (acquisitionDateUnknown || purchaseDate == null || asOf == null) return -1;
        return CapitalGainsRates.daysToLongTerm(purchaseDate, asOf);
    }
}
