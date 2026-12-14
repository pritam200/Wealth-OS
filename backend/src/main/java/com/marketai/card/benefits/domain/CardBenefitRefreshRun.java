package com.marketai.card.benefits.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "card_benefit_refresh_run", indexes = @Index(name = "idx_card_benefit_run_started", columnList = "started_at"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CardBenefitRefreshRun {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20)
    private RefreshTrigger trigger;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RefreshStatus status;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    /** JSON array of the product keys this run covered. */
    @Column(name = "scope_json", columnDefinition = "TEXT")
    private String scopeJson;

    @Column(name = "started_at", nullable = false)
    @Builder.Default
    private Instant startedAt = Instant.now();

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "sources_checked", nullable = false) private int sourcesChecked;
    @Column(name = "sources_changed", nullable = false) private int sourcesChanged;
    @Column(name = "sources_failed", nullable = false) private int sourcesFailed;
    @Column(name = "products_processed", nullable = false) private int productsProcessed;
    @Column(name = "benefits_added", nullable = false) private int benefitsAdded;
    @Column(name = "benefits_changed", nullable = false) private int benefitsChanged;
    @Column(name = "benefits_removed", nullable = false) private int benefitsRemoved;
    @Column(name = "benefits_discontinued", nullable = false) private int benefitsDiscontinued;

    /** JSON array: one entry per source with its outcome, HTTP status and message. */
    @Column(name = "source_results_json", columnDefinition = "TEXT")
    private String sourceResultsJson;

    @Column(columnDefinition = "TEXT")
    private String errors;
}
