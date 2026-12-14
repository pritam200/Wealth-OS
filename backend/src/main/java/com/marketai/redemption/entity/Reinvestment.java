package com.marketai.redemption.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.*;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;

/** One tranche of redeployed cash from an MfRedemption — e.g. "invested ₹40,000 now". */
@Entity
@Table(name = "reinvestments", indexes = {
    @Index(name = "idx_reinv_redemption", columnList = "redemption_id")
})
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class Reinvestment {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)

    @EqualsAndHashCode.Include
    @ToString.Include    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "redemption_id", nullable = false)
    @JsonIgnore
    private MfRedemption redemption;

    @Column(precision = 18, scale = 2)
    private BigDecimal amount;

    private LocalDate date;
    private String targetFund;

    /** Links this tranche to the BUY transaction in the portfolio ledger so switches/redeployments never double count. */
    @Column(name = "transaction_id")
    private Long transactionId;

    @Column(length = 500)
    private String note;
}
