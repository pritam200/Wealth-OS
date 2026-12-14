package com.marketai.card.rewards.domain;

import java.util.Locale;

public enum ValuationMode {
    /** Only routes that pay money against what you owe: guaranteed, no trip or purchase needed. */
    CASH_FLOOR,
    /** Highest realistic value across every route, including transfer partners at assumed rates. */
    BEST_AVAILABLE,
    /** The user's stated preference: cashback, vouchers, travel, or one specific partner. */
    USER_GOAL;

    public static ValuationMode parse(String s) {
        if (s == null || s.isBlank()) return BEST_AVAILABLE;
        try {
            return valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return BEST_AVAILABLE;
        }
    }
}
