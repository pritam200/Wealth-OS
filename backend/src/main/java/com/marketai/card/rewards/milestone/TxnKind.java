package com.marketai.card.rewards.milestone;

/** What a card transaction is, for deciding whether it counts toward a milestone. */
public enum TxnKind {
    /** An ordinary purchase (or the reversal of one). */
    SPEND,
    /** Annual fee, interest, late charge, GST on a fee: never counts. */
    FEE,
    /** ATM or cash advance. */
    CASH,
    /** Converted to EMI, or an EMI instalment. */
    EMI
}
