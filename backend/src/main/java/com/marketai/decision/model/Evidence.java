package com.marketai.decision.model;

/**
 * One item shown behind a decision, tagged with what kind of statement it is so the UI can keep
 * reported facts, our own arithmetic, our assumptions and model opinion visibly apart.
 */
public record Evidence(Kind kind, String label, String value, String source, String asOf, String note) {

    public enum Kind {
        /** Reported by a data provider (price, NAV, reported ROE). */
        FACT,
        /** Computed here from facts (CAGR, Sharpe, 200-DMA). */
        CALCULATION,
        /** A parameter we chose (risk-free rate, horizon default, concentration limit). */
        ASSUMPTION,
        /** A judgement — a score or an AI research view. */
        OPINION
    }

    public static Evidence fact(String label, String value, String source, String asOf) {
        return new Evidence(Kind.FACT, label, value, source, asOf, null);
    }

    public static Evidence calc(String label, String value, String note) {
        return new Evidence(Kind.CALCULATION, label, value, "Computed", null, note);
    }

    public static Evidence assumption(String label, String value, String note) {
        return new Evidence(Kind.ASSUMPTION, label, value, null, null, note);
    }
}
