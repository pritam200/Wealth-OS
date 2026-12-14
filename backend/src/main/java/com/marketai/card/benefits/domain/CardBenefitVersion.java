package com.marketai.card.benefits.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** One change to one benefit. Rows are only ever inserted. */
@Entity
@Table(name = "card_benefit_version", indexes = {
    @Index(name = "idx_card_benefit_version_benefit", columnList = "benefit_id, created_at"),
    @Index(name = "idx_card_benefit_version_product", columnList = "product_key, created_at")
})
@Getter @Builder @NoArgsConstructor(access = AccessLevel.PROTECTED) @AllArgsConstructor
public class CardBenefitVersion {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "benefit_id", nullable = false, updatable = false)
    private Long benefitId;

    @Column(name = "product_key", nullable = false, updatable = false, length = 60)
    private String productKey;

    @Column(name = "benefit_key", nullable = false, updatable = false, length = 160)
    private String benefitKey;

    @Column(name = "benefit_name", nullable = false, updatable = false, length = 300)
    private String benefitName;

    @Enumerated(EnumType.STRING)
    @Column(name = "benefit_category", nullable = false, updatable = false, length = 30)
    private BenefitCategory benefitCategory;

    @Enumerated(EnumType.STRING)
    @Column(name = "change_type", nullable = false, updatable = false, length = 20)
    private BenefitChangeType changeType;

    /** Whether the change is the kind the user is told about. */
    @Column(nullable = false, updatable = false)
    private boolean material;

    /** JSON object: field name to {"old": ..., "new": ...}. */
    @Column(name = "changed_fields_json", columnDefinition = "TEXT", updatable = false)
    private String changedFieldsJson;

    /** The whole record as it stood after the change. */
    @Column(name = "snapshot_json", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String snapshotJson;

    @Column(name = "run_id", updatable = false)
    private Long runId;

    @Column(name = "source_url", length = 600, updatable = false)
    private String sourceUrl;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
}
