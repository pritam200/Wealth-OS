package com.marketai.gmail.parser;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One spelling for a listed company's name, so the way a contract note abbreviates it and the way
 * the exchange lists it compare equal: "POWER FIN CORP LTD." and "Power Finance Corporation
 * Limited" are both "POWER FINANCE".
 */
public final class SecurityNames {

    private SecurityNames() {}

    /** Abbreviations contract notes use, with what they stand for. */
    private static final Map<String, String> EXPANSIONS = Map.ofEntries(
        Map.entry("FIN", "FINANCE"), Map.entry("FINL", "FINANCIAL"), Map.entry("FINCORP", "FINANCE"),
        Map.entry("CORP", "CORPORATION"), Map.entry("INDS", "INDUSTRIES"), Map.entry("INDL", "INDUSTRIAL"),
        Map.entry("ENGG", "ENGINEERING"), Map.entry("ENGR", "ENGINEERING"), Map.entry("INFRA", "INFRASTRUCTURE"),
        Map.entry("BK", "BANK"), Map.entry("CHEM", "CHEMICALS"), Map.entry("CHEMS", "CHEMICALS"),
        Map.entry("PHARMACEUTICALS", "PHARMA"), Map.entry("TECHS", "TECHNOLOGIES"),
        Map.entry("INTL", "INTERNATIONAL"), Map.entry("NATL", "NATIONAL"), Map.entry("MFG", "MANUFACTURING"),
        Map.entry("LTD", "LIMITED"), Map.entry("LIMITE", "LIMITED"), Map.entry("LIMIT", "LIMITED"),
        Map.entry("LIMI", "LIMITED"), Map.entry("LT", "LIMITED"), Map.entry("PVT", "PRIVATE"));

    /** Words that only say what kind of company it is. */
    private static final Set<String> SUFFIX = Set.of(
        "LIMITED", "PRIVATE", "CORPORATION", "COMPANY", "CO", "INC", "PLC", "THE");

    /** Upper-cased words of {@code raw}, punctuation dropped and "&" kept. */
    private static String[] words(String raw) {
        String s = raw == null ? "" : raw.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9&]+", " ").trim();
        return s.isEmpty() ? new String[0] : s.split(" ");
    }

    /**
     * The company's distinguishing words: abbreviations spelled out, corporate suffixes
     * removed, joined with single spaces ("POWER FIN CORP LTD." → "POWER FINANCE").
     */
    public static String canonical(String raw) {
        StringBuilder out = new StringBuilder();
        for (String w : words(raw)) {
            String full = EXPANSIONS.getOrDefault(w, w);
            if (SUFFIX.contains(full)) continue;
            if (out.length() > 0) out.append(' ');
            out.append(full);
        }
        return out.toString();
    }

    /** {@link #canonical} with the spaces taken out, for finding a name inside a line of text. */
    public static String squashed(String raw) {
        return canonical(raw).replaceAll("[^A-Z0-9]", "");
    }
}
