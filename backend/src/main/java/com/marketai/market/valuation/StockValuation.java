package com.marketai.market.valuation;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Long-run valuation context for one stock. Each figure is null when the stored data cannot
 * support it, and the matching status says why.
 */
@Data
@Builder
public class StockValuation {
    private String symbol;
    /** Return on capital employed, percent. Null: EBIT and capital employed are not stored. */
    private BigDecimal roce;
    private String roceStatus;
    /** Five-year range of daily closes. */
    private PriceBand fiveYearPriceBand;
    /** Null: historical EPS is not stored, so a historical P/E band cannot be built from closes. */
    private String peBandStatus;
    /** When the fundamentals on the quote were last refreshed; null when unknown. */
    private LocalDateTime fundamentalsUpdatedAt;
    private List<String> notes;

    @Data
    @Builder
    public static class PriceBand {
        private LocalDate from;
        private LocalDate to;
        private int observations;
        private BigDecimal low;
        private BigDecimal median;
        private BigDecimal high;
        private BigDecimal lastClose;
        /** Share of the five-year closes at or below the last close, 0 to 100. */
        private BigDecimal lastClosePercentile;
    }
}
