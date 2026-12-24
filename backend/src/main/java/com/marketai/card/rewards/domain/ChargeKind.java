package com.marketai.card.rewards.domain;

/** What a friction charge is levied on. */
public enum ChargeKind {
    /** Spend in a foreign currency. */
    FOREX_MARKUP,
    /** Spend in rupees abroad, or with a merchant in India registered overseas (dynamic currency conversion). */
    DCC_MARKUP,
    CASH_ADVANCE,
    /** A fee on one kind of spend (rent, fuel, utilities, wallet loads, gaming, education apps) above a threshold. */
    CATEGORY_FEE,
    /** A lounge visit charged to the card (outside the free quota, or guests). */
    LOUNGE_VISIT,
    REDEMPTION_FEE,
    /** Fee for an optional programme the cardholder enrols in. */
    PROGRAM_FEE,
    OTHER;

    public static ChargeKind parse(String s) {
        if (s == null) return null;
        try { return valueOf(s.trim().toUpperCase(java.util.Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
    }
}
