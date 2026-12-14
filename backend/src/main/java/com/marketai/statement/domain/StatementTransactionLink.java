package com.marketai.statement.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** A record (expense, income, ledger transfer, portfolio or canonical transaction...) that came from a statement. */
@Entity
@Table(name = "statement_transaction_links",
    uniqueConstraints = @UniqueConstraint(name = "uq_statement_link", columnNames = {"statement_id", "entity_type", "entity_id"}),
    indexes = {
        @Index(name = "idx_statement_link_stmt", columnList = "statement_id"),
        @Index(name = "idx_statement_link_entity", columnList = "user_id, entity_type, entity_id")
    })
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class StatementTransactionLink {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "statement_id", nullable = false)
    private Long statementId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entity_type", nullable = false, length = 30)
    private LinkedEntityType entityType;

    @Column(name = "entity_id", nullable = false)
    private Long entityId;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
