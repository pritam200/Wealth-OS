package com.marketai.decision.model;

import java.util.Locale;

/** The investor's holding horizon — it changes which evidence matters, not what the evidence says. */
public enum Horizon {
    SHORT("0–1 year"),
    MEDIUM("1–3 years"),
    LONG("3–5 years"),
    VERY_LONG("5–10+ years");

    private final String label;

    Horizon(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean isLongTerm() {
        return this == LONG || this == VERY_LONG;
    }

    /** Unknown or blank input falls back to LONG, which is stated on the decision as an assumption. */
    public static Horizon parse(String s) {
        if (s == null || s.isBlank()) return LONG;
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return LONG;
        }
    }
}
