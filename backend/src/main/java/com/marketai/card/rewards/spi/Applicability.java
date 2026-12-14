package com.marketai.card.rewards.spi;

public enum Applicability {
    /** The card's variant is known to carry this milestone. */
    CONFIRMED,
    /** Only some variants carry it and this card's variant is not confirmed. */
    DEPENDS_ON_VARIANT
}
