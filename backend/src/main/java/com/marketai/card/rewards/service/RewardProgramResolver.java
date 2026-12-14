package com.marketai.card.rewards.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.rewards.spi.CardProductHintProvider;
import com.marketai.card.rewards.spi.RewardProgramView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Decides which reward programme a saved card belongs to.
 *
 * <p>A card's name usually settles it ("HDFC Regalia Gold"). When it does not (an IndusInd card
 * saved just as "IndusInd"), guessing the best variant would overstate what the user can redeem, so
 * the programme marked as the group's default (the least valuable one) is used and the match is
 * flagged {@code variantAssumed}, with the other candidates named so the user can confirm.
 */
@Component
@RequiredArgsConstructor
public class RewardProgramResolver {

    private final List<CardProductHintProvider> hints;

    public record Match(RewardProgramView program, boolean variantAssumed, List<String> alternatives) {}

    public Optional<Match> resolve(RewardCatalog catalog, Long userId, CreditCard card) {
        for (CardProductHintProvider hint : hints) {
            Optional<String> key = hint.programKeyFor(userId, card.getId());
            if (key.isPresent() && catalog.programs().containsKey(key.get())) {
                return Optional.of(new Match(catalog.programs().get(key.get()), false, List.of()));
            }
        }
        String name = lower(card.getName());
        String hay = (lower(card.getIssuer()) + " " + name).trim();

        List<RewardProgramView> candidates = new ArrayList<>();
        for (RewardProgramView p : catalog.programs().values()) {
            if (!containsAny(hay, p.issuerKeywords())) continue;
            if (containsAny(name, p.excludeKeywords())) continue;
            candidates.add(p);
        }

        RewardProgramView explicit = null;
        int bestLen = 0;
        for (RewardProgramView p : candidates) {
            int len = longestMatch(name, p.nameKeywords());
            if (len > bestLen) { bestLen = len; explicit = p; }
        }
        if (explicit != null) return Optional.of(new Match(explicit, false, List.of()));

        List<RewardProgramView> defaults = candidates.stream().filter(RewardProgramView::groupDefault).toList();
        if (defaults.isEmpty()) return Optional.empty();
        RewardProgramView chosen = defaults.get(0);
        List<String> alternatives = new ArrayList<>();
        for (RewardProgramView p : catalog.programs().values()) {
            if (p != chosen && chosen.variantGroup() != null && chosen.variantGroup().equals(p.variantGroup())) {
                alternatives.add(p.programName());
            }
        }
        return Optional.of(new Match(chosen, true, alternatives));
    }

    private static boolean containsAny(String text, String csv) {
        return longestMatch(text, csv) > 0;
    }

    private static int longestMatch(String text, String csv) {
        if (csv == null || csv.isBlank()) return 0;
        int best = 0;
        for (String k : csv.split(",")) {
            String key = k.trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty() && text.contains(key)) best = Math.max(best, key.length());
        }
        return best;
    }

    private static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).trim(); }
}
