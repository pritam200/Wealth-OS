package com.marketai.card.rewards.valuation;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One prospective purchase.
 *
 * @param category        a CardCatalog category, already resolved from the merchant where possible
 * @param online          null when unknown; channel-specific rules are then skipped
 * @param annualCardSpend spend on this card so far in its anniversary year; null when unknown, which
 *                        places slab-based programmes in their lowest slab
 */
public record SpendContext(BigDecimal amount, String category, String merchant, String mcc,
                           Boolean online, LocalDate date, BigDecimal annualCardSpend) {
}
