package com.marketai.card.rewards.domain;

public enum RuleKind {
    /** The everyday rate, used when nothing more specific applies. */
    BASE,
    /** A more specific rate (a category, a merchant, a weekend). May be higher or lower than the base. */
    ACCELERATED,
    /** Earns nothing (fuel, rent, wallet loads...). */
    EXCLUDED
}
