package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * One arrival of a statement's bytes: where it came from and when. Gmail arrivals are idempotent on
 * {@code externalRef} (message id + file name), so a sync that sees the same attachment again adds
 * nothing; a manual upload is always a new arrival because each one is a user action.
 */
@Entity
@Table(name = "statement_arrivals",
    uniqueConstraints = @UniqueConstraint(name = "uq_statement_arrival_ref", columnNames = {"statement_id", "external_ref"}),
    indexes = {
        @Index(name = "idx_statement_arrival_stmt", columnList = "statement_id"),
        @Index(name = "idx_statement_arrival_user_msg", columnList = "user_id, gmail_message_id")
    })
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class StatementArrival {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "statement_id", nullable = false)
    private Long statementId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_kind", nullable = false, length = 20)
    private StatementSourceKind sourceKind;

    /** Null for manual uploads, so they are never collapsed. */
    @Column(name = "external_ref", length = 400)
    private String externalRef;

    @Column(name = "gmail_message_id", length = 100)
    private String gmailMessageId;

    @Column(name = "original_filename", length = 255)
    private String originalFilename;

    @Column(length = 255)
    private String sender;

    @Column(length = 500)
    private String subject;

    /** When the mail was sent / the file was handed over, if known. */
    @Column(name = "received_at")
    private Instant receivedAt;

    @Column(name = "imported_at", nullable = false)
    @Builder.Default
    private Instant importedAt = Instant.now();
}
