package com.marketai.card.rewards.service;

import com.marketai.card.benefits.repo.CardVariantChoiceRepository;
import com.marketai.card.rewards.spi.CardProductHintProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * Reads the product the user confirmed in the benefits pipeline ({@code card_variant_choice}) and
 * translates it to a reward programme. Read-only: nothing in the pipeline is modified.
 *
 * <p>The pipeline distinguishes products the reward scheme does not (IDFC Millennia vs Wealth,
 * ICICI Coral vs Rubyx), so those fold into one programme here until their earn tables are verified
 * separately.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineVariantHintProvider implements CardProductHintProvider {

    private static final Map<String, String> PRODUCT_TO_PROGRAM = Map.of(
        "IDFC_FIRST_WEALTH", "IDFC_FIRST_REWARDS",
        "IDFC_FIRST_SELECT", "IDFC_FIRST_REWARDS",
        "IDFC_FIRST_CLASSIC", "IDFC_FIRST_REWARDS",
        "IDFC_FIRST_MILLENNIA", "IDFC_FIRST_REWARDS",
        "ICICI_CORAL", "ICICI_REWARDS",
        "ICICI_SAPPHIRO", "ICICI_REWARDS",
        "ICICI_RUBYX", "ICICI_REWARDS");

    private final CardVariantChoiceRepository choices;

    @Override
    public Optional<String> programKeyFor(Long userId, Long cardId) {
        if (userId == null || cardId == null) return Optional.empty();
        try {
            return choices.findByUserIdAndCardId(userId, cardId)
                .map(c -> PRODUCT_TO_PROGRAM.getOrDefault(c.getProductKey(), c.getProductKey()));
        } catch (RuntimeException e) {
            log.debug("Variant choice lookup unavailable: {}", e.getMessage());
            return Optional.empty();
        }
    }
}
