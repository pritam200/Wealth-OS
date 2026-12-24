package com.marketai.decision.discover;

import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.decision.quality.QualityGate;
import com.marketai.decision.scoring.FundBenchmarks;
import com.marketai.decision.scoring.FundScorer;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.service.MfPeerComparisonService.PeerMetrics;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Screens one SEBI category of Direct Growth funds with the same scorer and policy as a single
 * fund's decision. Funds are compared only with their own category. Returns never rank on their
 * own: the composite weighs consistency and risk-adjusted return as heavily as raw return, and
 * the 1-year return is never scored.
 */
public final class FundScreen {

    private FundScreen() {}

    public record Metrics(BigDecimal return1Y, BigDecimal return3Y, BigDecimal return5Y, BigDecimal rolling3YAvg,
                          BigDecimal rolling3YMin, BigDecimal volatility, BigDecimal maxDrawdown3Y, BigDecimal sharpe,
                          BigDecimal sortino, LocalDate lastNavDate, Double historyYears) {}

    public record Candidate(String schemeCode, String name, String category, String bucket, Recommendation recommendation,
                            String recommendationLabel, String confidence, Double composite, String dataQuality,
                            Map<String, Double> scores, Map<String, Integer> percentiles, Metrics metrics,
                            List<StockScreen.RedFlag> redFlags, List<String> lenses, Map<String, String> lensReasons,
                            String trackedIndex, Double trackingGapVsPeers, List<String> reasons) {}

    public record Lens(String id, String title, String description, String criteria, boolean available, String unavailableReason) {}

    public static final List<Lens> LENSES = List.of(
            new Lens("CONSISTENT", "Consistent performers", "Rolling 3-year returns reliably near the top of the category.",
                    "Consistency score ≥ 1.0 and no 3-year stretch with a loss.", true, null),
            new Lens("RISK_ADJUSTED", "Best risk-adjusted", "Highest return per unit of risk in the category.",
                    "Risk-adjusted score ≥ 1.0 (Sharpe, Sortino and drawdown ranked within category).", true, null),
            new Lens("LOWER_VOLATILITY", "Lower volatility", "Smoother ride than category peers.",
                    "Volatility and 3-year drawdown both in the best quartile of the category.", true, null),
            new Lens("INDEX", "Attractive index funds", "Index funds that have tracked their index better than other funds on the same index.",
                    "3-year CAGR at or above the median of funds tracking the same index (≥3 such funds), volatility within 0.5 pts of theirs.", true, null),
            new Lens("LOW_COST", "Low cost", "Lowest expense ratio in the category.",
                    "Needs each scheme's TER.", false,
                    "Expense ratios (TER) are not ingested from AMC disclosures. Only Direct plans are listed, which removes distributor commission."),
            new Lens("CATEGORY_LEADERS", "Category leaders", "Strongest overall evidence in the category.",
                    "Buy-rated and composite in the top 10% of the category.", true, null),
            new Lens("IMPROVING", "Improving", "3-year rank much better than 5-year rank.",
                    "3-year percentile in the top quartile, 5-year percentile in the bottom half, consistency ≥ 0. Check manager continuity.", true, null),
            new Lens("AVOID", "Funds to avoid", "Persistent underperformance or weak risk-adjusted record.",
                    "Composite ≤ −0.5, or bottom quartile on both 3- and 5-year return, or a 3-year stretch with a loss.", true, null)
    );

