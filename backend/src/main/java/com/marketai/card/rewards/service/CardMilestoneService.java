package com.marketai.card.rewards.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.CardMilestonesResponse;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.milestone.MilestoneTracker;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.rewards.valuation.PointValuator;
import com.marketai.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Milestone progress for one card, plus the issue date its card-year and welcome windows count from. */
@Service
@RequiredArgsConstructor
public class CardMilestoneService {

    private final CreditCardRepository cards;
    private final RewardCatalogService catalogService;
    private final RewardProgramResolver resolver;
    private final MilestoneAssembler assembler;
    private final MilestoneTracker tracker;

    public CardMilestonesResponse milestones(Long userId, Long cardId, String modeParam, Map<String, BigDecimal> partnerValues) {
        CreditCard card = owned(userId, cardId);
        RewardCatalog catalog = catalogService.load();
        Optional<RewardProgramResolver.Match> match = resolver.resolve(catalog, userId, card);
        LocalDate issue = tracker.issueDate(userId, cardId).orElse(null);
        if (match.isEmpty()) {
            return new CardMilestonesResponse(cardId, card.getName(), null, false, issue, List.of(),
                List.of("This card's reward programme is not in the valuation data, so it has no stored milestones."));
        }
        RewardProgramView program = match.get().program();
        ValuationMode mode = ValuationMode.parse(modeParam);
        var valuation = PointValuator.value(program, catalog.partners(), partnerValues, BestCardService.REFERENCE_BATCH,
            mode, null, true);
        var result = assembler.assemble(userId, cardId, program.programKey(), match.get().variantAssumed(), LocalDate.now(),
            valuation, mode, null);
        return new CardMilestonesResponse(cardId, card.getName(), program.programKey(), match.get().variantAssumed(), issue,
            result.milestones(), result.caveats());
    }

    public void setIssueDate(Long userId, Long cardId, LocalDate issueDate) {
        owned(userId, cardId);
        if (issueDate != null && issueDate.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("The issue date cannot be in the future.");
        }
        tracker.setIssueDate(userId, cardId, issueDate);
    }

    private CreditCard owned(Long userId, Long cardId) {
        return cards.findByIdAndUserId(cardId, userId).orElseThrow(() -> new ResourceNotFoundException("Card", "id", cardId));
    }
}
