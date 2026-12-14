package com.marketai.charges.domain;

/**
 * DETECTED: matched a rule with enough confidence to count. POSSIBLE: a weak match the user is
 * asked to confirm; it is shown but kept out of totals. USER_CONFIRMED and REJECTED record the user's
 * decision; a rejected row never counts.
 */
public enum ChargeStatus {
    DETECTED, POSSIBLE, USER_CONFIRMED, REJECTED;

    public boolean counts() { return this == DETECTED || this == USER_CONFIRMED; }
}