    public static List<Candidate> screen(String category, List<PeerMetrics> peers, Horizon h, LocalDate today) {
        MfCategoryBucket bucket = MfCategoryBucket.from(category);
        boolean index = bucket == MfCategoryBucket.INDEX;
        boolean equity = FundBenchmarks.isEquity(bucket);
        List<Candidate> out = new ArrayList<>();
        for (PeerMetrics p : peers) {
            List<MfPerformanceMetrics> others = peers.stream().filter(o -> !o.schemeCode().equals(p.schemeCode())).map(PeerMetrics::m).toList();
            FundScorer.FundInputs in = new FundScorer.FundInputs(p.name(), bucket, true, p.m(), others, null, null,
                    null, null, index ? FundBenchmarks.trackedIndex(p.name()) : null);
            List<Dimension> dims = FundScorer.score(in);
            List<QualityCheck> checks = checks(p.m(), others.size(), today);
            DataGrade grade = QualityGate.grade(checks);
            DecisionPolicy.Instrument inst = index ? DecisionPolicy.Instrument.INDEX_FUND : DecisionPolicy.Instrument.ACTIVE_FUND;
            DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(inst, equity,
                    bucket == MfCategoryBucket.SECTORAL_THEMATIC, dims, checks, grade, h, PositionContext.notHeld()));
            Map<String, Double> scores = new LinkedHashMap<>();
            for (Dimension d : dims) scores.put(d.name(), d.usable() ? d.score() : null);
            MfPerformanceMetrics m = p.m();
            Map<String, Integer> pct = new LinkedHashMap<>();
            pct.put("3Y return", pctile(m.getReturn3YCagr(), others, MfPerformanceMetrics::getReturn3YCagr, true));
            pct.put("5Y return", pctile(m.getReturn5YCagr(), others, MfPerformanceMetrics::getReturn5YCagr, true));
            pct.put("Sharpe", pctile(m.getSharpeRatio(), others, MfPerformanceMetrics::getSharpeRatio, true));
            pct.put("Volatility", pctile(m.getAnnualisedVolatility(), others, MfPerformanceMetrics::getAnnualisedVolatility, false));
            pct.put("3Y drawdown", pctile(m.getMaxDrawdown3YPercent(), others, MfPerformanceMetrics::getMaxDrawdown3YPercent, false));
            Double years = m.getFirstNavDate() == null || m.getLastNavDate() == null ? null
                    : Math.round(ChronoUnit.DAYS.between(m.getFirstNavDate(), m.getLastNavDate()) / 365.25 * 10) / 10d;
            Metrics mm = new Metrics(m.getReturn1Y(), m.getReturn3YCagr(), m.getReturn5YCagr(), m.getRolling3YAvg(), m.getRolling3YMin(),
                    m.getAnnualisedVolatility(), m.getMaxDrawdown3YPercent(), m.getSharpeRatio(), m.getSortinoRatio(), m.getLastNavDate(), years);
            FundBenchmarks.Benchmark tracked = index ? FundBenchmarks.trackedIndex(p.name()) : null;
            out.add(new Candidate(p.schemeCode(), p.name(), category, bucket.name(), o.recommendation(), o.recommendation().label(),
                    o.confidence().name(), o.composite(), grade.name(), scores, pct, mm, redFlags(m, pct, bucket, years, others.size(), today),
                    new ArrayList<>(), new LinkedHashMap<>(), tracked == null ? null : tracked.name(), null,
                    o.recommendation() == Recommendation.INSUFFICIENT_DATA ? List.of(o.summary()) : o.keyReasons()));
        }
        if (index) applyIndexLens(out);
        applyLenses(out);
        out.sort(Comparator.comparing((Candidate c) -> c.composite() == null ? 9 : -c.composite()));
        return out;
    }

    static List<QualityCheck> checks(MfPerformanceMetrics m, int peers, LocalDate today) {
        List<QualityCheck> out = new ArrayList<>();
        out.add(QualityCheck.pass("Direct plan, growth option", true, "Screen lists Direct Growth plans only"));
        out.add(m.getObservationCount() >= 250 ? QualityCheck.pass("NAV history present", true, m.getObservationCount() + " NAVs")
                : QualityCheck.fail("NAV history present", true, "Under a year of NAV history is stored."));
        boolean fresh = m.getLastNavDate() != null && !m.getLastNavDate().isBefore(today.minusDays(7));
        out.add(fresh ? QualityCheck.pass("NAV is current", true, "Latest NAV " + m.getLastNavDate())
                : QualityCheck.fail("NAV is current", true, "Latest stored NAV " + m.getLastNavDate() + " is more than a week old."));
        out.add(peers + 1 >= FundScorer.MIN_PEERS ? QualityCheck.pass("Category peers", false, (peers + 1) + " funds with history")
                : QualityCheck.fail("Category peers", false, "Only " + (peers + 1) + " funds with history — ranks are not meaningful."));
        out.add(QualityCheck.fail("NAV cross-check (AMFI vs history)", false, "Not run in the screen; open the fund for the full check."));
        return out;
    }

    static List<StockScreen.RedFlag> redFlags(MfPerformanceMetrics m, Map<String, Integer> pct, MfCategoryBucket bucket,
                                              Double years, int peers, LocalDate today) {
        List<StockScreen.RedFlag> out = new ArrayList<>();
        Integer p3 = pct.get("3Y return"), p5 = pct.get("5Y return");
        if (p3 != null && p5 != null && p3 > 75 && p5 > 75) {
            out.add(new StockScreen.RedFlag("PERSISTENT_UNDERPERFORMANCE", "HIGH", "Bottom quartile of its category over both 3 and 5 years.", "performance-vs-category.3y-cagr-category-percentile"));
        }
        if (m.getRolling3YMin() != null && m.getRolling3YMin().signum() < 0) {
            out.add(new StockScreen.RedFlag("LOSS_OVER_3Y", "MEDIUM", "Lost money over at least one full 3-year stretch (" + m.getRolling3YMin() + "% a year).", "consistency.worst-rolling-3y-cagr"));
        }
        if (years != null && years < 3) {
            out.add(new StockScreen.RedFlag("SHORT_TRACK_RECORD", "MEDIUM", String.format(Locale.ROOT, "Only %.1f years of NAV history — too short to judge.", years), null));
        }
        Integer pd = pct.get("3Y drawdown");
        if (pd != null && pd > 75) out.add(new StockScreen.RedFlag("DEEP_DRAWDOWN", "MEDIUM", "3-year drawdown in the worst quartile of its category (" + m.getMaxDrawdown3YPercent() + "%).", "risk-adjusted-return.max-drawdown-3y-percentile"));
        if (bucket == MfCategoryBucket.SECTORAL_THEMATIC) out.add(new StockScreen.RedFlag("CONCENTRATED_MANDATE", "MEDIUM", "Sectoral/thematic fund — concentrated by design; keep under 10% of assets.", null));
        if (m.getLastNavDate() != null && m.getLastNavDate().isBefore(today.minusDays(7))) {
            out.add(new StockScreen.RedFlag("STALE_NAV", "HIGH", "Latest stored NAV is " + m.getLastNavDate() + ".", null));
        }
        if (peers + 1 < FundScorer.MIN_PEERS) out.add(new StockScreen.RedFlag("FEW_PEERS", "MEDIUM", "Too few category peers with history to rank.", null));
        return out;
    }

    private static void applyIndexLens(List<Candidate> out) {
        Map<String, List<Candidate>> byIndex = new LinkedHashMap<>();
        for (Candidate c : out) if (c.trackedIndex() != null) byIndex.computeIfAbsent(c.trackedIndex(), k -> new ArrayList<>()).add(c);
        for (var e : byIndex.entrySet()) {
            List<Candidate> g = e.getValue().stream().filter(c -> c.metrics().return3Y() != null).toList();
            if (g.size() < 3) continue;
            double med3 = median(g.stream().map(c -> c.metrics().return3Y().doubleValue()).toList());
            List<Double> vols = g.stream().filter(c -> c.metrics().volatility() != null).map(c -> c.metrics().volatility().doubleValue()).toList();
            Double medVol = vols.isEmpty() ? null : median(vols);
            for (Candidate c : g) {
                double gap = Math.round((c.metrics().return3Y().doubleValue() - med3) * 100) / 100d;
                int idx = out.indexOf(c);
                Candidate withGap = new Candidate(c.schemeCode(), c.name(), c.category(), c.bucket(), c.recommendation(), c.recommendationLabel(),
                        c.confidence(), c.composite(), c.dataQuality(), c.scores(), c.percentiles(), c.metrics(), c.redFlags(), c.lenses(),
                        c.lensReasons(), c.trackedIndex(), gap, c.reasons());
                out.set(idx, withGap);
                boolean volOk = medVol == null || c.metrics().volatility() == null || c.metrics().volatility().doubleValue() <= medVol + 0.5;
                if (gap >= 0 && volOk) {
                    withGap.lenses().add("INDEX");
                    withGap.lensReasons().put("INDEX", String.format(Locale.ROOT, "3Y CAGR %s%% vs %.2f%% median of %d funds tracking %s (gap %+.2f pts)",
                            c.metrics().return3Y(), med3, g.size(), e.getKey(), gap));
                }
            }
        }
    }

    private static void applyLenses(List<Candidate> out) {
        List<Double> comps = out.stream().map(Candidate::composite).filter(x -> x != null).sorted(Comparator.reverseOrder()).toList();
        Double top10 = comps.size() >= 10 ? comps.get(Math.max(0, comps.size() / 10 - 1)) : comps.isEmpty() ? null : comps.get(0);
        for (Candidate c : out) {
            Double cons = c.scores().get(FundScorer.CONSISTENCY), ra = c.scores().get(FundScorer.RISK_ADJUSTED);
            boolean noLoss3 = c.metrics().rolling3YMin() == null || c.metrics().rolling3YMin().signum() >= 0;
            boolean high = c.redFlags().stream().anyMatch(r -> "HIGH".equals(r.severity()));
            if (cons != null && cons >= 1.0 && noLoss3 && !high) {
                add(c, "CONSISTENT", String.format(Locale.ROOT, "Consistency %+.2f; average rolling 3Y %s%%, worst %s%%", cons,
                        c.metrics().rolling3YAvg(), c.metrics().rolling3YMin()));
            }
            if (ra != null && ra >= 1.0 && !high) {
                add(c, "RISK_ADJUSTED", String.format(Locale.ROOT, "Risk-adjusted %+.2f; Sharpe %s (percentile %s)", ra, c.metrics().sharpe(), c.percentiles().get("Sharpe")));
            }
            Integer pv = c.percentiles().get("Volatility"), pd = c.percentiles().get("3Y drawdown");
            if (pv != null && pd != null && pv <= 25 && pd <= 25 && !high) {
                add(c, "LOWER_VOLATILITY", "Volatility " + c.metrics().volatility() + "% (percentile " + pv + "), 3Y drawdown " + c.metrics().maxDrawdown3Y() + "% (percentile " + pd + ")");
            }
            if (top10 != null && c.composite() != null && c.composite() >= top10 && c.recommendation().isBuy() && !high) {
                add(c, "CATEGORY_LEADERS", "Composite " + c.composite() + " — top 10% of " + out.size() + " funds; " + c.recommendationLabel());
            }
            Integer p3 = c.percentiles().get("3Y return"), p5 = c.percentiles().get("5Y return");
            if (p3 != null && p5 != null && p3 <= 25 && p5 >= 50 && (cons == null || cons >= 0) && !high) {
                add(c, "IMPROVING", "3Y return percentile " + p3 + " vs 5Y percentile " + p5 + " — check whether the manager or strategy changed");
            }
            if ((c.composite() != null && c.composite() <= -0.5) || c.recommendation() == Recommendation.AVOID || high
                    || (p3 != null && p5 != null && p3 > 75 && p5 > 75) || !noLoss3) {
                add(c, "AVOID", high ? c.redFlags().stream().filter(r -> "HIGH".equals(r.severity())).findFirst().get().message()
                        : !noLoss3 ? "Lost money over a full 3-year stretch (" + c.metrics().rolling3YMin() + "% a year)"
                        : "Composite " + c.composite() + " — " + c.recommendationLabel());
            }
        }
    }

    private static void add(Candidate c, String lens, String why) {
        c.lenses().add(lens);
        c.lensReasons().put(lens, why);
    }

    /** Buy-rated funds without a high-severity red flag, strongest evidence first. */
    public static List<Candidate> best(List<Candidate> all, int n) {
        return all.stream().filter(c -> c.recommendation() != null && c.recommendation().isBuy()
                        && c.redFlags().stream().noneMatch(r -> "HIGH".equals(r.severity())))
                .sorted(Comparator.comparing((Candidate c) -> StockScreen.confRank(c.confidence()))
                        .thenComparing(c -> -(c.composite() == null ? -9 : c.composite())))
                .limit(n).toList();
    }

    static Integer pctile(BigDecimal mine, List<MfPerformanceMetrics> peers, Function<MfPerformanceMetrics, BigDecimal> f, boolean higherIsBetter) {
        if (mine == null) return null;
        List<BigDecimal> v = peers.stream().map(f).filter(x -> x != null).toList();
        if (v.size() < FundScorer.MIN_PEERS) return null;
        long better = v.stream().filter(x -> higherIsBetter ? x.compareTo(mine) > 0 : x.compareTo(mine) < 0).count();
        return (int) Math.round(better * 100.0 / v.size());
    }

    static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        s.sort(Comparator.naturalOrder());
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }
}
