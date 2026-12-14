package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** A line the parser saw in a statement but could not turn into a transaction, and why. */
@Entity
@Table(name = "statement_failed_rows",
    indexes = @Index(name = "idx_statement_failed_stmt", columnList = "statement_id"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class StatementFailedRow {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "statement_id", nullable = false)
    private Long statementId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "row_index", nullable = false)
    private int rowIndex;

    @Column(name = "raw_text", length = 2000)
    private String rawText;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
