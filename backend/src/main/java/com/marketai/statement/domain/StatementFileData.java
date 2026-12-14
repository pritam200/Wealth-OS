package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

/**
 * The original bytes of a {@link StatementFile}, exactly as received — a password-protected PDF
 * stays password-protected. Kept in the database (bytea) rather than on disk: backups and restores
 * cover documents and ledger together, there is no path to keep in step with the rows, and every
 * read goes through the same per-user ownership check as the metadata. See {@code StatementStore}.
 */
@Entity
@Table(name = "statement_file_data")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class StatementFileData {

    /** Same value as {@link StatementFile#getId()}. */
    @Id
    @Column(name = "file_id")
    private Long fileId;

    @Column(name = "data", nullable = false, length = 20_000_000)
    private byte[] data;
}
