package com.marketai.card.rewards.spi;

public enum MilestoneStatus {
    /** The window is open and the threshold is not met yet. */
    IN_PROGRESS,
    /** The threshold is met in the current window (or the closed window it was measured over). */
    ACHIEVED,
    /** A fixed window (welcome offer) closed with the threshold unmet. */
    MISSED,
    /** The card has no attributable transactions, so no progress can be stated. */
    NO_DATA,
    /** The window starts at the card's issue date, which is not known. */
    NEEDS_ISSUE_DATE,
    /** The window follows the statement cycle, and the card has no billing day saved. */
    NEEDS_BILLING_DAY,
    /** Dated out: the offer is not in force on this date. */
    NOT_IN_FORCE
}
