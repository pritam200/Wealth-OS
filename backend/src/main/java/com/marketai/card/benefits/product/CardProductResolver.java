package com.marketai.card.benefits.product;

import com.marketai.card.benefits.domain.CardVariantChoice;
import com.marketai.card.benefits.repo.CardVariantChoiceRepository;
import com.marketai.card.entity.CreditCard;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Works out which product a saved card is from its stored name and issuer. A name that names one
 * variant settles it; one that does not (or names several) leaves every variant of the issuer as a
 * candidate and the benefits are shown as unconfirmed until the user picks.
 */
@Component
public class CardProductResolver {

    private final CardVariantChoiceRepository choices;

    public CardProductResolver(CardVariantChoiceRepository choices) { this.choices = choices; }

    public ProductResolution resolve(CreditCard card) {
        Optional<CardVariantChoice> chosen = card.getId() == null ? Optional.empty()
            : choices.findByUserIdAndCardId(card.getUserId(), card.getId());
        return resolve(card, chosen.flatMap(c -> CardProductRegistry.byKey(c.getProductKey())).orElse(null));
    }

    /** Pure form of {@link #resolve(CreditCard)} for a known user choice. */
    public static ProductResolution resolve(CreditCard card, CardProduct userChoice) {
        if (userChoice != null) return new ProductResolution(userChoice, List.of(userChoice), true, userChoice.issuer());
        String issuer = issuerOf(card);
        if (issuer == null) return ProductResolution.unsupported();
        Set<String> tokens = tokens(card.getName());
        List<CardProduct> all = CardProductRegistry.forIssuer(issuer);
        List<CardProduct> matches = new ArrayList<>();
        int best = 0;
        for (CardProduct p : all) {
            if (!tokens.containsAll(p.aliases())) continue;
            if (p.aliases().size() > best) { best = p.aliases().size(); matches.clear(); }
            if (p.aliases().size() == best) matches.add(p);
        }
        if (matches.size() == 1) return new ProductResolution(matches.get(0), matches, true, issuer);
        return new ProductResolution(null, matches.isEmpty() ? all : matches, false, issuer);
    }

    static String issuerOf(CreditCard card) {
        String haystack = (norm(card.getIssuer()) + " " + norm(card.getName())).trim();
        for (var e : CardProductRegistry.ISSUER_WORDS.entrySet()) {
            for (String w : e.getValue()) if (haystack.contains(w)) return e.getKey();
        }
        return null;
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replace("+", " plus ").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    private static Set<String> tokens(String name) {
        String n = norm(name).replace("money back", "moneyback");
        return new HashSet<>(Arrays.asList(n.split(" ")));
    }
}
