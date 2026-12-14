package com.marketai.ai.service;

import com.marketai.ai.dto.AiRequest;
import com.marketai.ai.dto.AiResponse;
import com.marketai.ai.entity.AiHistory;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmTask;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.ai.prompt.PromptLibrary;
import com.marketai.ai.repository.AiHistoryRepository;
import com.marketai.auth.entity.User;
import com.marketai.market.dto.MarketOverviewDto;
import com.marketai.market.service.MarketDataService;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.research.model.Evidence;
import com.marketai.research.model.Fact;
import com.marketai.research.model.ResearchResult;
import com.marketai.research.service.NumberGuard;
import com.marketai.research.service.ResearchOrchestrator;
import com.marketai.technical.service.TechnicalIndicatorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The free-form AI analyst behind /api/ai/*. Goes through {@link LlmService}, so it
 * runs on the local Ollama model by default (no key, no cost, nothing leaves the machine)
 * and on Gemini only when explicitly configured.
 *
 * <p>Every endpoint (analyseStock, getMarketSummary, reviewPortfolio, and chat) builds
 * grounded context from verified platform data and filters the LLM output through
 * {@link NumberGuard} so unverified/invented numbers are never presented as facts, while
 * attaching provenance metadata (`dataTimestamp`, `methodology`, `assumptions`, `limitations`).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final LlmService llm;
    private final AiHistoryRepository aiHistoryRepository;
    private final MarketDataService marketDataService;
    private final TechnicalIndicatorService technicalService;
    private final PortfolioService portfolioService;
    private final ResearchOrchestrator research;

    @Autowired(required = false)
    private PortfolioContextService portfolioContextService;

    @Transactional
    /**
     * HIGH when every figure came from a source that answered and nothing was dropped; LOW when a
     * source the answer relies on failed; MEDIUM when the answer is complete but carries caveats.
     */
    static String confidenceFrom(List<String> limitations) {
        if (limitations == null || limitations.isEmpty()) return "HIGH";
        boolean sourceFailed = limitations.stream().anyMatch(l ->
            l.contains("could not be loaded") || l.contains("unavailable") || l.contains("fetch failed") || l.contains("returned no data"));
        return sourceFailed ? "LOW" : "MEDIUM";
    }

    public AiResponse analyseStock(AiRequest request, User user) {
        String symbol = request.getSymbol();
        ResearchResult rr = research.stock(symbol, null, user != null ? user.getId() : null, ResearchOrchestrator.Mode.CACHED);
        StringBuilder context = new StringBuilder(ResearchOrchestrator.render(rr));
        if (rr.getReport() != null) {
            context.append("\n\nSTORED RESEARCH (").append(rr.getResearchTimestamp()).append(rr.isStale() ? ", made on older data" : "").append("):\n")
                   .append("Summary: ").append(rr.getReport().getExecutiveSummary().text()).append('\n')
                   .append("Conclusion: ").append(rr.getReport().getResearchConclusion().text()).append('\n');
        }
        if (rr.getFinalView() != null) {
            context.append("Final view (code-decided): ").append(rr.getFinalView().actionability()).append(" — ").append(rr.getFinalView().reason()).append('\n');
        }

        String prompt = context + "\nUser question: " + request.getPrompt();
        NumberGuard guard = new NumberGuard(
            rr.getFacts() != null ? rr.getFacts() : List.of(),
            rr.getEvidence() != null ? rr.getEvidence() : List.of());
        String rawResponse = guard.clean(ask(prompt));

        saveHistory(user, AiHistory.QueryType.STOCK_ANALYSIS, request.getPrompt(), rawResponse, symbol);

        List<String> limitations = new ArrayList<>();
        if (rr.isStale()) limitations.add("Underlying cached research may predate the latest session.");
        if (rr.getMissingData() != null) limitations.addAll(rr.getMissingData());
        if (!guard.removed().isEmpty()) {
            limitations.add("NumberGuard replaced " + guard.removed().size() + " unverified figure(s) from model output.");
        }

        return AiResponse.builder()
                .summary(rawResponse)
                .rawResponse(rawResponse)
                .generatedAt(LocalDateTime.now(IST))
                .dataTimestamp(rr.getResearchTimestamp() != null ? rr.getResearchTimestamp() : LocalDateTime.now(IST))
                .methodology("Grounded in ResearchOrchestrator verified facts + NumberGuard numeric verification.")
                .assumptions(List.of("Cached technical/fundamental context used unless explicit refresh requested."))
                .limitations(limitations)
                .dataSources(List.of("ResearchOrchestrator: cached stock research and fundamentals", "NumberGuard: figures checked against the grounded context"))
                .confidence(confidenceFrom(limitations))
                .build();
    }

    @Transactional
    public AiResponse getMarketSummary(User user) {
        StringBuilder context = new StringBuilder("Summarise today's Indian market using ONLY the data below. ")
                .append("FII/DII flows and individual top movers are not provided — say they are unavailable rather than naming any.\n\n");
        List<Fact> facts = new ArrayList<>();
        LocalDateTime dataTs = LocalDateTime.now(IST);
        List<String> limitations = new ArrayList<>();
        limitations.add("FII/DII institutional flows and intraday order-book depth are not included.");

        try {
            MarketOverviewDto o = marketDataService.getMarketOverview();
            if (o != null) {
                if (o.getLastUpdated() != null) dataTs = o.getLastUpdated();
                context.append("Fetched at ").append(o.getLastUpdated()).append(" IST (Yahoo Finance, delayed).\n");
                for (MarketOverviewDto.IndexQuote iq : Arrays.asList(o.getNifty50(), o.getBankNifty(), o.getSensex(), o.getNiftyMidcap())) {
                    if (iq == null) continue;
                    context.append(iq.getName()).append(": ").append(iq.getValue() != null ? iq.getValue() : "unavailable")
                           .append(iq.getChangePercent() != null ? " (" + iq.getChangePercent() + "%)" : "").append("\n");
                    if (iq.getValue() != null) addFact(facts, "MARKET", iq.getName(), iq.getValue(), null);
                    if (iq.getChangePercent() != null) addFact(facts, "MARKET", iq.getName() + " %", iq.getChangePercent(), "%");
                }
                if (o.getSectors() != null && !o.getSectors().isEmpty()) {
                    context.append("Sector indices, % change today: ");
                    o.getSectors().forEach(sp -> {
                        context.append(sp.getSector()).append(" ").append(sp.getChangePercent()).append("%; ");
                        if (sp.getChangePercent() != null) {
                            addFact(facts, "SECTOR", sp.getSector(), sp.getChangePercent(), "%");
                        }
                    });
                    context.append("\n");
                }
            } else {
                limitations.add("Market overview returned no data.");
                context.append("Market data unavailable — reply only that the summary is unavailable.\n");
            }
        } catch (Exception e) {
            log.warn("Market overview unavailable for AI summary: {}", e.getMessage());
            limitations.add("Market overview fetch failed (" + e.getMessage() + ").");
            context.append("Market data could not be loaded — reply only that the summary is unavailable.\n");
        }

        NumberGuard guard = new NumberGuard(facts, List.of());
        String rawResponse = guard.clean(ask(context.toString()));
        if (!guard.removed().isEmpty()) {
            limitations.add("NumberGuard replaced " + guard.removed().size() + " unverified figure(s) from model output.");
        }
        saveHistory(user, AiHistory.QueryType.MARKET_SUMMARY, "Market summary", rawResponse, null);

        return AiResponse.builder()
                .summary(rawResponse)
                .rawResponse(rawResponse)
                .generatedAt(LocalDateTime.now(IST))
                .dataTimestamp(dataTs)
                .methodology("Grounded in MarketDataService index/sector snapshots + NumberGuard verification.")
                .assumptions(List.of("Quotes are delayed Yahoo Finance snapshots in IST."))
                .limitations(limitations)
                .dataSources(List.of("MarketDataService: index and sector snapshots (delayed Yahoo Finance quotes)", "NumberGuard: figures checked against the grounded context"))
                .confidence(confidenceFrom(limitations))
                .build();
    }

    @Transactional
    public AiResponse reviewPortfolio(Long portfolioId, User user) {
        StringBuilder context = new StringBuilder("Portfolio Review Request\nUse ONLY the figures provided below; do not invent returns, prices, or weights.\n\n");
        List<Fact> facts = new ArrayList<>();
        List<String> limitations = new ArrayList<>();
        LocalDateTime dataTs = LocalDateTime.now(IST);

        try {
            PortfolioSummaryDto summary = portfolioService.getPortfolioSummary(portfolioId, user.getId());
            if (summary != null) {
                context.append("Portfolio: ").append(summary.getName()).append("\n");
                context.append("Total Invested: ₹").append(summary.getTotalInvested()).append("\n");
                context.append("Current Value: ₹").append(summary.getCurrentValue()).append("\n");
                context.append("Total P&L: ₹").append(summary.getTotalPnl())
                       .append(" (").append(summary.getTotalPnlPercent()).append("%)\n");
                addFact(facts, "PORTFOLIO", "Total Invested", summary.getTotalInvested(), "₹");
                addFact(facts, "PORTFOLIO", "Current Value", summary.getCurrentValue(), "₹");
                addFact(facts, "PORTFOLIO", "Total P&L", summary.getTotalPnl(), "₹");
                addFact(facts, "PORTFOLIO", "Total P&L %", summary.getTotalPnlPercent(), "%");
                if (summary.getXirr() != null) {
                    context.append("XIRR: ").append(summary.getXirr()).append("%\n");
                    addFact(facts, "PORTFOLIO", "XIRR", summary.getXirr(), "%");
                }
                if (summary.getSharpeRatio() != null) addFact(facts, "RISK", "Sharpe", summary.getSharpeRatio(), null);
                if (summary.getBeta() != null) addFact(facts, "RISK", "Beta", summary.getBeta(), null);
                if (summary.getVolatility() != null) addFact(facts, "RISK", "Volatility", summary.getVolatility(), "%");
                if (summary.getMaxDrawdown() != null) addFact(facts, "RISK", "Max Drawdown", summary.getMaxDrawdown(), "%");

                context.append("\nHoldings:\n");
                if (summary.getHoldings() != null) {
                    summary.getHoldings().forEach(h -> {
                        context.append("- ").append(h.getSymbol())
                               .append(": ₹").append(h.getCurrentValue())
                               .append(" | P&L: ").append(h.getPnlPercent()).append("%\n");
                        addFact(facts, "HOLDING", h.getSymbol() + " qty", h.getQuantity(), null);
                        addFact(facts, "HOLDING", h.getSymbol() + " avg", h.getAverageCost(), "₹");
                        addFact(facts, "HOLDING", h.getSymbol() + " price", h.getCurrentPrice(), "₹");
                        addFact(facts, "HOLDING", h.getSymbol() + " invested", h.getInvestedValue(), "₹");
                        addFact(facts, "HOLDING", h.getSymbol() + " value", h.getCurrentValue(), "₹");
                        addFact(facts, "HOLDING", h.getSymbol() + " pnl", h.getPnl(), "₹");
                        addFact(facts, "HOLDING", h.getSymbol() + " pnl%", h.getPnlPercent(), "%");
                        addFact(facts, "HOLDING", h.getSymbol() + " xirr", h.getXirr(), "%");
                    });
                }
            }
        } catch (com.marketai.common.exception.ResourceNotFoundException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Portfolio {} data could not be loaded for AI review: {}", portfolioId, e.getMessage());
            limitations.add("Portfolio figures could not be loaded.");
            context.append("Could not load portfolio data — do not speculate about holdings.\n");
        }

        context.append("\nProvide: diversification analysis, underperformers to review, " +
                "risk assessment, rebalancing suggestions for Indian market conditions.");

        NumberGuard guard = new NumberGuard(facts, List.of());
        String rawResponse = guard.clean(ask(context.toString()));
        if (!guard.removed().isEmpty()) {
            limitations.add("NumberGuard replaced " + guard.removed().size() + " unverified figure(s) from model output.");
        }
        saveHistory(user, AiHistory.QueryType.PORTFOLIO_REVIEW, "Portfolio review", rawResponse, null);

        return AiResponse.builder()
                .summary(rawResponse)
                .rawResponse(rawResponse)
                .generatedAt(LocalDateTime.now(IST))
                .dataTimestamp(dataTs)
                .methodology("Grounded in persisted PortfolioService FIFO ledger & risk figures + NumberGuard verification.")
                .assumptions(List.of("Informational portfolio diagnostics only; not SEBI-registered investment advice."))
                .limitations(limitations)
                .dataSources(List.of("PortfolioService: persisted FIFO ledger and risk metrics", "NumberGuard: figures checked against the grounded context"))
                .confidence(confidenceFrom(limitations))
                .build();
    }

    @Transactional
    public AiResponse chat(AiRequest request, User user) {
        List<Fact> facts = new ArrayList<>();
        List<Evidence> evidence = new ArrayList<>();
        List<String> limitations = new ArrayList<>();
        LocalDateTime dataTs = LocalDateTime.now(IST);
        StringBuilder context = new StringBuilder("You are answering a question about Indian markets and/or the user's portfolio.\n")
            .append("Use ONLY figures verified in the context below. If a requested number is unavailable, state that it is unavailable instead of guessing.\n\n");

        if (request.getSymbol() != null && !request.getSymbol().isBlank()) {
            try {
                ResearchResult rr = research.stock(request.getSymbol().trim(), null,
                    user != null ? user.getId() : null, ResearchOrchestrator.Mode.CACHED);
                if (rr != null) {
                    context.append(ResearchOrchestrator.render(rr)).append("\n");
                    if (rr.getFacts() != null) facts.addAll(rr.getFacts());
                    if (rr.getEvidence() != null) evidence.addAll(rr.getEvidence());
                    if (rr.getResearchTimestamp() != null) dataTs = rr.getResearchTimestamp();
                    if (rr.getMissingData() != null) limitations.addAll(rr.getMissingData());
                }
            } catch (Exception e) {
                log.debug("Stock research unavailable during chat for {}: {}", request.getSymbol(), e.getMessage());
                limitations.add("Stock research unavailable for " + request.getSymbol() + ".");
            }
        }

        if (user != null && user.getId() != null) {
            appendUserPortfolioContext(user.getId(), context, facts, limitations);
        }

        try {
            MarketOverviewDto overview = marketDataService.getMarketOverview();
            if (overview != null) {
                context.append("Market Snapshot (").append(overview.getLastUpdated()).append(" IST):\n");
                for (MarketOverviewDto.IndexQuote iq : Arrays.asList(
                        overview.getNifty50(), overview.getBankNifty(), overview.getSensex(), overview.getNiftyMidcap())) {
                    if (iq == null) continue;
                    context.append("- ").append(iq.getName()).append(": ").append(iq.getValue())
                           .append(iq.getChangePercent() != null ? " (" + iq.getChangePercent() + "%)" : "").append("\n");
                    if (iq.getValue() != null) addFact(facts, "MARKET", iq.getName(), iq.getValue(), null);
                    if (iq.getChangePercent() != null) addFact(facts, "MARKET", iq.getName() + " %", iq.getChangePercent(), "%");
                }
            }
        } catch (Exception e) {
            log.debug("Market overview unavailable during chat: {}", e.getMessage());
        }

        context.append("\nUser question: ").append(request.getPrompt());
        String rawResponse = ask(context.toString());
        NumberGuard guard = new NumberGuard(facts, evidence);
        String safeResponse = guard.clean(rawResponse);
        if (!guard.removed().isEmpty()) {
            limitations.add("NumberGuard replaced " + guard.removed().size() + " unverified figure(s) from model output.");
        }

        saveHistory(user, AiHistory.QueryType.CHAT, request.getPrompt(), safeResponse, request.getSymbol());

        return AiResponse.builder()
                .summary(safeResponse)
                .rawResponse(safeResponse)
                .generatedAt(LocalDateTime.now(IST))
                .dataTimestamp(dataTs)
                .methodology("Grounded in live MarketDataService, PortfolioService, ResearchOrchestrator + NumberGuard verification.")
                .assumptions(List.of("Numeric figures outside the grounded context are stripped before display."))
                .limitations(limitations)
                .dataSources(List.of("MarketDataService: live quotes", "PortfolioService: persisted FIFO ledger", "ResearchOrchestrator: cached stock research", "NumberGuard: figures checked against the grounded context"))
                .confidence(confidenceFrom(limitations))
                .build();
    }

    private void appendUserPortfolioContext(Long userId, StringBuilder context, List<Fact> facts, List<String> limitations) {
        try {
            if (portfolioContextService != null) {
                PortfolioContext ctx = portfolioContextService.build(userId);
                if (ctx != null) {
                    context.append("User Wealth Context: Net Worth ₹").append(ctx.getNetWorth())
                           .append(", Total Assets ₹").append(ctx.getTotalAssets())
                           .append(", Equity ").append(ctx.getEquityPercent()).append("%")
                           .append(", Debt ").append(ctx.getDebtPercent()).append("%\n");
                    addFact(facts, "WEALTH", "Net Worth", ctx.getNetWorth(), "₹");
                    addFact(facts, "WEALTH", "Total Assets", ctx.getTotalAssets(), "₹");
                    addFact(facts, "WEALTH", "Equity %", ctx.getEquityPercent(), "%");
                    addFact(facts, "WEALTH", "Debt %", ctx.getDebtPercent(), "%");
                    return;
                }
            }
            List<Portfolio> portfolios = portfolioService.getUserPortfolios(userId);
            if (portfolios != null && !portfolios.isEmpty()) {
                for (Portfolio p : portfolios) {
                    PortfolioSummaryDto summary = portfolioService.getPortfolioSummary(p.getId(), userId);
                    if (summary == null) continue;
                    context.append("Portfolio ").append(summary.getName())
                           .append(": Invested ₹").append(summary.getTotalInvested())
                           .append(", Current ₹").append(summary.getCurrentValue())
                           .append(", P&L ₹").append(summary.getTotalPnl())
                           .append(" (").append(summary.getTotalPnlPercent()).append("%)\n");
                    addFact(facts, "PORTFOLIO", "Invested", summary.getTotalInvested(), "₹");
                    addFact(facts, "PORTFOLIO", "Current", summary.getCurrentValue(), "₹");
                    addFact(facts, "PORTFOLIO", "P&L", summary.getTotalPnl(), "₹");
                    addFact(facts, "PORTFOLIO", "P&L %", summary.getTotalPnlPercent(), "%");
                }
            }
        } catch (Exception e) {
            log.debug("Portfolio context unavailable during chat for user {}: {}", userId, e.getMessage());
            limitations.add("Portfolio summary unavailable for grounding.");
        }
    }

    private static void addFact(List<Fact> facts, String domain, String label, Number value, String unit) {
        if (value == null) return;
        facts.add(Fact.of(domain, "CALCULATION", label, value.doubleValue(), unit, "today", "WealthOS"));
    }

    /**
     * One prose call through the router. A missing/unreachable model becomes a 503 rather
     * than a string that reads like an answer, so nothing downstream (history, the UI) can
     * mistake "no model configured" for analysis.
     */
    private String ask(String prompt) {
        try {
            return llm.complete(LlmTask.GENERAL_ASSISTANT, PromptLibrary.GENERAL_ANALYST, prompt).getText();
        } catch (LlmUnavailableException e) {
            log.warn("AI request rejected — no model available: {}", e.getMessage());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, LlmService.NONE_AVAILABLE);
        }
    }

    private void saveHistory(User user, AiHistory.QueryType type, String prompt,
                              String response, String symbol) {
        AiHistory history = AiHistory.builder()
                .user(user)
                .queryType(type)
                .prompt(prompt)
                .response(response)
                .relatedSymbol(symbol)
                .build();
        aiHistoryRepository.save(history);
    }
}
