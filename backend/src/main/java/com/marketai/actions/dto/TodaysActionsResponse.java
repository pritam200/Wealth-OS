package com.marketai.actions.dto;

import com.marketai.decision.model.InvestmentDecision;
import com.marketai.recommendation.dto.PortfolioContext;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * "Given my actual portfolio, what should I do with my money today?" — every held security run
 * through the decision engine ({@code com.marketai.decision}) that every other screen shows,
 * bucketed by its recommendation. No bucket adds decision logic of its own: in particular there is
 * no gain-based profit booking — a holding is trimmed only when the engine says PARTIAL SELL
 * (weak evidence or over-concentration), never because it has simply gone up.
 *
 * Scope: securities you already hold. New buy ideas are not surfaced here.
 */
@Data
@Builder
public class TodaysActionsResponse {
    private LocalDateTime generatedAt;
    private String scopeNote;
    /** The horizon every decision on the page was made for, and whether it was assumed. */
    private String horizon;
    private boolean horizonAssumed;

    private PortfolioContext portfolioContext;

    private List<BuyAction> buy;
    private List<SellReduceAction> sellReduce;
    private List<HoldAction> hold;
    private List<WatchAction> watch;
    /** Holdings with INSUFFICIENT DATA, or whose analysis failed — never silently dropped or shown as HOLD. */
    private List<NotAnalysed> notAnalysed;

    /** Cash the advisory is allowed to size positions against. */
    private CashPosition cash;

    @Data
    @Builder
    public static class CashPosition {
        /** Authoritative total across tracked bank/cash accounts. */
        private BigDecimal trackedCash;
        /**
         * Of that cash, how much arrived from MF redemptions and hasn't been redeployed.
         * A label on part of trackedCash — never added to it, which would double-count.
         */
        private BigDecimal earmarkedFromRedemptions;
        /** True when at least one cash account exists, i.e. sizing is possible at all. */
        private boolean cashTracked;
        private String note;
    }

    @Data
    @Builder
    public static class BuyAction {
        /** The full decision behind the action: dimensions, evidence, checks, plan and sources. */
        private InvestmentDecision decision;
        private String symbol;
        private String name;
        private String assetType; // STOCK | MF
        private BigDecimal currentValue;
        private Double currentPercentOfEquity;
        /** Upper bound from concentration alone — how much MORE could be added before breaching
         *  the position limit, ignoring whether the cash exists. */
        private BigDecimal maxAddWithoutBreachingGuideline;
        /** The limit that bound maxAdd, e.g. "10% of total assets". */
        private String guideline;
        /** What to actually deploy: the concentration headroom capped by tracked deployable
         *  cash. Null when no cash accounts are tracked, in which case no amount is invented. */
        private BigDecimal suggestedAmount;
        /** How suggestedAmount was arrived at, or why it is absent. */
        private String sizingBasis;
        private String why;
        private String risk;
        /** HIGH | MEDIUM | LOW — evidence coverage and agreement, not a probability of profit. */
        private String confidence;
        /** As-of date of the price/NAV behind this recommendation. */
        private String dataAsOf;
    }

    @Data
    @Builder
    public static class SellReduceAction {
        private InvestmentDecision decision;
        private String symbol;
        private String name;
        private String assetType;
        private BigDecimal currentValue;
        private Double pnlPercent;
        private String action; // FULL_EXIT | REDUCE
        private String why;
        private String risk;
        /** How much to sell, from the engine's action plan. */
        private String sizing;
        private String taxImpact;
        private String confidence;
    }

    @Data
    @Builder
    public static class HoldAction {
        private InvestmentDecision decision;
        private String symbol;
        private String name;
        private String assetType;
        private BigDecimal currentValue;
        private Double pnlPercent;
        /** The engine's stated reason to hold — HOLD is never a default. */
        private String why;
    }

    @Data
    @Builder
    public static class WatchAction {
        /** Null for portfolio-level items. */
        private InvestmentDecision decision;
        private String symbol; // null for portfolio-level (non-security) watch items
        private String name;
        private String assetType; // STOCK | MF | PORTFOLIO | SUBSCRIPTION
        private String condition;
        private String why;
    }

    @Data
    @Builder
    public static class NotAnalysed {
        /** Present when the engine ran but declined to decide, so its data gaps can be shown. */
        private InvestmentDecision decision;
        private String symbol;
        private String name;
        private String assetType;
        private String reason;
    }
}
