package com.marketai.redemption.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** One redemption that paid for a purchase: which sale, and how much of the purchase it paid for. */
public record PurchaseFunding(Long redemptionId, String symbol, String fundName, String redemptionType,
                              LocalDate redemptionDate, BigDecimal amount) {}
