package com.marketai.card.benefits.detect;

import com.marketai.card.benefits.domain.BenefitCategory;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * A benefit's identity within a product: its category plus the sorted significant words of its
 * name. "Complimentary Domestic Lounge Access" and "Domestic lounge access" are the same benefit;
 * "International lounge access" is not.
 */
public final class BenefitKeys {

    private BenefitKeys() {}

    private static final Set<String> FILLER = Set.of(
        "a", "an", "the", "of", "for", "and", "on", "to", "with", "at", "in", "per", "your", "by", "from",
        "complimentary", "free", "benefit", "benefits", "access", "card", "credit", "special", "exclusive", "offer", "offers");

    public static String of(BenefitCategory category, String name) {
        TreeSet<String> words = new TreeSet<>(words(name));
        words.removeAll(FILLER);
        if (words.isEmpty()) words.addAll(words(name));
        String key = category + ":" + String.join("-", words);
        return key.length() > 160 ? key.substring(0, 160) : key;
    }

    /** Significant words of a name, for fuzzy matching. */
    public static Set<String> significantWords(String name) {
        Set<String> w = new TreeSet<>(words(name));
        w.removeAll(FILLER);
        return w.isEmpty() ? new TreeSet<>(words(name)) : w;
    }

    private static Set<String> words(String name) {
        Set<String> out = new TreeSet<>();
        if (name == null) return out;
        for (String w : name.toLowerCase(Locale.ROOT).replace("+", " plus ").split("[^\\p{L}\\p{N}]+")) {
            if (w.isEmpty()) continue;
            out.add(w.length() > 3 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w);
        }
        return out;
    }

    /** Jaccard similarity of two word sets, 0 to 1. */
    public static double similarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 1.0;
        long inter = a.stream().filter(b::contains).count();
        long union = a.size() + b.size() - inter;
        return union == 0 ? 0 : (double) inter / union;
    }

    static Set<String> tokens(String text) {
        return text == null ? Set.of() : new TreeSet<>(Arrays.asList(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
    }
}
