package com.marketai.card.benefits.repo;

import com.marketai.card.benefits.domain.CardVariantChoice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CardVariantChoiceRepository extends JpaRepository<CardVariantChoice, Long> {
    Optional<CardVariantChoice> findByUserIdAndCardId(Long userId, Long cardId);
    List<CardVariantChoice> findByUserId(Long userId);
    void deleteByUserIdAndCardId(Long userId, Long cardId);
}
