package com.marketai.decision.history;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** One recommendation as it was shown. Append-only: Hibernate never updates it and the database rejects changes. */
@Entity
@Immutable
@Table(name = "recommendation_history")
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RecommendationRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", updatable = false)
    private Long userId;
    @Column(name = "instrument_type", nullable = false, updatable = false, length = 16)
    private String instrumentType;
    @Column(nullable = false, updatable = false, length = 40)
    private String symbol;
    @Column(name = "scheme_code", updatable = false, length = 20)
    private String schemeCode;
    @Column(updatable = false, length = 300)
    private String name;
    @Column(nullable = false, updatable = false, length = 24)
    private String recommendation;
    @Column(nullable = false, updatable = false, length = 8)
    private String confidence;
    @Column(nullable = false, updatable = false, length = 12)
    private String horizon;
    @Column(name = "composite_score", updatable = false, precision = 6, scale = 2)
    private BigDecimal compositeScore;
    @Column(updatable = false, precision = 18, scale = 4)
    private BigDecimal price;
    @Column(name = "price_date", updatable = false)
    private LocalDate priceDate;
    @Column(name = "benchmark_symbol", updatable = false, length = 20)
    private String benchmarkSymbol;
    @Column(name = "benchmark_level", updatable = false, precision = 18, scale = 4)
    private BigDecimal benchmarkLevel;
    @Column(name = "data_quality", nullable = false, updatable = false, length = 24)
    private String dataQuality;
    @Column(name = "engine_version", nullable = false, updatable = false, length = 40)
    private String engineVersion;
    @Column(updatable = false, length = 1000)
    private String summary;
    @Column(updatable = false, columnDefinition = "text")
    private String reasoning;
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
