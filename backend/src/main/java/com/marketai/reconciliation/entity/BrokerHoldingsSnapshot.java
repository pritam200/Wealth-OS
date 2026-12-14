package com.marketai.reconciliation.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A broker's holdings statement as the user uploaded it, kept beside the ledger. Nothing in the
 * ledger is rewritten from it: the reconciliation check compares the portfolio with the newest
 * snapshot and lists each difference until the user (or a later sync) resolves it.
 */
@Entity
@Table(name = "broker_holdings_snapshots", indexes = @Index(name = "idx_broker_snapshot_portfolio", columnList = "user_id, portfolio_id, as_of"))
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class BrokerHoldingsSnapshot {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "portfolio_id", nullable = false)
    private Long portfolioId;

    /** The date the statement was taken; trades dated on or before it are in its quantities. */
    @Column(name = "as_of", nullable = false)
    private LocalDate asOf;

    @Column(name = "uploaded_at", nullable = false)
    @Builder.Default
    private LocalDateTime uploadedAt = LocalDateTime.now();

    /** JSON array of the statement rows. TEXT, not @Lob, for the same reason as DataBackup. */
    @Column(name = "rows_json", nullable = false, columnDefinition = "TEXT")
    private String rowsJson;
}
