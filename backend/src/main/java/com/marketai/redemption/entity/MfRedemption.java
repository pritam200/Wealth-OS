package com.marketai.redemption.entity;

import lombok.*;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Created when a mutual fund holding is sold (PortfolioService.sellHolding), instead of
 * the sale just disappearing into a single generic Income row. Tracks the redemption's
 * tax classification and stays ACTIVE until the full redeemed amount has been reinvested.
 */
@Entity
@Table(name = "mf_redemptions", indexes = @Index(name = "idx_redemption_user", columnList = "user_id"))
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class MfRedemption {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)

    @EqualsAndHashCode.Include
    @ToString.Include    private Long id;

    @Version
    @Column(name = "version")
    @EqualsAndHashCode.Exclude
    private Long version;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String symbol;

    private String fundName;

    @Column(name = "sale_transaction_id")
    private Long saleTransactionId;

    @Column(length = 60)
    private String folio;

    @Column(length = 20)
    private String isin;

    @Builder.Default
    @Column(name = "redemption_type", length = 20)
    private String redemptionType = "REDEMPTION"; // REDEMPTION | SWITCH_OUT

    @Column(name = "switch_group", length = 120)
    private String switchGroup;

    @Column(name = "target_symbol", length = 50)
    private String targetSymbol;

    @Column(name = "payout_bank_account_id")
    private Long payoutBankAccountId;

    @Column(precision = 18, scale = 4)
    private BigDecimal unitsRedeemed;

    @Column(precision = 18, scale = 4)
    private BigDecimal navAtRedemption;

    @Column(precision = 18, scale = 2)
    private BigDecimal redeemedAmount;

    // Cost basis of the redeemed portion (not the whole original holding).
    @Column(precision = 18, scale = 2)
    private BigDecimal investedValueAtRedemption;

    private LocalDate redemptionDate;
    private Long holdingPeriodDays;

    @Column(length = 10)
    private String gainType; // STCG | LTCG | MIXED

    @Column(precision = 18, scale = 2)
    private BigDecimal capitalGain;

    /** Short-term parcel of {@link #capitalGain}; null on rows written before FIFO booking. */
    @Column(name = "short_term_gain", precision = 18, scale = 2)
    private BigDecimal shortTermGain;

    /** Long-term parcel of {@link #capitalGain}; null on rows written before FIFO booking. */
    @Column(name = "long_term_gain", precision = 18, scale = 2)
    private BigDecimal longTermGain;

    /**
     * Includes surcharge-free tax plus cess. Slab-taxed parcels (short-term gains of specified and
     * other non-equity funds) are priced at the top 30% slab, so for those funds this is a ceiling.
     */
    @Column(precision = 18, scale = 2)
    private BigDecimal estimatedTax;

    /**
     * EQUITY_ORIENTED | SPECIFIED | OTHER | UNKNOWN, decided when booked. For SPECIFIED and OTHER the
     * short-term parcel is taxed at the slab rate and the long-term parcel at 12.5% with no exemption.
     * Null on rows booked before the treatment was recorded.
     */
    @Column(name = "tax_treatment", length = 20)
    private String taxTreatment;

    // Running total across all Reinvestment rows below.
    @Builder.Default
    @Column(precision = 18, scale = 2)
    private BigDecimal reinvestedAmount = BigDecimal.ZERO;

    @Builder.Default
    @Column(length = 12)
    private String status = "ACTIVE"; // ACTIVE | COMPLETED

    /**
     * Settlement status of redemption proceeds:
     * {@code IN_PROGRESS} while units have left the fund on the AMC/RTA request date and bank
     * proceeds are receivable; {@code SETTLED} once the bank credit arrives (and for historical
     * rows booked directly from bank credits or CAS).
     */
    @Builder.Default
    @Column(name = "proceeds_status", nullable = false, length = 20, columnDefinition = "varchar(20) default 'SETTLED' not null")
    private String proceedsStatus = "SETTLED"; // IN_PROGRESS | SETTLED

    /** {@code email_financial_events.id} of the AMC/RTA redemption confirmation that booked this receivable. */
    @Column(name = "request_event_id")
    private Long requestEventId;

    /** Estimated proceeds at request-date applicable NAV while {@code proceedsStatus = IN_PROGRESS}. */
    @Column(name = "estimated_proceeds", precision = 18, scale = 2)
    private BigDecimal estimatedProceeds;

    /** Date the settlement bank credit landed and trued up this redemption. */
    @Column(name = "settlement_date")
    private LocalDate settlementDate;

    /** {@code email_financial_events.id} of the bank credit that settled this receivable. */
    @Column(name = "settlement_event_id")
    private Long settlementEventId;

    @OneToMany(mappedBy = "redemption", cascade = CascadeType.ALL, orphanRemoval = true)
    @Builder.Default
    private List<Reinvestment> reinvestments = new ArrayList<>();

    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    public boolean isProceedsPending() {
        return "IN_PROGRESS".equalsIgnoreCase(proceedsStatus);
    }

    public BigDecimal getPendingReceivableAmount() {
        if (!isProceedsPending()) return BigDecimal.ZERO;
        if (estimatedProceeds != null && estimatedProceeds.signum() > 0) return estimatedProceeds;
        return redeemedAmount != null ? redeemedAmount : BigDecimal.ZERO;
    }

    public BigDecimal getCashRemaining() {
        BigDecimal amount = redeemedAmount != null ? redeemedAmount : BigDecimal.ZERO;
        BigDecimal reinvested = reinvestedAmount != null ? reinvestedAmount : BigDecimal.ZERO;
        return amount.subtract(reinvested).max(BigDecimal.ZERO);
    }
}
