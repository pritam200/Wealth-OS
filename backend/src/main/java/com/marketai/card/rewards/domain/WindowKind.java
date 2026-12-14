package com.marketai.card.rewards.domain;

/** How the period a milestone is measured over is drawn. */
public enum WindowKind {
    CALENDAR_MONTH,
    CALENDAR_QUARTER,
    /** Three-month quarters that start on {@code windowAnchorDay} of Dec, Mar, Jun and Sep (ICICI's 26th to 25th). */
    OFFSET_QUARTER,
    /** The billing cycle that ends on the card's statement day. */
    STATEMENT_CYCLE,
    /** The year starting on each anniversary of the card's issue date. */
    CARD_YEAR,
    /** {@code windowDays} days starting on the card's issue date. */
    DAYS_FROM_ISSUE;

    /** Whether the window cannot be placed without the card's issue date. */
    public boolean needsIssueDate() { return this == CARD_YEAR || this == DAYS_FROM_ISSUE; }
}
