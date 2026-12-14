package com.marketai.card.rewards.repo;

import com.marketai.card.rewards.domain.CardMilestoneAnchor;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CardMilestoneAnchorRepository extends JpaRepository<CardMilestoneAnchor, Long> {
    Optional<CardMilestoneAnchor> findByUserIdAndCardId(Long userId, Long cardId);
}
