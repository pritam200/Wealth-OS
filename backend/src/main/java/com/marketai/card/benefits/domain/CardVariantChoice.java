package com.marketai.card.benefits.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/** Which product a user says one of their cards is, when its name leaves that open. */
@Entity
@Table(name = "card_variant_choice",
    uniqueConstraints = @UniqueConstraint(name = "uq_card_variant_choice_card", columnNames = {"user_id", "card_id"}))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class CardVariantChoice {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "card_id", nullable = false)
    private Long cardId;

    @Column(name = "product_key", nullable = false, length = 60)
    private String productKey;

    @Column(name = "confirmed_at", nullable = false)
    @Builder.Default
    private Instant confirmedAt = Instant.now();
}
