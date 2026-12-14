package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * The identity of one stored original: its SHA-256, size and content type. The bytes themselves sit
 * in {@link StatementFileData}, so listing statements never drags a PDF out of the database.
 *
 * <p>Content-addressed per user: the same bytes arriving twice (a re-sent email, a forward, a manual
 * upload of a file that also came by mail) are stored once. Scoping the address to the user means
 * one user's upload can never reveal that another user holds the same file.
 */
@Entity
@Table(name = "statement_files",
    uniqueConstraints = @UniqueConstraint(name = "uq_statement_file_user_sha", columnNames = {"user_id", "sha256"}),
    indexes = @Index(name = "idx_statement_file_user", columnList = "user_id"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class StatementFile {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 64)
    private String sha256;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
