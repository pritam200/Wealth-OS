package com.marketai.card.rewards.spi;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Read model of an airline / hotel programme and the rupee value assumed for one of its units. */
public record TransferPartnerView(String partnerKey, String partnerName, String kind, String unitName,
                                  BigDecimal assumedInrPerUnit, boolean estimate, String valuationBasis,
                                  String sourceUrl, LocalDate lastReviewedAt, boolean placeholder) {

    /** A value the engine may use: stated, or overridden by the user. */
    public boolean valued() { return !placeholder && assumedInrPerUnit != null; }
}
