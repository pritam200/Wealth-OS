package com.marketai.mf.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Turns the rupees a fund house paid out into the units that were redeemed, when no document
 * states the units. Units are the proceeds divided by the NAV published for the redemption day,
 * limited to what was held on that day.
 *
 * <p>A payout is net of nothing this method can see, and the NAV day is the request day while the
 * credit lands days later, so the quotient is an estimate. Two things follow. A quotient up to a few
 * units short of what was held, or modestly above it, is the whole holding being redeemed — a
 * redemption of "all units" is the common case, and the proceeds themselves are the one figure the
 * bank stated. A quotient far above the holding means purchases are missing from the ledger, and
 * is never clamped silently.
 */
public final class MfRedemptionPricing {

    /** How far above the units held the implied units may be and still read as redeeming everything. */
    public static final BigDecimal DEFAULT_OVERSHOOT = new BigDecimal("0.10");
    private static final BigDecimal ROUNDING_SLACK = new BigDecimal("0.005");

    public enum Kind {
        /** Fewer units than held: a partial redemption. */
        PARTIAL,
        /** Everything held — stated, or an implied quantity close enough to it. */
        FULL,
        /** More units than were held, by more than the tolerance. */
        EXCEEDS_HOLDING
    }

    /**
     * @param units       the units to redeem (the holding for FULL; the implied quantity otherwise)
     * @param price       proceeds ÷ units, so units × price equals the credited amount
     * @param impliedUnits proceeds ÷ NAV, before any limit to the holding
     */
    public record Priced(BigDecimal units, BigDecimal price, Kind kind, BigDecimal impliedUnits) { }

    private MfRedemptionPricing() { }

    /** How far below the units held the implied units may be when the request said "all units". */
    static final BigDecimal ALL_UNITS_SHORTFALL = new BigDecimal("0.10");

    public static Priced price(BigDecimal proceeds, BigDecimal nav, BigDecimal heldOnDate, BigDecimal overshoot) {
        return price(proceeds, nav, heldOnDate, overshoot, false);
    }

    /**
     * @param allUnits the request asked for every unit ("All Free Units"): it redeems the whole holding, so a quotient
     *                 a little short of it (the NAV day is not the credit day, and an estimated purchase is an estimate)
     *                 is still all of it, with no residue left behind.
     */
    public static Priced price(BigDecimal proceeds, BigDecimal nav, BigDecimal heldOnDate, BigDecimal overshoot, boolean allUnits) {
        if (proceeds == null || proceeds.signum() <= 0 || nav == null || nav.signum() <= 0) {
            throw new IllegalArgumentException("Proceeds and NAV must be positive");
        }
        BigDecimal held = heldOnDate == null ? BigDecimal.ZERO : heldOnDate;
        BigDecimal tolerance = overshoot == null ? DEFAULT_OVERSHOOT : overshoot;
        BigDecimal implied = proceeds.divide(nav, 4, RoundingMode.HALF_UP);
        if (held.signum() <= 0) return new Priced(implied, nav, Kind.EXCEEDS_HOLDING, implied);

        BigDecimal slack = held.multiply(ROUNDING_SLACK).max(new BigDecimal("0.001"));
        BigDecimal floor = allUnits ? held.multiply(BigDecimal.ONE.subtract(ALL_UNITS_SHORTFALL)) : held.subtract(slack);
        boolean everything = implied.compareTo(floor) >= 0
            && implied.compareTo(held.multiply(BigDecimal.ONE.add(tolerance))) <= 0;
        if (everything) {
            return new Priced(held, proceeds.divide(held, 4, RoundingMode.HALF_UP), Kind.FULL, implied);
        }
        if (implied.compareTo(held) < 0) {
            return new Priced(implied, proceeds.divide(implied, 4, RoundingMode.HALF_UP), Kind.PARTIAL, implied);
        }
        return new Priced(implied, nav, Kind.EXCEEDS_HOLDING, implied);
    }
}
