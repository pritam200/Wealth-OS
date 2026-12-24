package com.marketai.analystreport;

import java.time.Instant;
import java.util.List;

/**
 * An explanatory report on one decision. Everything except {@link #narrative} is produced by code
 * from the decision engine's output; the narrative is model-written commentary that was
 * validated against that output (same rating, only known figures, only known citations).
 *
 * @param status       OK — narrative present; UNAVAILABLE — the deterministic part only, with the reason
 * @param ratingDate   the date of the price the decision used; nothing dated later is shown
 */
public record AnalystReport(String status, String statusReason, String assetType, String symbol, String name,
                            String ratingDate, EngineAudit audit, List<Row> snapshot, List<Row> trend,
                            List<NewsItem> news, List<PillarRow> pillars, List<Row> scenarios, List<String> missingLedger,
                            Narrative narrative, List<String> removedFigures, String model, String promptVersion,
                            Instant generatedAt) {

    public static final String MISSING = "MISSING / NOT SCORED";

    /**
     * @param capsBasis   Look-through, Look-through (partial), Direct-only (fallback), Direct-only (no funds held), or Not evaluated
     * @param capsScope   what the caps were measured against, in words
     * @param capsDisclosures each held fund's disclosure and whether it was used
     * @param capsWarnings data-quality warnings (LOOKTHROUGH_PARTIAL: …); they never block the rating
     * @param lowConfidenceFallback a BUY/SELL was softened because confidence was too low
     */
    public record EngineAudit(String rating, String ratingLabel, String confidence, String horizon, String horizonLabel,
                              boolean horizonAssumed, Double composite, String baseRule, List<String> adjustments,
                              int checksPassed, int checksTotal, List<String> failedChecks, boolean lowConfidenceFallback,
                              String singleHoldingCap, String sectorCap, String thematicCap, String capsBasis,
                              String capsScope, List<String> capsDisclosures, List<String> capsWarnings,
                              String summary, String holdJustification) {}

    /** One input line. {@code value} null means {@link #MISSING}; {@code note} says why or how it was computed. */
    public record Row(String id, String label, String value, String asOf, String source, String note) {}

    /**
     * @param engineEffect what the engine itself did with the item (e.g. held back a BUY); null when nothing
     * @param classification HOLD_BACK_RISK or NEUTRAL_SUPPORTIVE from the narrative; null without one
     */
    public record NewsItem(String id, String date, String headline, String publisher, String url, String materiality,
                           String sentiment, String engineEffect, String classification, String commentary) {}

    /** A pillar exactly as the engine scored it, with the model's commentary when there is one. */
    public record PillarRow(String pillar, Double score, Double weightPct, String status, double coverage,
                            List<String> findings, String commentary, List<String> evidence) {}

    public record Claim(String text, List<String> evidence) {}

    public record Narrative(Claim executiveVerdict, Claim operatingReality, Claim debtAndSolvency,
                            Claim governanceAndLiquidity, Claim compoundingVsCyclicality, Claim balanceSheetTrajectory,
                            Claim priceVsFundamentals) {}
}
