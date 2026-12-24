package com.marketai.decision.model;

import java.util.List;

/**
 * The exposure the single-stock and sector caps were judged on, and what it was built from.
 * Percentages are null when unknown, never zero.
 *
 * @param basis                   LOOK_THROUGH — every held fund's disclosure was used;
 *                                LOOK_THROUGH_PARTIAL — some were, the rest fell back to direct only;
 *                                DIRECT_ONLY_FALLBACK — funds are held but no disclosure could be used;
 *                                DIRECT_ONLY — no funds held, so direct holdings are the whole exposure
 * @param singleStockPctOfAssets  direct + via funds, % of total assets
 * @param viaFundsPctOfAssets     the part held through funds
 * @param sectorPctOfEquity       the sector's share of stocks held directly and through funds
 * @param matchedBy               how the stock was found in fund portfolios: ISIN, NAME, or null when it could not be
 * @param warnings                data-quality warnings, each starting with its code (LOOKTHROUGH_PARTIAL: …)
 */
public record Concentration(String basis, Double singleStockPctOfAssets, Double directPctOfAssets, Double viaFundsPctOfAssets,
                            Double sectorPctOfEquity, Double directSectorPctOfEquity, String sector, String matchedBy,
                            List<Disclosure> disclosures, List<String> warnings) {

    public static final String LOOK_THROUGH = "LOOK_THROUGH";
    public static final String LOOK_THROUGH_PARTIAL = "LOOK_THROUGH_PARTIAL";
    public static final String DIRECT_ONLY_FALLBACK = "DIRECT_ONLY_FALLBACK";
    public static final String DIRECT_ONLY = "DIRECT_ONLY";
    public static final String WARNING_CODE = "LOOKTHROUGH_PARTIAL";

    /**
     * One held fund and the disclosure used for it.
     *
     * @param status USED, STALE (older than the limit — not used) or MISSING (none imported, or the scheme is unresolved)
     */
    public record Disclosure(String schemeCode, String fundName, String asOf, String status, Double fundPctOfAssets) {}

    public boolean lookedThrough() {
        return LOOK_THROUGH.equals(basis) || LOOK_THROUGH_PARTIAL.equals(basis);
    }

    public String label() {
        return switch (basis) {
            case LOOK_THROUGH -> "Look-through";
            case LOOK_THROUGH_PARTIAL -> "Look-through (partial)";
            case DIRECT_ONLY_FALLBACK -> "Direct-only (fallback)";
            default -> "Direct-only (no funds held)";
        };
    }
}
