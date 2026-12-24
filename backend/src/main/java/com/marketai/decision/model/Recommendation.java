package com.marketai.decision.model;

/**
 * The only labels the decision engine emits. {@link #INSUFFICIENT_DATA} is not a soft HOLD: it
 * means the evidence does not support any decision yet, and the UI must not render it as one.
 */
public enum Recommendation {
    STRONG_BUY("STRONG BUY"),
    BUY("BUY"),
    HOLD("HOLD"),
    PARTIAL_SELL("PARTIAL SELL"),
    SELL("SELL"),
    AVOID("AVOID"),
    INSUFFICIENT_DATA("INSUFFICIENT DATA — DO NOT MAKE A DECISION YET");

    private final String label;

    Recommendation(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean isBuy() {
        return this == STRONG_BUY || this == BUY;
    }

    public boolean isSell() {
        return this == PARTIAL_SELL || this == SELL;
    }
}
