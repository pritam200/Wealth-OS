package com.marketai.card.rewards.spi;

import java.util.Optional;

/**
 * Hook for a user-confirmed card variant. When a card's name cannot settle which variant it is (an
 * IndusInd card saved just as "IndusInd"), the valuation assumes the least valuable candidate and
 * says so. An implementation backed by the benefit pipeline's {@code card_variant_choice} table
 * returns the confirmed {@code programKey} so the assumption disappears.
 */
public interface CardProductHintProvider {

    Optional<String> programKeyFor(Long userId, Long cardId);
}
