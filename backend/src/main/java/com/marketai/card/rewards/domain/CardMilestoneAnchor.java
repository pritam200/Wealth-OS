package com.marketai.card.rewards.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * The date a user's card was issued, which welcome offers and card-year thresholds count from. It is
 * not recoverable from transactions, so it is asked for rather than guessed.
 */
@Entity
@Table(name = "reward_card_anchor",
    uniqueConstraints = @UniqueConstraint(name = "uq_reward_card_anchor", columnNames = {"user_id", "card_id"}))
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CardMilestoneAnchor {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "card_id", nullable = false)
    private Long cardId;

    @Column(name = "issue_date", nullable = false)
    private LocalDate issueDate;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = LocalDateTime.now(); }
}
