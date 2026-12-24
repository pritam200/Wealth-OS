package com.marketai.decision.service;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.Technicals;
import com.marketai.decision.forecast.ScenarioForecaster;
import com.marketai.decision.history.RecommendationHistoryService;
import com.marketai.decision.market.MarketContext;
import com.marketai.decision.news.NewsDigest;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.decision.quality.QualityGate;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.decision.scoring.StockScorer;
import com.marketai.market.dto.QuoteDto;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.service.MarketDataService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stock decisions. Collection (market data, portfolio) → normalisation ({@link DatedSeries},
 * {@link StockFundamentals}) → calculation ({@link Technicals}) → scoring ({@link StockScorer}) →
 * quality gate → decision ({@link DecisionPolicy}). Each stage after collection is a pure function.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StockDecisionService {

    static final String BENCHMARK = "^NSEI";

    private final MarketDataService marketData;
    private final PortfolioContextService portfolioContext;
    private final RecommendationHistoryService history;
    private final MarketIntelligenceService intelligence;
    private final LookThroughService lookThrough;

    public InvestmentDecision decide(Long userId, String symbol, String horizonParam) {
        Horizon horizon = Horizon.parse(horizonParam);
        boolean assumed = horizonParam == null || horizonParam.isBlank();

        DailySeries ds = series(symbol);
        DailySeries benchDs = series(BENCHMARK);
        QuoteDto quote = quote(symbol);
        DatedSeries closes = toSeries(ds);
        DatedSeries bench = toSeries(benchDs);
        List<Double> volumes = volumes(ds, closes);
        PositionContext pos = position(userId, symbol, quote);

        NewsDigest news = safeNews(symbol, quote);
        MarketContext market = safeMarket();
        InvestmentDecision d = evaluate(symbol, quote, ds == null ? "INSUFFICIENT_DATA" : ds.status().name(),
                ds == null ? 0 : ds.sessionsBehind(), closes, volumes, bench, pos, horizon, assumed, LocalDate.now(), news, market);
        com.marketai.decision.forecast.ScenarioForecast refused = ds == null || ds.isEmpty() ? null : ScenarioService.refusal(ds);
        if (refused != null) d.setForecast(refused);
        attachConcentration(d, pos);
        if (userId != null && d.getRecommendation() != null) {
            history.record(userId, d, BENCHMARK, bench.last());
        }
        return d;
    }

    /** The exposure the caps were judged on, and any look-through warning as a data gap (not a quality-check failure). */
    static void attachConcentration(InvestmentDecision d, PositionContext pos) {
        com.marketai.decision.model.Concentration c = pos == null ? null : pos.concentration();
        d.setConcentration(c);
        if (c == null || c.warnings().isEmpty()) return;
        List<String> gaps = new ArrayList<>(d.getDataGaps() == null ? List.of() : d.getDataGaps());
        gaps.addAll(c.warnings());
        d.setDataGaps(gaps);
    }

    static InvestmentDecision evaluate(String symbol, QuoteDto quote, String seriesStatus, int sessionsBehind,
                                       DatedSeries closes, List<Double> volumes, DatedSeries bench,
                                       PositionContext pos, Horizon horizon, boolean assumed, LocalDate today) {
        return evaluate(symbol, quote, seriesStatus, sessionsBehind, closes, volumes, bench, pos, horizon, assumed, today, null, null);
    }

    /** A market-wide evaluation with the inputs behind it, for screening. */
    public record Evaluated(InvestmentDecision decision, StockFundamentals fundamentals, Technicals technicals,
                            String sector, String industry) {}

    /**
     * The same collection and evaluation as {@link #decide}, for a stock the user may not hold
     * (position: not held). Nothing is recorded in the user's recommendation history.
     */
    public Evaluated evaluateForDiscovery(String symbol, DatedSeries bench, Horizon horizon, boolean withNews) {
        DailySeries ds = series(symbol);
        QuoteDto quote = quote(symbol);
        DatedSeries closes = toSeries(ds);
        List<Double> volumes = volumes(ds, closes);
        NewsDigest news = withNews ? safeNews(symbol, quote) : null;
        InvestmentDecision d = evaluate(symbol, quote, ds == null ? "INSUFFICIENT_DATA" : ds.status().name(),
                ds == null ? 0 : ds.sessionsBehind(), closes, volumes, bench, PositionContext.notHeld(), horizon, false,
                LocalDate.now(), news, null);
        StockFundamentals f = quote == null ? null : StockFundamentals.from(quote, closes.last());
        Technicals t = closes.isEmpty() ? null : Technicals.compute(closes, volumes, bench);
        return new Evaluated(d, f, t, quote == null ? null : quote.getSector(), quote == null ? null : quote.getIndustry());
    }

    public DatedSeries benchmarkSeries() {
        return toSeries(series(BENCHMARK));
    }

    /** Everything after data collection — pure, so it can be tested with any inputs. */
    public static InvestmentDecision evaluate(String symbol, QuoteDto quote, String seriesStatus, int sessionsBehind,
                                              DatedSeries closes, List<Double> volumes, DatedSeries bench,
                                              PositionContext pos, Horizon horizon, boolean assumed, LocalDate today,
                                              NewsDigest news, MarketContext market) {
        StockFundamentals f = quote == null ? null : StockFundamentals.from(quote, closes.last());
        Technicals t = closes.isEmpty() ? null : Technicals.compute(closes, volumes, bench);
        String ysym = MarketDataService.toYahooSymbol(symbol);
        String priceAsOf = closes.lastDate() == null ? null : closes.lastDate().toString();
        String fundAsOf = f == null || f.mostRecentQuarter() == null ? null : "quarter ending " + f.mostRecentQuarter();
        List<Dimension> dims = StockScorer.score(f, t, DecisionAssembler.RISK_FREE_PCT).stream()
                .map(d -> d.mapSignals(sig -> sig.kind() == Evidence.Kind.FACT
                        ? sig.withProvenance(f == null ? null : f.source(), "https://finance.yahoo.com/quote/" + ysym + "/key-statistics", fundAsOf)
                        : StockScorer.TECHNICAL.equals(d.name()) || StockScorer.RISK.equals(d.name())
                        ? sig.withProvenance("Computed from Yahoo Finance daily closes", "https://finance.yahoo.com/quote/" + ysym + "/history", priceAsOf)
                        : sig.withProvenance("Computed from Yahoo Finance fundamentals", "https://finance.yahoo.com/quote/" + ysym + "/key-statistics", fundAsOf)))
                .toList();
        Double quotePrice = quote != null && quote.getCurrentPrice() != null ? quote.getCurrentPrice().doubleValue() : null;
        List<QualityCheck> checks = QualityGate.stock(new QualityGate.StockData(quotePrice, seriesStatus, sessionsBehind, closes, today, f, horizon));
        DataGrade grade = QualityGate.grade(checks);
        DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(DecisionPolicy.Instrument.STOCK, true, false,
                dims, checks, grade, horizon, pos));
        if (news != null) o = DecisionPolicy.applyNews(o, pos != null && pos.held(), NewsIntelligence.overlay(news.events()));

        List<Evidence> assumptions = DecisionAssembler.commonAssumptions(horizon, assumed);
        assumptions.add(Evidence.assumption("Single-stock limit", DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS + "% of total assets", "No adding above it; trim above 1.5× it."));
        assumptions.add(Evidence.assumption("Sector limit", DecisionPolicy.SECTOR_LIMIT_PCT_OF_EQUITY + "% of direct equity", null));
        assumptions.add(Evidence.assumption("Dimension weights", DecisionPolicy.weights(DecisionPolicy.Instrument.STOCK, horizon).toString(), "Shift from price toward business quality as the horizon lengthens."));

        String name = quote != null && quote.getName() != null ? quote.getName() : symbol;
        return DecisionAssembler.base(o, dims, checks, horizon, assumed, grade)
                .instrumentType("STOCK")
                .symbol(symbol)
                .name(name)
                .price(closes.last())
                .priceDate(closes.lastDate() == null ? null : closes.lastDate().toString())
                .priceKind("END_OF_DAY")
                .priceSource("Yahoo Finance daily bars (validated)")
                .scoreTrail(DecisionAssembler.trail(o, dims, DecisionPolicy.Instrument.STOCK, horizon, symbol, priceAsOf))
                .actionPlan(withMarketNote(plan(o, t, pos, horizon), o, market))
                .news(news)
                .marketContext(market)
                .forecast(ScenarioForecaster.forecast(closes, ScenarioForecaster.STOCK_HORIZONS))
                .alternative(alternative(o.recommendation()))
                .sources(sources(symbol, f, closes, bench))
                .assumptions(assumptions)
                .methodology("Five dimensions — fundamentals, growth, valuation, technical, risk — each scored −2…+2 from stated bands, "
                        + "then weighted by horizon. A decision needs the dimensions the horizon depends on and at least half the weighted evidence; "
                        + "otherwise the result is INSUFFICIENT DATA. Concentration, horizon and confidence rules can only make the call more cautious.")
                .build();
    }

    static InvestmentDecision.ActionPlan plan(DecisionPolicy.Outcome o, Technicals t, PositionContext pos, Horizon h) {
        Recommendation r = o.recommendation();
        List<String> reconsider = new ArrayList<>();
        if (t != null && t.sma200() != null) {
            reconsider.add(String.format(Locale.ROOT, "Price closes below the 200-day average (₹%.1f) while it is falling", t.sma200()));
        }
        reconsider.add("Next quarterly results show revenue or profit declining year on year");
        reconsider.add("Debt/equity rises sharply or operating cash flow turns negative");
        reconsider.add("Promoter pledging rises (check the exchange shareholding filing — not connected here)");

        String entry = "No new purchase recommended.";
        if (r.isBuy() && t != null) {
            double lo = t.sma50() != null ? Math.min(t.close(), t.sma50()) : t.close() * 0.95;
            entry = String.format(Locale.ROOT, "Buy in 2–3 tranches between ₹%.1f and ₹%.1f.%s", lo, t.close(),
                    t.sma200() != null && t.close() > t.sma200() * 1.15 ? String.format(Locale.ROOT, " Price is %.0f%% above its 200-day average — wait for a pullback rather than chase.", (t.close() / t.sma200() - 1) * 100) : "");
        }
        String exit;
        if (r == Recommendation.SELL) exit = "Exit the position, in 2–3 sessions if volumes are thin.";
        else if (r == Recommendation.PARTIAL_SELL) {
            Double w = pos == null ? null : pos.weightOfTotalAssetsPct();
            exit = w != null && w > DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS
                    ? String.format(Locale.ROOT, "Sell about %.0f%% of the position to bring it to %.0f%% of total assets.",
                    (1 - DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS / w) * 100, DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS)
                    : "Sell about a third of the position and reassess after the next results.";
        } else exit = "No sale recommended; act on the triggers below.";
        String stop = h.isLongTerm()
                ? "No price stop-loss: for a " + h.label() + " horizon, exit when the business case breaks, not on volatility."
                : t != null && t.sma200() != null
                ? String.format(Locale.ROOT, "Close below ₹%.1f (3%% under the 200-day average).", t.sma200() * 0.97)
                : "Not set — too little price history.";
        String sizing = r.isBuy()
                ? "A new position up to 5% of total assets; never above the " + DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS + "% single-stock limit."
                + (pos != null && pos.weightOfTotalAssetsPct() != null ? String.format(Locale.ROOT, " Now %.1f%%.", pos.weightOfTotalAssetsPct()) : "")
                : pos != null && pos.weightOfTotalAssetsPct() != null ? String.format(Locale.ROOT, "Currently %.1f%% of total assets.", pos.weightOfTotalAssetsPct()) : null;
        if (r == Recommendation.INSUFFICIENT_DATA) {
            return InvestmentDecision.ActionPlan.builder().entry("No action until the missing data is available.")
                    .exit("No action until the missing data is available.").reconsiderIf(List.of("The data gaps listed below are filled")).build();
        }
        return InvestmentDecision.ActionPlan.builder().entry(entry).exit(exit).stopLoss(stop).positionSizing(sizing)
                .reconsiderIf(reconsider).taxAndCost(DecisionAssembler.taxNote(pos, r, true)).build();
    }

    static InvestmentDecision.ActionPlan withMarketNote(InvestmentDecision.ActionPlan p, DecisionPolicy.Outcome o, MarketContext m) {
        if (m == null || !o.recommendation().isBuy() || m.entryNote() == null || p.getEntry() == null) return p;
        p.setEntry(p.getEntry() + " " + m.entryNote());
        return p;
    }

    private NewsDigest safeNews(String symbol, QuoteDto quote) {
        try {
            return intelligence.companyNews(symbol, quote == null ? null : quote.getName());
        } catch (Exception e) {
            log.debug("News unavailable for {}: {}", symbol, e.getMessage());
            return NewsDigest.unavailable("News collection failed: " + e.getClass().getSimpleName());
        }
    }

    private MarketContext safeMarket() {
        try {
            return intelligence.market();
        } catch (Exception e) {
            log.debug("Market context unavailable: {}", e.getMessage());
            return null;
        }
    }

    static String alternative(Recommendation r) {
        if (r == Recommendation.AVOID || r.isSell()) {
            return "A low-cost Nifty 50 or Nifty 500 index fund gives diversified equity exposure without single-company risk.";
        }
        return null;
    }

    private static List<InvestmentDecision.Source> sources(String symbol, StockFundamentals f, DatedSeries closes, DatedSeries bench) {
        String sym = MarketDataService.toYahooSymbol(symbol);
        String nse = symbol.replace(".NS", "").replace(".BO", "");
        List<InvestmentDecision.Source> s = new ArrayList<>();
        s.add(new InvestmentDecision.Source("Yahoo Finance — daily prices", "https://finance.yahoo.com/quote/" + sym + "/history",
                closes.lastDate() == null ? null : closes.lastDate().toString(), "Primary price data"));
        if (f != null) s.add(new InvestmentDecision.Source("Yahoo Finance — fundamentals (quoteSummary)", "https://finance.yahoo.com/quote/" + sym + "/key-statistics",
                f.mostRecentQuarter() == null ? null : "quarter ending " + f.mostRecentQuarter(), "Secondary (third-party) fundamentals"));
        s.add(new InvestmentDecision.Source("Nifty 50 index", "https://finance.yahoo.com/quote/%5ENSEI/history",
                bench.lastDate() == null ? null : bench.lastDate().toString(), "Benchmark for relative strength"));
        s.add(new InvestmentDecision.Source("NSE quote and filings", "https://www.nseindia.com/get-quotes/equity?symbol=" + nse, null,
                "Primary source to verify manually — not connected"));
        return s;
    }

    private DailySeries series(String symbol) {
        try {
            return marketData.getDailySeries(symbol, 200);
        } catch (Exception e) {
            log.debug("Daily series unavailable for {}: {}", symbol, e.getMessage());
            return null;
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

    static DatedSeries toSeries(DailySeries ds) {
        if (ds == null || ds.isEmpty()) return DatedSeries.empty();
        Map<LocalDate, BigDecimal> m = new LinkedHashMap<>();
        for (PriceHistory b : ds.bars()) m.put(b.getDate(), b.getClose());
        return DatedSeries.of(m);
    }

    static List<Double> volumes(DailySeries ds, DatedSeries closes) {
        if (ds == null || closes.isEmpty()) return null;
        Map<LocalDate, Long> vol = new LinkedHashMap<>();
        for (PriceHistory b : ds.bars()) vol.put(b.getDate(), b.getVolume());
        List<Double> out = new ArrayList<>(closes.size());
        for (LocalDate d : closes.dates()) {
            Long v = vol.get(d);
            if (v == null) return null;
            out.add(v.doubleValue());
        }
        return out;
    }

    private PositionContext position(Long userId, String symbol, QuoteDto quote) {
        if (userId == null) return PositionContext.notHeld();
        try {
            String canon = MarketDataService.canonicalSymbol(symbol);
            List<Holding> all = portfolioContext.getAllHoldings(userId);
            List<Holding> mine = all.stream()
                    .filter(h -> !PortfolioContextService.isMf(h) && h.getSymbol() != null
                            && MarketDataService.canonicalSymbol(h.getSymbol()).equals(canon))
                    .toList();
            PortfolioContext ctx = portfolioContext.build(userId);
            String sector = quote != null ? quote.getSector() : null;
            Double sectorPct = sectorExposure(ctx, sector);
            com.marketai.decision.model.Concentration c = lookThrough.forStock(userId, symbol,
                    quote != null ? quote.getName() : null, sector, all, ctx, LocalDate.now());
            if (mine.isEmpty()) return PositionContext.notHeldIn(sector, sectorPct).withConcentration(c);
            double qty = 0, cost = 0, value = 0;
            LocalDate earliest = null;
            for (Holding h : mine) {
                double q = h.getQuantity() == null ? 0 : h.getQuantity().doubleValue();
                double avg = h.getAverageCost() == null ? 0 : h.getAverageCost().doubleValue();
                double px = h.getCurrentPrice() != null ? h.getCurrentPrice().doubleValue() : avg;
                qty += q;
                cost += q * avg;
                value += q * px;
                if (h.getBuyDate() != null && (earliest == null || h.getBuyDate().isBefore(earliest))) earliest = h.getBuyDate();
            }
            Double ofAssets = pct(value, ctx.getTotalAssets());
            Double ofEquity = pct(value, ctx.getEquityCurrent());
            return new PositionContext(qty > 0, cost > 0 ? (value / cost - 1) * 100 : null,
                    earliest == null ? null : ChronoUnit.DAYS.between(earliest, LocalDate.now()),
                    ofAssets, ofEquity, sectorPct, sector, null, null, c);
        } catch (Exception e) {
            log.debug("Position context unavailable for {}: {}", symbol, e.getMessage());
            return PositionContext.notHeld();
        }
    }

    /** The sector's share of direct-stock equity; null when unknown (not zero). */
    public static Double sectorExposure(PortfolioContext ctx, String sector) {
        if (ctx == null || sector == null || ctx.getSectorExposures() == null) return null;
        return ctx.getSectorExposures().stream().filter(e -> sector.equalsIgnoreCase(e.getLabel()))
                .map(PortfolioContext.Exposure::getPercentOfEquity).findFirst().orElse(null);
    }

    private static Double pct(double v, BigDecimal total) {
        return total == null || total.signum() <= 0 ? null : v / total.doubleValue() * 100;
    }
}
