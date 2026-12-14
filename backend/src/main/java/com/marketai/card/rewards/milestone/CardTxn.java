package com.marketai.card.rewards.milestone;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One transaction on a card. {@code amount} is signed: positive for a purchase, negative for a refund
 * or reversal, so a window's total is already net.
 *
 * @param category an earn-engine category (CardCatalog), "Other" when unknown
 * @param mcc      null: neither expenses nor statement lines carry a merchant category code
 */
public record CardTxn(LocalDate date, BigDecimal amount, TxnKind kind, String category, String merchant,
                      String text, String mcc, boolean fromStatement) {

    public boolean refund() { return amount.signum() < 0; }
}
