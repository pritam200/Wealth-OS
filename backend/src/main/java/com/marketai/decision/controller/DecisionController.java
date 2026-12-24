package com.marketai.decision.controller;

import com.marketai.auth.entity.User;
import com.marketai.decision.backtest.Backtester;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.history.RecommendationHistoryService;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.forecast.ScenarioForecast;
import com.marketai.decision.service.FundDecisionService;
import com.marketai.decision.service.ScenarioService;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.service.MarketDataService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The investment decision engine: per-instrument decisions, their recorded history and backtests. */
@RestController
@RequestMapping("/api/decision")
@RequiredArgsConstructor
public class DecisionController {

    private final StockDecisionService stocks;
    private final FundDecisionService funds;
    private final RecommendationHistoryService history;
    private final MarketDataService marketData;
    private final ScenarioService scenarios;

    @GetMapping("/stock/{symbol}")
    public ResponseEntity<InvestmentDecision> stock(@AuthenticationPrincipal User user,
                                                    @PathVariable String symbol,
                                                    @RequestParam(required = false) String horizon) {
        return ResponseEntity.ok(stocks.decide(user == null ? null : user.getId(), symbol, horizon));
    }

    @PostMapping("/mf")
    public ResponseEntity<InvestmentDecision> fund(@AuthenticationPrincipal User user,
                                                   @RequestBody FundDecisionService.FundRequest req) {
        return ResponseEntity.ok(funds.decide(user == null ? null : user.getId(), req));
    }

    @GetMapping("/history")
    public ResponseEntity<List<RecommendationHistoryService.Outcome>> history(@AuthenticationPrincipal User user) {
        if (user == null) return ResponseEntity.ok(List.of());
        return ResponseEntity.ok(history.outcomes(user.getId()));
    }

    /** Scenario ranges (1 month to 3 years) for a stock or an index: volatility bands to 6 months, empirical beyond. */
    @GetMapping("/scenarios")
    public ResponseEntity<ScenarioForecast> scenarios(@RequestParam String symbol) {
        return ResponseEntity.ok(scenarios.forecast(symbol));
    }

    /** The indices the Market Forecast tab offers, code → display name. */
    @GetMapping("/scenarios/indices")
    public ResponseEntity<Map<String, String>> indices() {
        return ResponseEntity.ok(ScenarioService.INDICES);
    }

    /** Point-in-time replay of the price-based stock dimensions; {@code horizonDays} 91 or 365. */
    @GetMapping("/backtest/stock/{symbol}")
    public ResponseEntity<Backtester.StockReport> backtest(@PathVariable String symbol,
                                                           @RequestParam(defaultValue = "365") int horizonDays) {
        int h = horizonDays <= 120 ? 91 : 365;
        return ResponseEntity.ok(Backtester.stock(symbol, series(symbol), series("^NSEI"), h));
    }

    private DatedSeries series(String symbol) {
        DailySeries ds = marketData.getDailySeries(symbol, 300);
        Map<LocalDate, BigDecimal> m = new LinkedHashMap<>();
        for (PriceHistory b : ds.bars()) m.put(b.getDate(), b.getClose());
        return DatedSeries.of(m);
    }
}
