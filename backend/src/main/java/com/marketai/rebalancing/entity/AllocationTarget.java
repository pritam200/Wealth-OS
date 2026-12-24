package com.marketai.rebalancing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** The share of investable assets the user wants in one asset class. A user's targets sum to 100. */
@Entity
@Table(name = "allocation_targets",
    uniqueConstraints = @UniqueConstraint(name = "uq_allocation_target_user_class", columnNames = {"user_id", "asset_class"}))
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AllocationTarget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** EQUITY | DEBT | GOLD | CASH | OTHER */
    @Column(name = "asset_class", nullable = false, length = 20)
    private String assetClass;

    @Column(name = "target_pct", nullable = false, precision = 5, scale = 2)
    private BigDecimal targetPct;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
