package com.marketai.decision.service;

import com.marketai.decision.forecast.ScenarioForecaster;
import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.FundRiskMetrics;
import com.marketai.decision.calc.SeriesMath;
import com.marketai.decision.history.RecommendationHistoryService;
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
import com.marketai.decision.scoring.FundBenchmarks;
import com.marketai.decision.scoring.FundScorer;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.service.MarketDataService;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.mf.service.MfPeerComparisonService;
import com.marketai.mf.service.MfPerformanceService;
import com.marketai.mf.service.MfSchemeLinkService;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mutual-fund decisions, from the fund's own NAV record, its SEBI-category peers (same plan,
 * growth option) and, where one exists, the category's index. The user's P&amp;L and XIRR are
 * deliberately not inputs to the fund's quality: when you bought says nothing about how good the
 * fund is. They only shape the tax note and the position context.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FundDecisionService {

    private final AmfiNavService amfi;
    private final MfNavHistoryRepository navRepository;
    private final MfNavHistoryService navHistoryService;
    private final MfPerformanceService performance;
    private final MfPeerComparisonService peers;
    private final MfSchemeLinkService schemeLink;
    private final MarketDataService marketData;
    private final PortfolioContextService portfolioContext;
    private final RecommendationHistoryService history;
    private final MarketIntelligenceService intelligence;

    public record FundRequest(String symbol, String fundName, String schemeCode, String horizon) {}

    public InvestmentDecision decide(Long userId, FundRequest req) {
        Horizon horizon = Horizon.parse(req.horizon());
        boolean assumed = req.horizon() == null || req.horizon().isBlank();
        String code = req.schemeCode();
        if ((code == null || code.isBlank()) && req.fundName() != null) {
            code = schemeLink.resolveSchemeCodeByFundName(req.fundName()).orElse(null);
        }
        AmfiNavResult scheme = code == null ? null : amfi.findByCode(code.trim());
        if (scheme == null) {
            return unlinked(req, horizon, assumed);
        }
        code = scheme.getSchemeCode();
        DatedSeries nav = navSeries(code);
        if (nav.size() < 250) {
            try { navHistoryService.fetchAndStoreHistory(code); } catch (Exception e) { log.debug("NAV fetch failed for {}: {}", code, e.getMessage()); }
            nav = navSeries(code);
        }
        MfCategoryBucket bucket = scheme.getCategoryBucket() != null ? scheme.getCategoryBucket() : MfCategoryBucket.from(scheme.getCategory());
        peers.compare(code);
        List<MfPerformanceMetrics> peerMetrics = peers.peersOf(code).stream().map(MfPeerComparisonService.PeerMetrics::m).toList();
        FundBenchmarks.Benchmark bm = FundBenchmarks.forCategory(bucket);
        FundBenchmarks.Benchmark tracked = bucket == MfCategoryBucket.INDEX ? FundBenchmarks.trackedIndex(scheme.getSchemeName()) : null;
        DatedSeries bmSeries = bm == null ? null : indexSeries(bm.symbol());
        DatedSeries trackedSeries = tracked == null ? null : indexSeries(tracked.symbol());
        PositionContext pos = position(userId, code, nav);

        InvestmentDecision d = evaluate(scheme, bucket, nav, performance.getPerformance(code), peerMetrics,
                bm, bmSeries, tracked, trackedSeries, pos, horizon, assumed, LocalDate.now());
        try {
            d.setMarketContext(intelligence.market());
        } catch (Exception e) {
            log.debug("Market context unavailable: {}", e.getMessage());
        }
        if (userId != null) {
            String benchSym = tracked != null ? tracked.symbol() : bm != null ? bm.symbol() : null;
            DatedSeries benchS = tracked != null ? trackedSeries : bmSeries;
            history.record(userId, d, benchSym, benchS == null ? null : benchS.last());
        }
        return d;
    }

    /** Everything after collection — pure. */
    static InvestmentDecision evaluate(AmfiNavResult scheme, MfCategoryBucket bucket, DatedSeries nav, MfPerformanceMetrics own,
                                       List<MfPerformanceMetrics> peerMetrics, FundBenchmarks.Benchmark bm, DatedSeries bmSeries,
                                       FundBenchmarks.Benchmark tracked, DatedSeries trackedSeries, PositionContext pos,
                                       Horizon horizon, boolean assumed, LocalDate today) {
        boolean direct = MfPeerComparisonService.isDirect(scheme.getSchemeName());
        boolean growth = MfPeerComparisonService.isGrowth(scheme.getSchemeName());
        boolean index = bucket == MfCategoryBucket.INDEX;
        double rf = DecisionAssembler.RISK_FREE_PCT;
        FundRiskMetrics m3 = FundRiskMetrics.compute(nav, bmSeries, 3, rf);
        FundRiskMetrics m5 = FundRiskMetrics.compute(nav, bmSeries, 5, rf);
        FundRiskMetrics vsIdx = null;
        if (trackedSeries != null) {
            vsIdx = FundRiskMetrics.compute(nav, trackedSeries, 3, rf);
            if (vsIdx.trackingError() == null) vsIdx = FundRiskMetrics.compute(nav, trackedSeries, 1, rf);
        }
        FundScorer.FundInputs in = new FundScorer.FundInputs(scheme.getSchemeName(), bucket, direct, own, peerMetrics,
                m3, m5, bm, vsIdx, tracked);
        String navAsOf = nav.lastDate() == null ? null : nav.lastDate().toString();
        String navUrl = "https://api.mfapi.in/mf/" + scheme.getSchemeCode();
        List<Dimension> dims = FundScorer.score(in).stream()
                .map(d -> d.mapSignals(sig -> sig.withProvenance(
                        sig.kind() == Evidence.Kind.FACT ? "AMFI scheme master" : "Computed from AMFI NAV history (mfapi.in)",
                        sig.kind() == Evidence.Kind.FACT ? "https://portal.amfiindia.com/spages/NAVAll.txt" : navUrl, navAsOf)))
                .toList();

        List<QualityCheck> checks = QualityGate.fund(new QualityGate.FundData(true, growth, nav, today,
                scheme.getNav() == null ? null : scheme.getNav().doubleValue(), scheme.getAsOf(), peerMetrics.size(), index));
        boolean equity = FundBenchmarks.isEquity(bucket);
        List<Evidence> assumptions = DecisionAssembler.commonAssumptions(horizon, assumed);
        if (!equity) {
            checks = new ArrayList<>(checks);
            checks.add(QualityCheck.fail("Debt/hybrid risk inputs", false,
                    "Credit quality, modified duration and yield-to-maturity are not ingested; only NAV-based risk is assessed."));
        }
        DataGrade grade = QualityGate.grade(checks);
        DecisionPolicy.Instrument inst = index ? DecisionPolicy.Instrument.INDEX_FUND : DecisionPolicy.Instrument.ACTIVE_FUND;
        DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(inst, equity,
                bucket == MfCategoryBucket.SECTORAL_THEMATIC, dims, checks, grade, horizon, pos));

        if (bm != null) assumptions.add(Evidence.assumption("Benchmark", bm.name(),
                "SEBI benchmark is " + bm.sebiBenchmark() + ". The price index omits dividends, so " + FundBenchmarks.PRICE_INDEX_BIAS * 100 + "% a year is allowed for before judging excess return."));
        assumptions.add(Evidence.assumption("Peer group", scheme.getCategory() + ", " + (direct ? "Direct" : "Regular") + " plan, growth option",
                "Funds are never ranked across categories."));

        List<InvestmentDecision.Source> sources = new ArrayList<>();
        sources.add(new InvestmentDecision.Source("AMFI NAVAll", "https://portal.amfiindia.com/spages/NAVAll.txt",
                scheme.getAsOf() == null ? null : scheme.getAsOf().toString(), "Primary: official daily NAV and SEBI category"));
        sources.add(new InvestmentDecision.Source("mfapi.in NAV history", "https://api.mfapi.in/mf/" + scheme.getSchemeCode(),
                nav.lastDate() == null ? null : nav.lastDate().toString(), "Secondary: historical NAVs (mirrors AMFI), cross-checked against NAVAll"));
        if (bm != null && bmSeries != null) sources.add(new InvestmentDecision.Source(bm.name(),
                "https://finance.yahoo.com/quote/" + bm.symbol().replace("^", "%5E") + "/history",
                bmSeries.lastDate() == null ? null : bmSeries.lastDate().toString(), "Benchmark (price-index proxy)"));
        sources.add(new InvestmentDecision.Source("AMC factsheet (expense ratio, holdings, manager)", "https://www.amfiindia.com/research-information/other-data/scheme-details",
                null, "Primary source to verify manually — not connected"));

        String alt = alternative(o.recommendation(), index, direct, own, peerMetrics);
        return DecisionAssembler.base(o, dims, checks, horizon, assumed, grade)
                .instrumentType("MUTUAL_FUND")
                .symbol(scheme.getSchemeCode())
                .schemeCode(scheme.getSchemeCode())
                .name(scheme.getSchemeName())
                .price(nav.last())
                .priceDate(nav.lastDate() == null ? null : nav.lastDate().toString())
                .priceKind("END_OF_DAY")
                .priceSource("NAV — mfapi.in history, cross-checked with AMFI NAVAll")
                .scoreTrail(DecisionAssembler.trail(o, dims, inst, horizon, scheme.getSchemeCode(), navAsOf))
                .actionPlan(plan(o, pos, equity, direct))
                .forecast(ScenarioForecaster.forecast(nav, ScenarioForecaster.FUND_HORIZONS))
                .alternative(alt)
                .sources(sources)
                .assumptions(assumptions)
                .methodology(index
                        ? "Index fund: judged on tracking error against the index it follows, and on cost. Returns are not ranked — an index fund's job is to match its index."
                        : "Active fund: ranked only against its SEBI category (same plan, growth option) on 3- and 5-year CAGR, rolling 3-year returns, "
                        + "3-year Sharpe, Sortino and drawdown, and downside capture against the category index. The 1-year return is shown, never scored. "
                        + "Each dimension is scored −2…+2; the composite decides the label, and concentration, redundancy and horizon rules can only make it more cautious.")
                .build();
    }

    static InvestmentDecision.ActionPlan plan(DecisionPolicy.Outcome o, PositionContext pos, boolean equity, boolean direct) {
        Recommendation r = o.recommendation();
        if (r == Recommendation.INSUFFICIENT_DATA) {
            return InvestmentDecision.ActionPlan.builder().entry("No action until the missing data is available.")
                    .exit("No action until the missing data is available.").reconsiderIf(List.of("The data gaps listed below are filled")).build();
        }
        String entry = r.isBuy()
                ? "Invest through a SIP, or in 3–6 monthly instalments — not as a lump sum chasing recent returns."
                : "No fresh investment recommended" + (r == Recommendation.HOLD ? "; an existing SIP can continue if this fund is within your plan." : ".");
        String exit = switch (r) {
            case SELL -> "Redeem and move the money to the alternative below; redeem units held over a year first (lower tax, no exit load).";
            case PARTIAL_SELL -> "Redeem part — enough to bring the fund back within your allocation — and stop new SIP instalments into it.";
            default -> "No redemption recommended.";
        };
        List<String> reconsider = new ArrayList<>(List.of(
                "Falls into the bottom quartile of its category on 3-year risk-adjusted return",
                "Fund manager or mandate changes (check the AMC's notices)",
                "A Direct plan switch becomes possible (if you hold the Regular plan)"));
        if (!direct) reconsider.add(0, "Switching to the Direct plan of the same fund lowers cost — it counts as a redemption for tax.");
        return InvestmentDecision.ActionPlan.builder()
                .entry(entry).exit(exit)
                .stopLoss("Not applicable to mutual funds — review on the triggers below, not on NAV swings.")
                .positionSizing(pos != null && pos.weightOfTotalAssetsPct() != null
                        ? String.format(Locale.ROOT, "This fund is %.1f%% of your total assets.", pos.weightOfTotalAssetsPct()) : null)
                .reconsiderIf(reconsider)
                .taxAndCost(DecisionAssembler.taxNote(pos, r, equity))
                .build();
    }

    static String alternative(Recommendation r, boolean index, boolean direct, MfPerformanceMetrics own, List<MfPerformanceMetrics> peers) {
        if (!(r.isSell() || r == Recommendation.AVOID || !direct)) return null;
        if (!direct && !r.isSell()) return "The Direct plan of this same fund — same portfolio, lower expense ratio.";
        if (index) return "Another index fund on the same index with a lower expense ratio and tracking error.";
        return peers.stream()
                .filter(p -> p.getSharpeRatio() != null && "3Y".equals(p.getRiskWindow()) && p.getReturn5YCagr() != null)
                .max(Comparator.comparing(MfPerformanceMetrics::getSharpeRatio))
                .map(p -> "Scheme " + p.getSchemeCode() + " has the best 3-year Sharpe in the same category (" + p.getSharpeRatio()
                        + ") with a 5-year record — compare its factsheet before switching.")
                .orElse("A low-cost index fund for the same segment of the market.");
    }

    private InvestmentDecision unlinked(FundRequest req, Horizon horizon, boolean assumed) {
        List<QualityCheck> checks = QualityGate.fund(new QualityGate.FundData(false, false, null, LocalDate.now(), null, null, 0, false));
        DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(DecisionPolicy.Instrument.ACTIVE_FUND, true, false,
                List.of(), checks, DataGrade.INSUFFICIENT, horizon, PositionContext.notHeld()));
        return DecisionAssembler.base(o, List.of(), checks, horizon, assumed, DataGrade.INSUFFICIENT)
                .instrumentType("MUTUAL_FUND").symbol(req.symbol()).name(req.fundName())
                .actionPlan(plan(o, null, true, true)).sources(List.of()).assumptions(List.of())
                .build();
    }

    private DatedSeries navSeries(String code) {
        Map<LocalDate, BigDecimal> m = new LinkedHashMap<>();
        for (MfNavHistory h : navRepository.findBySchemeCodeOrderByDateAsc(code)) m.put(h.getDate(), h.getNav());
        return DatedSeries.of(m);
    }

    private DatedSeries indexSeries(String symbol) {
        try {
            DailySeries ds = marketData.getDailySeries(symbol, 250);
            Map<LocalDate, BigDecimal> m = new LinkedHashMap<>();
            for (PriceHistory b : ds.bars()) m.put(b.getDate(), b.getClose());
            return DatedSeries.of(m);
        } catch (Exception e) {
            log.debug("Index series unavailable for {}: {}", symbol, e.getMessage());
            return null;
        }
    }

    /** The user's position in this scheme and its most correlated other fund, when held. */
    private PositionContext position(Long userId, String code, DatedSeries nav) {
        if (userId == null) return PositionContext.notHeld();
        try {
            List<Holding> mfs = portfolioContext.getAllHoldings(userId).stream().filter(PortfolioContextService::isMf).toList();
            List<Holding> mine = mfs.stream().filter(h -> code.equals(h.getAmfiSchemeCode())).toList();
            if (mine.isEmpty()) return PositionContext.notHeld();
            double cost = 0, value = 0;
            LocalDate earliest = null;
            for (Holding h : mine) {
                double q = h.getQuantity() == null ? 0 : h.getQuantity().doubleValue();
                double avg = h.getAverageCost() == null ? 0 : h.getAverageCost().doubleValue();
                double px = h.getCurrentPrice() != null ? h.getCurrentPrice().doubleValue() : avg;
                cost += q * avg;
                value += q * px;
                if (h.getBuyDate() != null && (earliest == null || h.getBuyDate().isBefore(earliest))) earliest = h.getBuyDate();
            }
            PortfolioContext ctx = portfolioContext.build(userId);
            Double ofAssets = ctx.getTotalAssets() == null || ctx.getTotalAssets().signum() <= 0 ? null : value / ctx.getTotalAssets().doubleValue() * 100;
            Double ofEquity = ctx.getEquityCurrent() == null || ctx.getEquityCurrent().signum() <= 0 ? null : value / ctx.getEquityCurrent().doubleValue() * 100;

            String redundant = null;
            Double bestCorr = null;
            DatedSeries mine3 = nav.since(nav.lastDate() == null ? LocalDate.now() : nav.lastDate().minusYears(3));
            for (Holding other : mfs) {
                String oc = other.getAmfiSchemeCode();
                if (oc == null || oc.equals(code)) continue;
                DatedSeries.AlignedReturns ar = mine3.alignWith(navSeries(oc));
                if (ar.size() < 250) continue;
                Double c = SeriesMath.correlation(ar.a(), ar.b());
                if (c != null && (bestCorr == null || c > bestCorr)) {
                    bestCorr = c;
                    redundant = other.getName() != null ? other.getName() : oc;
                }
            }
            return new PositionContext(value > 0, cost > 0 ? (value / cost - 1) * 100 : null,
                    earliest == null ? null : ChronoUnit.DAYS.between(earliest, LocalDate.now()),
                    ofAssets, ofEquity, null, null, redundant, bestCorr);
        } catch (Exception e) {
            log.debug("Position context unavailable for {}: {}", code, e.getMessage());
            return PositionContext.notHeld();
        }
    }
}
