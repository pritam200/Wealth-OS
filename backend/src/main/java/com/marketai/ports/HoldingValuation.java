package com.marketai.ports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Market movement on a user's holdings between two dates, valued from stored prices and NAVs on the
 * units actually held, so that net-worth attribution does not have to infer it as a leftover.
 */
public interface HoldingValuation {

    Movement marketMovement(Long userId, LocalDate from, LocalDate to);

    /**
     * @param amount value change on the positions that could be valued, less money put into them
     * @param positionsValued how many positions that covers
     * @param notValued one line per position left out and why (no price near a date, a split in the period…)
     */
    record Movement(BigDecimal amount, int positionsValued, List<String> notValued) {}
}
