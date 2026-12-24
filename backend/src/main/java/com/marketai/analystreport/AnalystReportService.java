package com.marketai.analystreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmTask;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.ai.prompt.PromptLibrary;
import com.marketai.analystreport.AnalystReport.NewsItem;
import com.marketai.analystreport.AnalystReport.PillarRow;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.decision.service.FundDecisionService;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.market.dto.QuoteDto;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.service.MarketDataService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Builds the analyst report for one decision: the deterministic sheet always, and a validated
 * model narrative when the model is reachable and stays within the rules. Reports are kept per
 * user and decision snapshot, so asking again for the same decision does not call the model.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AnalystReportService {

    static final int CACHE_SIZE = 200;
    static final String BENCHMARK = "^NSEI";

    private final StockDecisionService stockDecisions;
    private final FundDecisionService fundDecisions;
    private final MarketDataService marketData;
    private final LlmService llm;
    private final LlmJsonParser json;

    private final Map<String, AnalystReport> cache = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, AnalystReport> e) {
            return size() > CACHE_SIZE;
        }
    });

    public AnalystReport stock(Long userId, String symbol, String horizon, boolean refresh) {
        InvestmentDecision d = stockDecisions.decide(userId, symbol, horizon);
        List<PriceHistory> bars = bars(symbol);
        QuoteDto quote = quote(symbol);
        Double last = bars.isEmpty() || bars.get(bars.size() - 1).getClose() == null ? null
                : bars.get(bars.size() - 1).getClose().doubleValue();
        StockFundamentals f = quote == null ? null : StockFundamentals.from(quote, last);
        PriceStats ps = PriceStats.compute(bars, bars(BENCHMARK));
        return report(userId, d, ReportInputs.build(d, f, ps), refresh);
    }

    public AnalystReport fund(Long userId, FundDecisionService.FundRequest req, boolean refresh) {
        InvestmentDecision d = fundDecisions.decide(userId, req);
        return report(userId, d, ReportInputs.build(d, null, PriceStats.none()), refresh);
    }

    AnalystReport report(Long userId, InvestmentDecision d, ReportInputs in, boolean refresh) {
        String key = userId + "|" + in.assetType() + "|" + (d.getSchemeCode() != null ? d.getSchemeCode() : d.getSymbol())
                + "|" + in.audit().horizon() + "|" + (d.getScoreTrail() == null ? null : d.getScoreTrail().snapshotId())
                + "|" + in.ratingDate();
        if (!refresh) {
            AnalystReport hit = cache.get(key);
            if (hit != null) return hit;
        }
        AnalystReport r = narrate(d, in);
        if ("OK".equals(r.status())) cache.put(key, r);
        return r;
    }

    private AnalystReport narrate(InvestmentDecision d, ReportInputs in) {
        String subject = d.getName() != null && !d.getName().equals(d.getSymbol()) ? d.getName() + " (" + d.getSymbol() + ")" : d.getSymbol();
        String context = in.context(subject);
        String rejected = null;
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                String prompt = rejected == null ? context
                        : context + "\n\nYour previous reply was rejected: " + rejected + ". Reply again, following every rule.";
                LlmCompletion c = llm.complete(LlmTask.FINANCIAL_ANALYSIS, PromptLibrary.ANALYST_REPORT, prompt);
                Optional<JsonNode> root = json.parse(c.getText());
                if (root.isEmpty()) {
                    rejected = "it was not a single JSON object";
                    continue;
                }
                try {
                    ReportValidator.Result res = new ReportValidator(in).validate(root.get());
                    return assemble(d, in, "OK", null, res, c.getModel());
                } catch (ReportValidator.Rejected e) {
                    rejected = e.getMessage();
                }
            }
            log.info("Analyst report narrative rejected twice for {}: {}", d.getSymbol(), rejected);
            return assemble(d, in, "UNAVAILABLE", "The AI commentary was rejected twice (" + rejected
                    + "), so only the engine's figures are shown.", null, null);
        } catch (LlmUnavailableException e) {
            return assemble(d, in, "UNAVAILABLE", e.getCategory().message()
                    + ". The engine's figures below do not depend on the AI model.", null, null);
        }
    }

    static AnalystReport assemble(InvestmentDecision d, ReportInputs in, String status, String reason,
                                  ReportValidator.Result res, String model) {
        List<NewsItem> news = in.news().stream().map(n -> {
            ReportValidator.NewsNote note = res == null ? null : res.news().get(n.id());
            return note == null ? n : new NewsItem(n.id(), n.date(), n.headline(), n.publisher(), n.url(), n.materiality(),
                    n.sentiment(), n.engineEffect(), note.classification(), note.text());
        }).toList();
        List<PillarRow> pillars = in.pillars().stream().map(p -> {
            ReportValidator.PillarNote note = res == null ? null : res.pillars().get(p.pillar());
            return note == null ? p : new PillarRow(p.pillar(), p.score(), p.weightPct(), p.status(), p.coverage(),
                    p.findings(), note.text(), note.evidence());
        }).toList();
        return new AnalystReport(status, reason, in.assetType(), d.getSymbol(), d.getName(), in.ratingDate(), in.audit(),
                in.snapshot(), in.trend(), news, pillars, in.scenarios(), in.missingLedger(),
                res == null ? null : res.narrative(), res == null ? List.of() : res.removed(), model,
                PromptLibrary.ANALYST_REPORT.tag(), Instant.now());
    }

    private List<PriceHistory> bars(String symbol) {
        try {
            DailySeries ds = marketData.getDailySeries(symbol, 200);
            return ds == null || ds.bars() == null ? List.of() : ds.bars();
        } catch (Exception e) {
            log.debug("Daily series unavailable for {}: {}", symbol, e.getMessage());
            return List.of();
        }
    }

    private QuoteDto quote(String symbol) {
        try {
            return marketData.getQuote(symbol);
        } catch (Exception e) {
            log.debug("Quote unavailable for {}: {}", symbol, e.getMessage());
            return null;
        }
    }
}
