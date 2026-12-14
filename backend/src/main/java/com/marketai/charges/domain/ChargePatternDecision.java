package com.marketai.charges.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** What the user decided about a kind of charge description, applied to every similar charge from then on. */
@Entity
@Table(name = "charge_pattern_decisions",
    uniqueConstraints = @UniqueConstraint(name = "uq_charge_pattern_user_key", columnNames = {"user_id", "pattern_key"}))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class ChargePatternDecision {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "pattern_key", nullable = false, length = 200)
    private String patternKey;

    /** True when the user confirmed these are charges; false when they rejected them. */
    @Column(nullable = false)
    private boolean confirmed;

    @Column(name = "decided_at", nullable = false)
    @Builder.Default
    private Instant decidedAt = Instant.now();
}
