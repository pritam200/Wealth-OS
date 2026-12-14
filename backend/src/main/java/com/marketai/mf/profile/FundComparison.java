package com.marketai.mf.profile;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A fund measured against its benchmark. Every figure is null when it can't be computed from
 * what is stored, and the matching status says why, so a caller never shows a gap as zero.
 */
@Data
@Builder
public class FundComparison {
    private String schemeCode;

    private String benchmarkSymbol;
    private String benchmarkName;
    private boolean benchmarkAvailable;
    private LocalDate benchmarkLastDate;
    private int benchmarkObservations;

    private BigDecimal fund1Y;
    private BigDecimal benchmark1Y;
    private BigDecimal excess1Y;
    private BigDecimal fund3YCagr;
    private BigDecimal benchmark3YCagr;
    private BigDecimal excess3YCagr;
    private BigDecimal fund5YCagr;
    private BigDecimal benchmark5YCagr;
    private BigDecimal excess5YCagr;

    private BigDecimal expenseRatioPercent;
    /** RECORDED or NOT_RECORDED. */
    private String expenseRatioStatus;
    private String expenseRatioSource;
    private LocalDate expenseRatioAsOf;

    /** Null: fund holdings disclosures are not ingested, so overlap is not computed. */
    private BigDecimal constituentOverlapPercent;
    private String constituentOverlapStatus;

    private List<String> notes;
}
