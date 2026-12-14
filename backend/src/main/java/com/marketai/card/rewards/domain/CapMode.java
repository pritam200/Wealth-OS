package com.marketai.card.rewards.domain;

public enum CapMode {
    /** The cap bounds all points the rule awards; spend beyond it earns nothing from this rule. */
    TOTAL,
    /** The cap bounds only the points above the base rate; the base rate keeps earning past it. */
    BONUS_ONLY
}
