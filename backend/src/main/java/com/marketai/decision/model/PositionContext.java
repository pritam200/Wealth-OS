package com.marketai.decision.model;

/**
 * What the user already owns, as far as it is known. Null fields are unknown, not zero.
 *
 * @param held                     true when the user holds the instrument
 * @param unrealisedPct            gain/loss on cost, %
 * @param holdingDays              days since the earliest lot still held
 * @param weightOfTotalAssetsPct   this position as % of total assets (net-worth basis, not just equity)
 * @param weightOfEquityPct        this position as % of the equity book
 * @param sectorWeightOfEquityPct  the instrument's sector as % of direct-stock equity (stocks only)
 * @param redundantWith            for a fund: another held fund whose daily returns move almost identically
 * @param redundancyCorrelation    the correlation behind {@code redundantWith}
 * @param concentration            exposure including holdings through funds, for the caps; null when not computed
 */
public record PositionContext(boolean held,
                              Double unrealisedPct,
                              Long holdingDays,
                              Double weightOfTotalAssetsPct,
                              Double weightOfEquityPct,
                              Double sectorWeightOfEquityPct,
                              String sector,
                              String redundantWith,
                              Double redundancyCorrelation,
                              Concentration concentration) {

    public PositionContext(boolean held, Double unrealisedPct, Long holdingDays, Double weightOfTotalAssetsPct,
                           Double weightOfEquityPct, Double sectorWeightOfEquityPct, String sector,
                           String redundantWith, Double redundancyCorrelation) {
        this(held, unrealisedPct, holdingDays, weightOfTotalAssetsPct, weightOfEquityPct, sectorWeightOfEquityPct, sector,
                redundantWith, redundancyCorrelation, null);
    }

    public static PositionContext notHeld() {
        return new PositionContext(false, null, null, null, null, null, null, null, null);
    }

    /** Not held, but the user's existing exposure to its sector is known. */
    public static PositionContext notHeldIn(String sector, Double sectorWeightOfEquityPct) {
        return new PositionContext(false, null, null, null, null, sectorWeightOfEquityPct, sector, null, null);
    }

    public PositionContext withConcentration(Concentration c) {
        return new PositionContext(held, unrealisedPct, holdingDays, weightOfTotalAssetsPct, weightOfEquityPct,
                sectorWeightOfEquityPct, sector, redundantWith, redundancyCorrelation, c);
    }

    /** The single-stock weight the cap is judged on: look-through when available, else direct. */
    public Double capWeightPct() {
        return concentration != null && concentration.singleStockPctOfAssets() != null
                ? concentration.singleStockPctOfAssets() : weightOfTotalAssetsPct;
    }

    /** The sector weight the cap is judged on: look-through when available, else direct. */
    public Double capSectorPct() {
        return concentration != null && concentration.sectorPctOfEquity() != null
                ? concentration.sectorPctOfEquity() : sectorWeightOfEquityPct;
    }
}
