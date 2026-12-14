package com.marketai.card.rewards.milestone;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.domain.CardMilestoneAnchor;
import com.marketai.card.rewards.repo.CardMilestoneAnchorRepository;
import com.marketai.card.rewards.service.RewardCatalog;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.spi.Applicability;
import com.marketai.card.rewards.spi.MilestoneProgressProvider;
import com.marketai.card.rewards.spi.MilestoneView;
import com.marketai.card.rewards.spi.RewardProgramView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;

/**
 * Progress on each stored milestone for a card, counted from the card's real transactions. Windows that
 * start at the issue date use the date the user has saved for the card; without it they report that
 * they need it instead of guessing.
 */
@Component
@RequiredArgsConstructor
public class MilestoneTracker implements MilestoneProgressProvider {

    /** How far back a card must have a transaction for its history to count as tracked. */
    static final int RECENT_DAYS = 120;
    private static final int MAX_LOOKBACK_DAYS = 800;

    private final RewardCatalogService catalogService;
    private final CreditCardRepository cards;
    private final CardMilestoneAnchorRepository anchors;
    private final CardTransactionService transactions;

    @Override
    public List<MilestoneProgress> progressFor(Long userId, Long cardId, String programKey, LocalDate on,
                                               boolean variantAssumed) {
        Optional<CreditCard> card = cards.findByIdAndUserId(cardId, userId);
        if (card.isEmpty()) return List.of();
        RewardCatalog catalog = catalogService.load();
        RewardProgramView program = catalog.programs().get(programKey);
        if (program == null || program.milestones().isEmpty()) return List.of();
        return compute(userId, card.get(), program.milestones(), on, variantAssumed);
    }

    List<MilestoneProgress> compute(Long userId, CreditCard card, List<MilestoneView> milestones, LocalDate on,
                                    boolean variantAssumed) {
        MilestoneWindows.Inputs base = new MilestoneWindows.Inputs(null, null, card.getBillingDay(),
            issueDate(userId, card.getId()).orElse(null));

        LocalDate from = on.minusDays(RECENT_DAYS);
        for (MilestoneView m : milestones) {
            MilestoneWindows.Inputs in = inputs(m, base);
            Optional<MilestoneWindows.Window> cur = MilestoneWindows.current(m.windowKind(), in, on);
            Optional<MilestoneWindows.Window> prev = MilestoneWindows.previous(m.windowKind(), in, on);
            if (cur.isPresent() && cur.get().start().isBefore(from)) from = cur.get().start();
            if (prev.isPresent() && prev.get().start().isBefore(from)) from = prev.get().start();
        }
        LocalDate floor = on.minusDays(MAX_LOOKBACK_DAYS);
        if (from.isBefore(floor)) from = floor;

        List<CardTxn> ledger = transactions.ledger(userId, card, from, on);
        LocalDate recent = on.minusDays(RECENT_DAYS);
        boolean hasData = ledger.stream().anyMatch(t -> t.date() != null && !t.date().isBefore(recent));

        List<MilestoneProgress> out = new ArrayList<>();
        for (MilestoneView m : milestones) {
            out.add(MilestoneCalculator.compute(m, ledger, on, inputs(m, base),
                applicability(m, card.getName(), variantAssumed), hasData));
        }
        return out;
    }

    private static MilestoneWindows.Inputs inputs(MilestoneView m, MilestoneWindows.Inputs base) {
        return new MilestoneWindows.Inputs(m.windowDays(), m.windowAnchorDay(), base.billingDay(), base.issueDate());
    }

    /**
     * A milestone listing no variants, or "*", belongs to the whole programme; one listing variants belongs to
     * the card only when its name says it is one of them. An unconfirmed variant never confirms a
     * milestone that depends on the variant.
     */
    public static Applicability applicability(MilestoneView m, String cardName, boolean variantAssumed) {
        List<String> variants = m.appliesList();
        if (variants.contains("*")) return Applicability.CONFIRMED;
        if (variantAssumed) return Applicability.DEPENDS_ON_VARIANT;
        if (variants.isEmpty()) return Applicability.CONFIRMED;
        String name = cardName == null ? "" : cardName.toLowerCase(Locale.ROOT);
        return variants.stream().anyMatch(name::contains) ? Applicability.CONFIRMED : Applicability.DEPENDS_ON_VARIANT;
    }

    public Optional<LocalDate> issueDate(Long userId, Long cardId) {
        return anchors.findByUserIdAndCardId(userId, cardId).map(CardMilestoneAnchor::getIssueDate);
    }

    /** Saves (or clears, when {@code issueDate} is null) the date the card was issued. */
    public void setIssueDate(Long userId, Long cardId, LocalDate issueDate) {
        Optional<CardMilestoneAnchor> existing = anchors.findByUserIdAndCardId(userId, cardId);
        if (issueDate == null) {
            existing.ifPresent(anchors::delete);
            return;
        }
        CardMilestoneAnchor a = existing.orElseGet(() -> CardMilestoneAnchor.builder().userId(userId).cardId(cardId).build());
        a.setIssueDate(issueDate);
        anchors.save(a);
    }
}
