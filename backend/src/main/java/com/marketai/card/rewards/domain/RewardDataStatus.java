package com.marketai.card.rewards.domain;

/**
 * How well a stored fact is backed by an official issuer document. Mirrors the evidence ladder the
 * benefit-refresh pipeline uses, but is kept separate so valuation data can be updated without
 * depending on that pipeline's types.
 */
public enum RewardDataStatus {
    /** Read from an official issuer page or PDF. */
    VERIFIED,
    /** Official sources disagree, or only part of the fact is stated officially (the rest derived). */
    PARTIAL,
    /** Not backed by an official source; carried from a secondary source or an assumption. */
    UNVERIFIED,
    /** Looked for on official sources and not found. The value is absent, never guessed. */
    NOT_FOUND_ON_OFFICIAL_SOURCE;

    public boolean trusted() { return this == VERIFIED; }
}
