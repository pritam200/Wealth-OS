package com.marketai.mf.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * MF performance computed from NAV history we actually hold — nothing here is sourced from a
 * fund factsheet or extrapolated.
 *
 * <p><b>Every metric is nullable and null means "not computable from stored history".</b> A
 * caller must render null as "insufficient data", never as zero. {@link #observationCount},
 * {@link #firstNavDate} and {@link #lastNavDate} state the real basis so a caller can say
 * "3Y CAGR over 742 observations from 2023-08-30" instead of claiming a period it doesn't have.
 */
@Data
@Builder
public class MfPerformanceMetrics {

    private String schemeCode;

    /** Absolute % change over the trailing 1 year. Null if history doesn't span 1 year. */
    private BigDecimal return1Y;

    /** Annualised (CAGR) % over the trailing 3 years. Null if history doesn't span 3 years. */
    private BigDecimal return3YCagr;

    /** Annualised (CAGR) % over the trailing 5 years. Null if history doesn't span 5 years. */
    private BigDecimal return5YCagr;

    /**
     * Stddev of daily NAV returns × √252, as a %, over {@link #riskWindow} — the same window the
     * Sharpe and Sortino returns use. Null when too few observations.
     */
    private BigDecimal annualisedVolatility;

    /** Largest peak-to-trough decline over the stored history, as a positive %. */
    private BigDecimal maxDrawdownPercent;

    /**
     * Largest decline over the trailing 3 years only. Unlike {@link #maxDrawdownPercent} it covers
     * the same period for every fund, so it can be compared across peers of different ages.
     */
    private BigDecimal maxDrawdown3YPercent;

    /** (Annualised return - risk-free rate) / annualised volatility, both over {@link #riskWindow}. */
    private BigDecimal sharpeRatio;

    /** (Annualised return - risk-free rate) / annualised downside deviation, both over {@link #riskWindow}. */
    private BigDecimal sortinoRatio;

    /** "3Y" or "1Y": the trailing window behind volatility, Sharpe and Sortino. Null when none. */
    private String riskWindow;

    /** Rolling 1-year return statistics (%) across the stored NAV history. */
    private BigDecimal rolling1YAvg;
    private BigDecimal rolling1YMin;
    private BigDecimal rolling1YMax;

    /** Rolling 3-year CAGR statistics (%) across the stored NAV history. */
    private BigDecimal rolling3YAvg;
    private BigDecimal rolling3YMin;
    private BigDecimal rolling3YMax;

    /** Rolling 5-year CAGR statistics (%) across the stored NAV history. */
    private BigDecimal rolling5YAvg;
    private BigDecimal rolling5YMin;
    private BigDecimal rolling5YMax;

    /** Oldest stored NAV date used. Null when no history at all. */
    private LocalDate firstNavDate;

    /** Newest stored NAV date used. Null when no history at all. */
    private LocalDate lastNavDate;

    /** Number of NAV observations the metrics above were computed from. */
    private int observationCount;

    private DataQuality dataQuality;

    public enum DataQuality {
        /** History spans at least 5 years — every trailing window is real. */
        FULL,
        /** At least 1 year but under 5: the longer windows will be null. */
        PARTIAL,
        /** Under 1 year (or nothing) — no trailing return is computable. */
        INSUFFICIENT
    }
}
