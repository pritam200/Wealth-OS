package com.marketai.card.benefits.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * An official page or PDF the refresh reads. {@code productKey} is null for an issuer-wide document
 * (a lounge or golf terms PDF) that applies to every product of the issuer.
 */
@Entity
@Table(name = "card_benefit_source",
    uniqueConstraints = @UniqueConstraint(name = "uq_card_benefit_source_url", columnNames = "url"),
    indexes = @Index(name = "idx_card_benefit_source_product", columnList = "issuer, product_key"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CardBenefitSource {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 40)
    private String issuer;

    @Column(name = "product_key", length = 60)
    private String productKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_kind", nullable = false, length = 30)
    private DocumentKind documentKind;

    @Column(length = 200)
    private String label;

    @Column(nullable = false, length = 600)
    private String url;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 10)
    private SourceFormat sourceType;

    @Column(name = "allowed_domain", nullable = false, length = 120)
    private String allowedDomain;

    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;

    /** True once a fetch of this URL has returned usable content; seeds start false. */
    @Column(name = "url_verified", nullable = false)
    private boolean urlVerified;

    @Column(nullable = false)
    private boolean seeded;

    @Column(name = "last_fetched_at")
    private Instant lastFetchedAt;

    @Column(name = "last_changed_at")
    private Instant lastChangedAt;

    @Column(name = "content_hash", length = 64)
    private String contentHash;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(length = 300)
    private String etag;

    @Column(name = "last_modified_header", length = 100)
    private String lastModifiedHeader;

    @Column(name = "last_outcome", length = 30)
    private String lastOutcome;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "consecutive_failures", nullable = false)
    private int consecutiveFailures;

    @Column(name = "created_at", nullable = false, updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    @Builder.Default
    private Instant updatedAt = Instant.now();
}
