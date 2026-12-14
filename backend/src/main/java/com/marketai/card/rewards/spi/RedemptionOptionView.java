package com.marketai.card.rewards.spi;

import com.marketai.card.rewards.domain.RedemptionType;
import com.marketai.card.rewards.domain.RewardDataStatus;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Read model of one redemption route. {@code valuePerPoint} is null for a transfer (valued through
 * its partner) and for a route whose rupee value the issuer does not state.
 */
public record RedemptionOptionView(String optionKey, String label, RedemptionType type, String partnerKey,
                                   BigDecimal pointsIn, BigDecimal unitsOut, BigDecimal valuePerPoint,
                                   Long minPoints, Long maxPointsPerMonth, BigDecimal maxBalanceFraction,
                                   BigDecimal feeFlat, BigDecimal feeGstRate,
                                   RewardDataStatus status, String sourceUrl, LocalDate lastVerifiedAt,
                                   String notes) {

    public boolean isTransfer() { return type != null && type.isTransfer(); }

    /** Whether this route can be given a rupee value at all. */
    public boolean valuable() {
        return isTransfer()
            ? pointsIn != null && unitsOut != null && pointsIn.signum() > 0 && partnerKey != null
            : valuePerPoint != null;
    }
}
