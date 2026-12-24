package com.marketai.ports;

import java.math.BigDecimal;

/**
 * A mutual fund scheme's terms that decide what a redemption costs: its AMFI category, its exit
 * load and its declared tax type. Exit load and tax type are entered by the user from the scheme's
 * documents (SID/KIM); nothing here is assumed when they are not.
 */
public interface FundTerms {

    /** Never null; fields are null where unknown. */
    Terms terms(Long userId, String schemeCode, String isin);

    /**
     * @param exitLoad     null when no schedule has been entered (unknown, not "none")
     * @param taxTreatment EQUITY_ORIENTED | SPECIFIED | OTHER as entered; null when not entered
     */
    record Terms(String schemeCode, String amfiCategory, ExitLoad exitLoad, String taxTreatment, String source) {
        public static Terms unknown(String schemeCode) { return new Terms(schemeCode, null, null, null, null); }
    }

    /** Charged on units redeemed within {@code days} of purchase; {@code days == 0} means no exit load. */
    record ExitLoad(int days, BigDecimal rate) {
        public boolean none() { return days <= 0 || rate == null || rate.signum() == 0; }
        public boolean applies(long daysHeld) { return !none() && daysHeld < days; }
        public String describe() {
            return none() ? "no exit load"
                : rate.movePointRight(2).stripTrailingZeros().toPlainString() + "% if redeemed within " + days + " days";
        }
    }
}
