package com.marketai.learning;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * How a person resolved a name the importer could not: the spelling a bank narration or fund house used
 * ("HDFC Flexi Cap Fund DP Growth", "ATHER ENERGY LIMITED") and the scheme or symbol it turned out to be.
 * Looked up before the AMFI or stock-master match, per user, so the same spelling never asks twice.
 */
@Entity
@Table(name = "instrument_aliases",
       uniqueConstraints = @UniqueConstraint(name = "uk_instrument_alias", columnNames = {"user_id", "kind", "raw_name_norm", "folio_key"}),
       indexes = @Index(name = "idx_instrument_alias_user", columnList = "user_id, kind, status"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InstrumentAlias {

    public enum Kind { SCHEME, EQUITY }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Kind kind;

    /** The spelling, lower-cased with punctuation collapsed. */
    @Column(name = "raw_name_norm", nullable = false, length = 200)
    private String rawNameNorm;

    /** The folio as last seen, trailing four characters only. */
    @Column(length = 60)
    private String folio;

    /** The folio's trailing four characters, or empty; part of the unique key because a null would not collide. */
    @Column(name = "folio_key", nullable = false, length = 60)
    private String folioKey;

    /** The AMFI scheme code, or the stock symbol. */
    @Column(name = "resolved_code", length = 40)
    private String resolvedCode;

    @Column(length = 20)
    private String isin;

    @Column(name = "resolved_name", length = 200)
    private String resolvedName;

    @Column(name = "source_review_item_id")
    private Long sourceReviewItemId;

    @Column(precision = 5, scale = 4)
    private BigDecimal confidence;

    @Column(name = "confirm_count", nullable = false)
    private int confirmCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LearningStatus status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
