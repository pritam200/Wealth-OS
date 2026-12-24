package com.marketai.decision.discover;

import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.market.MarketContext;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.decision.service.MarketIntelligenceService;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.market.entity.Stock;
import com.marketai.market.repository.StockRepository;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.overlap.SchemePortfolioService;
import com.marketai.mf.service.MfPeerComparisonService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.amfi.dto.AmfiNavResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Discover Investments: market-wide screens over the stock universe and each SEBI fund category,
 * and a personal ranking of additions that fit the user's existing portfolio. Every candidate is
 * scored by the same engine as its own decision page; nothing is ranked on returns alone, and a
 * lens with no qualifying instrument stays empty.
 *
 * <p>The stock scan reads each universe stock through the normal data path, one at a time with a
 * pause between, in the background. Results are served from the last completed (or in-progress)
 * scan with its timestamp and coverage.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DiscoverService {

    static final Duration SCAN_TTL = Duration.ofHours(12);
    static final long PAUSE_MS = 250;
    /** Share of total assets a new single stock may take — the same starting size the decision's action plan uses. */
    static final double NEW_STOCK_PCT_OF_ASSETS = 5;

    private final StockRepository stockRepository;
    private final StockDecisionService stocks;
    private final MarketIntelligenceService intelligence;
    private final PortfolioContextService portfolioContext;
    private final MfPeerComparisonService peers;
    private final AmfiNavService amfi;
    private final SchemePortfolioService schemePortfolios;

    public record ScanEntry(StockScreen.Candidate candidate, InvestmentDecision decision) {}

    private final Map<String, ScanEntry> scan = new ConcurrentHashMap<>();
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private volatile Instant scanStarted, scanFinished;
    private volatile int universeSize, scanFailed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "discover-scan");
        t.setDaemon(true);
        return t;
    });

    public record LensView(String id, String title, String description, String criteria, boolean available,
                           String unavailableReason, List<String> members) {}

    public record PersonalFit(String symbolOrCode, String recommendation, String recommendationLabel, boolean held,
                              Double suggestedAmount, Double sectorPctNow, Double sectorPctAfter, Double fitScore,
                              List<String> notes, String holdJustification) {}

    public record ScanStatus(String state, Instant startedAt, Instant finishedAt, int universe, int scanned, int failed,
                             int insufficient) {}

    public record StockDiscovery(ScanStatus status, MarketContext market, List<LensView> lenses,
                                 List<StockScreen.Candidate> candidates, List<StockScreen.Candidate> best,
                                 List<PersonalFit> forYou, String horizon, String methodology, List<String> limitations) {}

    public record FundCategory(String category, String bucket, int universe, int withHistory, boolean loading,
                               Instant builtAt, List<FundScreen.Candidate> candidates) {}

    public record FundDiscovery(String bucket, List<FundCategory> categories, List<LensView> lenses,
                                List<FundScreen.Candidate> best, List<PersonalFit> forYou, MarketContext market,
                                String horizon, String methodology, List<String> limitations) {}

    // ───────────────────────── stocks ─────────────────────────

    public StockDiscovery stocks(Long userId, String horizonParam) {
        startScanIfStale();
        Horizon h = Horizon.parse(horizonParam);
        List<ScanEntry> entries = new ArrayList<>(scan.values());
        List<StockScreen.Candidate> all = entries.stream().map(ScanEntry::candidate)
                .sorted(Comparator.comparing((StockScreen.Candidate c) -> c.composite() == null ? 9 : -c.composite())).toList();
        List<LensView> lenses = new ArrayList<>();
        for (StockScreen.Lens l : StockScreen.LENSES) {
            List<String> members = all.stream().filter(c -> c.lenses().contains(l.id())).map(StockScreen.Candidate::symbol).toList();
            lenses.add(new LensView(l.id(), l.title(), l.description(), l.criteria(), l.available(), l.unavailableReason(), members));
        }
        int insufficient = (int) all.stream().filter(c -> c.recommendation() == Recommendation.INSUFFICIENT_DATA).count();
        ScanStatus st = new ScanStatus(scanning.get() ? "SCANNING" : scanFinished == null ? "NOT_STARTED" : "READY",
                scanStarted, scanFinished, universeSize, all.size(), scanFailed, insufficient);
        MarketContext market = safeMarket();
        List<PersonalFit> forYou = userId == null ? List.of() : personalStocks(userId, entries, h);
        return new StockDiscovery(st, market, lenses, all, StockScreen.best(all, 10), forYou, h.name(),
                "Each stock in the universe is scored by the decision engine (fundamentals, growth, valuation, technical, risk; −2…+2 each, weighted for a "
                        + h.label() + " horizon in your view, long-term in the market-wide list). Lenses are fixed rules on those scores and the raw inputs. "
                        + "'Best rated' lists only BUY/STRONG BUY decisions without a high-severity red flag, ordered by confidence then composite. "
                        + "'For you' re-runs the same policy with your sector exposure and holdings.",
                List.of("Universe: the stocks in the app's stock master (popular NSE names plus your holdings), not every listed company.",
                        "Market-wide list is scored for a long-term horizon; news is checked for buy-rated names only.",
                        "Fundamentals are Yahoo Finance quoteSummary figures (third-party, trailing twelve months); ROCE, promoter holding and multi-year history are not available.",
                        "Market-cap bands use approximate AMFI cut-offs (₹1 lakh Cr large, ₹33,000 Cr mid), not the official list."));
    }

    List<PersonalFit> personalStocks(Long userId, List<ScanEntry> entries, Horizon h) {
        PortfolioContext ctx;
        Set<String> held = new HashSet<>();
        try {
            ctx = portfolioContext.build(userId);
            for (Holding x : portfolioContext.getAllHoldings(userId)) {
                if (!PortfolioContextService.isMf(x) && x.getSymbol() != null) held.add(MarketDataService.canonicalSymbol(x.getSymbol()));
            }
        } catch (Exception e) {
            log.debug("Portfolio context unavailable for discover: {}", e.getMessage());
            return List.of();
        }
        double stocksValue = ctx.getStocksValue() == null ? 0 : ctx.getStocksValue().doubleValue();
        double totalAssets = ctx.getTotalAssets() == null ? 0 : ctx.getTotalAssets().doubleValue();
        Map<String, Double> sectorValue = new LinkedHashMap<>();
        if (ctx.getSectorExposures() != null) {
            for (PortfolioContext.Exposure e : ctx.getSectorExposures()) {
                if (e.getLabel() != null && e.getValue() != null) sectorValue.put(e.getLabel().toLowerCase(Locale.ROOT), e.getValue().doubleValue());
            }
        }
        List<PersonalFit> out = new ArrayList<>();
        for (ScanEntry se : entries) {
            StockScreen.Candidate c = se.candidate();
            InvestmentDecision d = se.decision();
            if (d.getDimensions() == null || d.getRecommendation() == Recommendation.INSUFFICIENT_DATA) continue;
            boolean isHeld = held.contains(MarketDataService.canonicalSymbol(c.symbol()));
            if (isHeld) continue;
            Double add = totalAssets > 0 ? totalAssets * NEW_STOCK_PCT_OF_ASSETS / 100 : null;
            Double secNow = null, secAfter = null;
            if (c.sector() != null && stocksValue > 0) {
                double sv = sectorValue.getOrDefault(c.sector().toLowerCase(Locale.ROOT), 0d);
                secNow = round1(sv / stocksValue * 100);
                if (add != null) secAfter = round1((sv + add) / (stocksValue + add) * 100);
            }
            PositionContext pos = PositionContext.notHeldIn(c.sector(), secNow);
            DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(DecisionPolicy.Instrument.STOCK, true, false,
                    d.getDimensions(), d.getQualityChecks(), d.getDataQuality() == null ? DataGrade.PARTIALLY_VERIFIED : d.getDataQuality(), h, pos));
            if (d.getNews() != null) o = DecisionPolicy.applyNews(o, false, NewsIntelligence.overlay(d.getNews().events()));
            if (!o.recommendation().isBuy()) continue;
            List<String> notes = new ArrayList<>();
            double adj = 0;
            if (secNow != null && secNow == 0) {
                notes.add("Adds a sector you do not hold (" + c.sector() + ") — improves diversification.");
                adj += 0.15;
            } else if (secAfter != null && secAfter > 25) {
                notes.add(String.format(Locale.ROOT, "%s would rise to %.0f%% of your stocks (limit %.0f%%).", c.sector(), secAfter, DecisionPolicy.SECTOR_LIMIT_PCT_OF_EQUITY));
                adj -= 0.25;
            } else if (secNow != null) {
                notes.add(String.format(Locale.ROOT, "%s is %.0f%% of your stocks now, %s after.", c.sector(), secNow, secAfter == null ? "—" : String.format(Locale.ROOT, "%.0f%%", secAfter)));
            }
            if (add != null) notes.add(String.format(Locale.ROOT, "Starting size up to ₹%,.0f (%.0f%% of total assets), in 2–3 tranches.", add, NEW_STOCK_PCT_OF_ASSETS));
            if (c.redFlags().stream().anyMatch(r -> "MEDIUM".equals(r.severity()))) notes.add("Has medium-severity red flags — read them before buying.");
            double fit = (o.composite() == null ? 0 : o.composite()) + adj;
            out.add(new PersonalFit(c.symbol(), o.recommendation().name(), o.recommendation().label(), false, add, secNow, secAfter,
                    Math.round(fit * 100) / 100d, notes, o.holdJustification()));
        }
        out.sort(Comparator.comparing((PersonalFit p) -> -p.fitScore()));
        return out.stream().limit(10).toList();
    }

    public synchronized void startScanIfStale() {
        if (scanning.get()) return;
        if (scanFinished != null && scanFinished.plus(SCAN_TTL).isAfter(Instant.now())) return;
        startScan();
    }

    @Scheduled(cron = "0 45 18 * * MON-FRI", zone = "Asia/Kolkata")
    public void scheduledScan() {
        if (!scanning.get()) startScan();
    }

    private void startScan() {
        if (!scanning.compareAndSet(false, true)) return;
        scanStarted = Instant.now();
        worker.execute(() -> {
            int failed = 0;
            try {
                List<String> universe = stockRepository.findAll().stream().filter(Stock::isActive).map(Stock::getSymbol)
                        .filter(s -> s != null && !s.startsWith("^")).distinct().toList();
                universeSize = universe.size();
                DatedSeries bench = stocks.benchmarkSeries();
                for (String sym : universe) {
                    try {
                        StockDecisionService.Evaluated ev = stocks.evaluateForDiscovery(sym, bench, Horizon.LONG, false);
                        if (ev.decision().getRecommendation() != null && ev.decision().getRecommendation().isBuy()) {
                            // Buy-rated names are re-checked against current news and filings before they are listed.
                            ev = stocks.evaluateForDiscovery(sym, bench, Horizon.LONG, true);
                        }
                        StockScreen.Candidate c = StockScreen.candidate(sym, ev.sector(), ev.industry(), ev.decision(), ev.fundamentals(), ev.technicals());
                        scan.put(sym, new ScanEntry(c, ev.decision()));
                    } catch (Exception e) {
                        failed++;
                        log.debug("Discover scan failed for {}: {}", sym, e.getMessage());
                    }
                    scanFailed = failed;
                    Thread.sleep(PAUSE_MS);
                }
                scanFinished = Instant.now();
                log.info("Discover scan finished: {} stocks, {} failed", universe.size(), failed);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("Discover scan aborted: {}", e.getMessage());
            } finally {
                scanning.set(false);
            }
        });
    }

    // ───────────────────────── funds ─────────────────────────

    public FundDiscovery funds(Long userId, String bucketParam, String horizonParam) {
        Horizon h = Horizon.parse(horizonParam);
        MfCategoryBucket bucket;
        try {
            bucket = MfCategoryBucket.valueOf(bucketParam == null ? "FLEXI_CAP" : bucketParam.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            bucket = MfCategoryBucket.FLEXI_CAP;
        }
        MfCategoryBucket b = bucket;
        List<FundCategory> cats = new ArrayList<>();
        for (String cat : peers.categories()) {
            if (MfCategoryBucket.from(cat) != b) continue;
            MfPeerComparisonService.CategorySnapshot snap = peers.category(cat);
            List<FundScreen.Candidate> cands = snap.peers().isEmpty() ? List.of() : FundScreen.screen(cat, snap.peers(), h, LocalDate.now());
            cats.add(new FundCategory(cat, b.name(), snap.universe(), snap.peers().size(), snap.loading(), snap.builtAt(), cands));
        }
        List<FundScreen.Candidate> all = cats.stream().flatMap(c -> c.candidates().stream()).toList();
        List<LensView> lenses = new ArrayList<>();
        for (FundScreen.Lens l : FundScreen.LENSES) {
            List<String> members = all.stream().filter(c -> c.lenses().contains(l.id())).map(FundScreen.Candidate::schemeCode).toList();
            lenses.add(new LensView(l.id(), l.title(), l.description(), l.criteria(), l.available(), l.unavailableReason(), members));
        }
        List<PersonalFit> forYou = userId == null ? List.of() : personalFunds(userId, all, h);
        return new FundDiscovery(b.name(), cats, lenses, FundScreen.best(all, 10), forYou, safeMarket(), h.name(),
                "Direct Growth plans only, ranked only within their own SEBI category. Each fund is scored by the fund engine: performance vs category "
                        + "(3Y/5Y CAGR percentiles, 1Y never scored), consistency (rolling 3Y), risk-adjusted return (Sharpe, Sortino, drawdown) and cost. "
                        + "'Best rated' lists BUY/STRONG BUY funds without a high-severity red flag, by confidence then composite.",
                List.of("Peers per category are capped at the first 80 Direct Growth schemes in the AMFI list; closed and merged schemes are absent (survivorship bias).",
                        "Benchmark capture ratios, TER, AUM, manager tenure, portfolio turnover and exit load are not in the screen; open a fund for its full analysis.",
                        "Index funds cannot get a decision here (tracking error needs the index series); the index lens compares funds on the same index instead.",
                        "Debt funds are judged on NAV behaviour only — credit quality, duration and YTM are not ingested."));
    }

    List<PersonalFit> personalFunds(Long userId, List<FundScreen.Candidate> all, Horizon h) {
        List<String> heldCodes;
        try {
            heldCodes = schemePortfolios.heldSchemeCodes(userId);
        } catch (Exception e) {
            return List.of();
        }
        Map<String, String> heldCategory = new LinkedHashMap<>();
        for (String code : heldCodes) {
            AmfiNavResult r = amfi.findByCode(code);
            if (r != null && r.getCategory() != null) heldCategory.put(code, r.getCategory());
        }
        LocalDate today = LocalDate.now();
        List<PersonalFit> out = new ArrayList<>();
        for (FundScreen.Candidate c : all) {
            if (c.recommendation() == null || !c.recommendation().isBuy()) continue;
            if (heldCodes.contains(c.schemeCode())) continue;
            List<String> notes = new ArrayList<>();
            double adj = 0;
            List<String> sameCat = heldCategory.entrySet().stream().filter(e -> e.getValue().equals(c.category())).map(Map.Entry::getKey).toList();
            if (!sameCat.isEmpty()) {
                notes.add("You already hold " + sameCat.size() + " fund(s) in " + c.category() + " — a second one adds little diversification; consider it as a replacement instead.");
                adj -= 0.3;
                for (String code : sameCat) {
                    SchemePortfolioService.Pair p = schemePortfolios.overlap(c.schemeCode(), code, today);
                    if ("OK".equals(p.status()) && p.result() != null) {
                        notes.add("Holdings overlap with " + code + ": " + p.result().overlapPercent().setScale(1, java.math.RoundingMode.HALF_UP) + "% (from disclosures as of " + p.result().asOf() + ").");
                    }
                }
            } else {
                notes.add("No fund from this category in your portfolio.");
            }
            if (h == Horizon.SHORT && !"DEBT".equals(c.bucket()) && !"LIQUID".equals(c.bucket())) {
                notes.add("Equity exposure is unsuitable for money needed within a year.");
                continue;
            }
            double fit = (c.composite() == null ? 0 : c.composite()) + adj;
            out.add(new PersonalFit(c.schemeCode(), c.recommendation().name(), c.recommendationLabel(), false, null, null, null,
                    Math.round(fit * 100) / 100d, notes, null));
        }
        out.sort(Comparator.comparing((PersonalFit p) -> -p.fitScore()));
        return out.stream().limit(10).toList();
    }

    /** Best-rated Direct Growth funds of an AMFI category, for callers that need fund ideas. */
    public record Ideas(List<FundScreen.Candidate> best, boolean loading, int screened) {}

    /**
     * Best-rated Direct Growth funds of an AMFI category, for callers that need fund ideas. With
     * {@code nameHas}, only schemes whose name contains it form the peer group (gold funds inside a
     * mixed fund-of-funds category are compared only with each other).
     */
    public Ideas bestInCategory(String category, String nameHas, int n) {
        List<MfPeerComparisonService.PeerMetrics> group;
        boolean loading;
        if (nameHas == null) {
            MfPeerComparisonService.CategorySnapshot snap = peers.category(category);
            group = snap.peers();
            loading = snap.loading();
        } else {
            MfPeerComparisonService.CategoryLeaders l = peers.leaders(category, nameHas, Integer.MAX_VALUE);
            group = l.leaders();
            loading = l.loading();
        }
        if (group.isEmpty()) return new Ideas(List.of(), loading, 0);
        return new Ideas(FundScreen.best(FundScreen.screen(category, group, Horizon.LONG, LocalDate.now()), n), loading, group.size());
    }

    private MarketContext safeMarket() {
        try {
            return intelligence.market();
        } catch (Exception e) {
            return null;
        }
    }

    private static Double round1(double v) {
        return Math.round(v * 10) / 10d;
    }
}
