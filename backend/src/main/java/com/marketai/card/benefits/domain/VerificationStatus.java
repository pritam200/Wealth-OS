package com.marketai.card.benefits.domain;

public enum VerificationStatus {
    /** Backed by a quote found in an official source. */
    VERIFIED,
    /** Some fields missing, or official sources disagree. */
    PARTIAL,
    /** Read by the model but not backed by a quote found in an official source. */
    UNVERIFIED,
    /** The official source says the benefit has ended. */
    DISCONTINUED;

    public static VerificationStatus parse(String s) {
        if (s == null) return null;
        try { return valueOf(s.trim().toUpperCase(java.util.Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
    }
}
