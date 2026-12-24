package com.marketai.rebalancing.dto;

import com.marketai.recommendation.dto.PortfolioContext;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Current-allocation concentration report: concentration by holding and sector against conventional
 * guidelines and, only where a real tax-lot ledger exists, the real tax cost of trimming the flagged
 * position. Drift from the user's own target mix is {@link AllocationPlanResponse}.
 */
@Data
@Builder
public class RebalancingSuggestionsResponse {
    private LocalDateTime generatedAt;
    private BigDecimal totalAssets;
    private List<AssetClassExposure> assetClassBreakdown;
    private List<PortfolioContext.Exposure> sectorBreakdown;
    private List<PortfolioContext.Flag> concentrationFlags;
    private List<TrimSuggestionDto> trimSuggestions;
    private List<String> dataGaps;
    private String scopeNote;
}
