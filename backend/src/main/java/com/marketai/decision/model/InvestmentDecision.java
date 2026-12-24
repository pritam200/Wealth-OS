package com.marketai.decision.model;

import lombok.Builder;
import lombok.Data;

import java.time.Instant;
import java.util.List;

/**
 * The user-facing result for one stock or fund, in the fixed report format. Every figure in it
 * traces back to an {@link Evidence} item; nothing is shown that the engine did not compute or
 * read from a named source.
 */
@Data
@Builder
public class InvestmentDecision {

    public static final String ENGINE_VERSION = "decision-engine/1.0.0";

    private String instrumentType;        // STOCK | MUTUAL_FUND
    private String symbol;
    private String name;
    private String schemeCode;

    /* Current status */
    private Double price;                 // last close / NAV
    private String priceDate;
    private String priceKind;             // REAL_TIME | DELAYED | END_OF_DAY | HISTORICAL
    private String priceSource;
    private Instant generatedAt;

    /* Decision */
    private Recommendation recommendation;
    private String recommendationLabel;
    private Confidence confidence;
    private Horizon horizon;
    private String horizonLabel;
    private boolean horizonAssumed;
    private Double compositeScore;        // -2…+2, null when no decision
    private String summary;
    /** Why HOLD was chosen — required whenever the recommendation is HOLD. */
    private String holdJustification;

    /* Analysis */
    private List<Dimension> dimensions;
    private ScoreTrail scoreTrail;
    private com.marketai.decision.news.NewsDigest news;
    private com.marketai.decision.market.MarketContext marketContext;
    private com.marketai.decision.forecast.ScenarioForecast forecast;
    private List<String> keyReasons;
    private List<String> risks;

    /* Action plan */
    private ActionPlan actionPlan;
    private String alternative;

    /* Data quality */
    private DataGrade dataQuality;
    private List<QualityCheck> qualityChecks;
    private List<String> dataGaps;
    /** What the single-stock and sector caps were measured on (look-through or direct only); stocks only. */
    private Concentration concentration;
    private List<Source> sources;
    private List<Evidence> assumptions;

    private String engineVersion;
    private String methodology;
    private String disclaimer;

    @Data
    @Builder
    public static class ActionPlan {
        private String entry;
        private String exit;
        private String positionSizing;
        private String stopLoss;
        private List<String> reconsiderIf;
        private String taxAndCost;
    }

    public record Source(String name, String url, String asOf, String role) {}
}
