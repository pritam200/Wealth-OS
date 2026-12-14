package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A statement: a source document, not a transaction. One row per distinct stored original per user;
 * every time that original arrives again a {@link StatementArrival} is added to it, so a duplicate
 * is visible as "received n times" and never loses its provenance.
 */
@Entity
@Table(name = "statements",
    uniqueConstraints = @UniqueConstraint(name = "uq_statement_user_file", columnNames = {"user_id", "file_id"}),
    indexes = {
        @Index(name = "idx_statement_user_imported", columnList = "user_id, imported_at"),
        @Index(name = "idx_statement_user_inst_acct", columnList = "user_id, institution, account_mask")
    })
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class Statement {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "file_id", nullable = false)
    private Long fileId;

    @Enumerated(EnumType.STRING)
    @Column(name = "statement_type", nullable = false, length = 20)
    @Builder.Default
    private StatementType statementType = StatementType.OTHER;

    @Enumerated(EnumType.STRING)
    @Column(name = "file_format", nullable = false, length = 10)
    private StatementFormat fileFormat;

    @Column(length = 120)
    private String institution;

    /** Last four characters only, e.g. "XXXX1234". The full number is never stored. */
    @Column(name = "account_mask", length = 30)
    private String accountMask;

    @Column(name = "period_start")
    private LocalDate periodStart;

    @Column(name = "period_end")
    private LocalDate periodEnd;

    @Column(name = "statement_date")
    private LocalDate statementDate;

    @Column(name = "imported_at", nullable = false)
    @Builder.Default
    private Instant importedAt = Instant.now();

    /** Name of the first arrival; later arrivals keep their own names. */
    @Column(name = "original_filename", length = 255)
    private String originalFilename;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_kind", nullable = false, length = 20)
    private StatementSourceKind sourceKind;

    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 20)
    @Builder.Default
    private ProcessingStatus processingStatus = ProcessingStatus.RECEIVED;

    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_state", nullable = false, length = 20)
    @Builder.Default
    private ReconciliationState reconciliationState = ReconciliationState.NOT_RECONCILED;

    @Column(name = "processing_note", length = 1000)
    private String processingNote;

    @Column(name = "password_protected", nullable = false)
    private boolean passwordProtected;

    @Column(name = "extracted_count", nullable = false)
    private int extractedCount;

    @Column(name = "imported_count", nullable = false)
    private int importedCount;

    @Column(name = "duplicate_count", nullable = false)
    private int duplicateCount;

    @Column(name = "failed_count", nullable = false)
    private int failedCount;

    /** The earlier statement this one probably repeats (same institution and account, overlapping period). */
    @Column(name = "probable_duplicate_of_id")
    private Long probableDuplicateOfId;

    @Column(name = "last_processed_at")
    private Instant lastProcessedAt;

    @Column(name = "reprocess_count", nullable = false)
    private int reprocessCount;
}
