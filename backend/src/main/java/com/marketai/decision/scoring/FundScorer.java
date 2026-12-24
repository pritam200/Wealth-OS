package com.marketai.decision.scoring;

import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.decision.calc.FundRiskMetrics;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.mf.dto.MfPerformanceMetrics;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static com.marketai.decision.scoring.ScoreBuilder.pct;

/**
 * The mutual-fund scoring model — separate from the stock model because a fund is judged on how
 * well it does its mandate, not on the business it owns.
 *
 * <ul>
 *   <li>Active funds are ranked only against peers in the same SEBI category, same plan
 *       (direct vs regular) and growth option — never across categories.</li>
 *   <li>Ranks use 3- and 5-year windows and rolling returns. The 1-year return is shown but never
 *       scored, so a recent hot streak cannot drive a recommendation.</li>
 *   <li>Risk-adjusted measures (Sharpe, Sortino, 3-year drawdown, downside capture) carry as much
 *       weight as raw return.</li>
 *   <li>Index funds are judged on how closely they track their index, not on return.</li>
 * </ul>
 */
public final class FundScorer {

    public static final String PERFORMANCE = "Performance vs category";
    public static final String CONSISTENCY = "Consistency";
    public static final String RISK_ADJUSTED = "Risk-adjusted return";
    public static final String COST = "Cost";
    public static final String TRACKING = "Index tracking";

    /** Fewer peers than this and a rank is not meaningful. */
    public static final int MIN_PEERS = 8;

    public record FundInputs(
            String schemeName,
            MfCategoryBucket bucket,
            boolean direct,
            MfPerformanceMetrics own,
            List<MfPerformanceMetrics> peers,
            FundRiskMetrics vsBenchmark3Y,
            FundRiskMetrics vsBenchmark5Y,
            FundBenchmarks.Benchmark benchmark,
            FundRiskMetrics vsTrackedIndex,
            FundBenchmarks.Benchmark trackedIndex) {}

    private FundScorer() {}

    public static boolean isIndexFund(FundInputs in) {
        return in.bucket() == MfCategoryBucket.INDEX;
    }

    public static List<Dimension> score(FundInputs in) {
        List<Dimension> out = new ArrayList<>();
        if (isIndexFund(in)) {
            out.add(tracking(in));
        } else {
            out.add(performance(in));
            out.add(consistency(in));
            out.add(riskAdjusted(in));
        }
        out.add(cost(in));
        return out;
    }

    /** 0 = best in category, 100 = worst. Null when too few peers have the metric. */
    static Integer percentile(BigDecimal mine, List<MfPerformanceMetrics> peers,
                              Function<MfPerformanceMetrics, BigDecimal> metric, boolean higherIsBetter) {
        if (mine == null || peers == null) return null;
        List<BigDecimal> values = peers.stream().map(metric).filter(v -> v != null).toList();
        if (values.size() < MIN_PEERS) return null;
        long better = values.stream().filter(v -> higherIsBetter ? v.compareTo(mine) > 0 : v.compareTo(mine) < 0).count();
        return (int) Math.round(better * 100.0 / values.size());
    }

    static final String PCT_BAND = "Percentile among same-category, same-plan peers (0 = best): ≤25 → +1.5 · ≤50 → +0.5 · ≤75 → −0.5 · >75 → −1.5";

    /** Category median of a metric, for the signal's comparison; null with too few peers. */
    static String median(List<MfPerformanceMetrics> peers, Function<MfPerformanceMetrics, BigDecimal> metric, String unit) {
        if (peers == null) return null;
        List<BigDecimal> v = peers.stream().map(metric).filter(x -> x != null).sorted().toList();
        if (v.size() < MIN_PEERS) return null;
        BigDecimal mid = v.size() % 2 == 1 ? v.get(v.size() / 2)
                : v.get(v.size() / 2 - 1).add(v.get(v.size() / 2)).divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP);
        return "Category median " + mid.stripTrailingZeros().toPlainString() + unit + " across " + v.size() + " peers";
    }

    static double bandScore(int p) {
        return p <= 25 ? 1.5 : p <= 50 ? 0.5 : p <= 75 ? -0.5 : -1.5;
    }

    static String quartile(int p) {
        return p <= 25 ? "top quartile" : p <= 50 ? "second quartile" : p <= 75 ? "third quartile" : "bottom quartile";
    }

    static Dimension performance(FundInputs in) {
        ScoreBuilder b = new ScoreBuilder(PERFORMANCE);
        MfPerformanceMetrics m = in.own();
        int peerCount = in.peers() == null ? 0 : in.peers().size();
        Integer p3 = percentile(m.getReturn3YCagr(), in.peers(), MfPerformanceMetrics::getReturn3YCagr, true);
        Integer p5 = percentile(m.getReturn5YCagr(), in.peers(), MfPerformanceMetrics::getReturn5YCagr, true);
        if (p3 != null) {
            b.add(bandScore(p3), 1, "3-year CAGR " + m.getReturn3YCagr() + "% — " + quartile(p3) + " of " + peerCount + " category peers",
                    Evidence.calc("3Y CAGR category percentile", p3 + " (0 = best)", "Same SEBI category, same plan, growth option"))
             .spec("Share of category peers with a higher 3-year NAV CAGR", PCT_BAND,
                   null, "Past returns; category leaders rotate. Weighted equal to risk-adjusted measures so returns cannot decide alone.",
                   ScoreBuilder.in("Fund 3Y CAGR", m.getReturn3YCagr() + "%", "AMFI NAV history (mfapi.in)", String.valueOf(m.getLastNavDate())));
            b.comparison(median(in.peers(), MfPerformanceMetrics::getReturn3YCagr, "%"));
        } else b.missing(m.getReturn3YCagr() == null ? "3-year return (fund has under 3 years of NAV history)" : "3-year category rank (fewer than " + MIN_PEERS + " peers with data)");
        if (p5 != null) {
            b.add(bandScore(p5), 1.2, "5-year CAGR " + m.getReturn5YCagr() + "% — " + quartile(p5),
                    Evidence.calc("5Y CAGR category percentile", p5 + " (0 = best)", null))
             .spec("Share of category peers with a higher 5-year NAV CAGR", PCT_BAND + " (weight 1.2)",
                   null, "Survivorship: merged or closed schemes are not in the peer set, which flatters the category.",
                   ScoreBuilder.in("Fund 5Y CAGR", m.getReturn5YCagr() + "%", "AMFI NAV history (mfapi.in)", String.valueOf(m.getLastNavDate())));
            b.comparison(median(in.peers(), MfPerformanceMetrics::getReturn5YCagr, "%"));
        } else b.missing("5-year category rank");
        FundRiskMetrics bm = in.vsBenchmark5Y() != null && in.vsBenchmark5Y().trackingDifference() != null ? in.vsBenchmark5Y() : in.vsBenchmark3Y();
        if (bm != null && bm.trackingDifference() != null && in.benchmark() != null) {
            double excess = bm.trackingDifference() - FundBenchmarks.PRICE_INDEX_BIAS;
            double s = excess > 0.02 ? 1 : excess > 0 ? 0.25 : excess > -0.02 ? -0.5 : -1;
            b.add(s, 0.6, String.format(Locale.ROOT, "%dY CAGR %s vs %s %s (after a %.1f%% allowance for dividends the price index omits)",
                            bm.windowYears(), pct(bm.cagr()), in.benchmark().name(), pct(bm.benchmarkCagr()), FundBenchmarks.PRICE_INDEX_BIAS * 100),
                    Evidence.calc("Excess return vs " + in.benchmark().name(), pct(excess), "SEBI benchmark is " + in.benchmark().sebiBenchmark() + "; price index used as proxy"))
             .spec("Fund CAGR − benchmark price-index CAGR − dividend allowance", ">+2 pts → +1 · >0 → +0.25 · >−2 pts → −0.5 · otherwise −1 (weight 0.6)",
                   null, "The total-return index (TRI) is not connected, so a price index plus an allowance is used.");
        }
        if (m.getReturn1Y() != null) {
            b.note("1-year return " + m.getReturn1Y() + "% — shown for context, not scored (one year is too short to judge a fund).", null);
        }
        return b.build(1);
    }

    static Dimension consistency(FundInputs in) {
        ScoreBuilder b = new ScoreBuilder(CONSISTENCY);
        MfPerformanceMetrics m = in.own();
        Integer pr = percentile(m.getRolling3YAvg(), in.peers(), MfPerformanceMetrics::getRolling3YAvg, true);
        if (pr != null) {
            b.add(bandScore(pr), 1, "Average rolling 3-year return " + m.getRolling3YAvg() + "% — " + quartile(pr),
                    Evidence.calc("Rolling 3Y average percentile", pr + " (0 = best)", "Over each fund's full stored history"))
             .spec("Average of every 3-year CAGR window in the NAV history, ranked within category", PCT_BAND,
                   null, "Funds with longer histories include more market cycles than younger peers.");
            b.comparison(median(in.peers(), MfPerformanceMetrics::getRolling3YAvg, "%"));
        } else b.missing("rolling 3-year returns vs peers");
        if (m.getRolling3YMin() != null) {
            double worst = m.getRolling3YMin().doubleValue();
            double s = worst >= 8 ? 1 : worst >= 0 ? 0 : -1;
            b.add(s, 0.75, "Worst 3-year stretch: " + worst + "% a year" + (worst < 0 ? " — lost money over a full 3 years" : ""),
                    Evidence.calc("Worst rolling 3Y CAGR", worst + "%", null))
             .spec("Lowest 3-year CAGR over all 3-year windows in the NAV history", "≥8% → +1 · ≥0% → 0 · <0% → −1 (weight 0.75)",
                   null, "Depends on which cycles the fund has lived through.");
        }
        return b.build(1);
    }

    static Dimension riskAdjusted(FundInputs in) {
        ScoreBuilder b = new ScoreBuilder(RISK_ADJUSTED);
        MfPerformanceMetrics m = in.own();
        boolean threeYear = "3Y".equals(m.getRiskWindow());
        if (!threeYear) {
            return Dimension.missing(RISK_ADJUSTED, "Risk-adjusted ratios need 3 years of NAV history to compare with peers.");
        }
        List<MfPerformanceMetrics> comparable = in.peers() == null ? List.of()
                : in.peers().stream().filter(p -> "3Y".equals(p.getRiskWindow())).toList();
        Integer ps = percentile(m.getSharpeRatio(), comparable, MfPerformanceMetrics::getSharpeRatio, true);
        if (ps != null) b.add(bandScore(ps), 1, "Sharpe ratio " + m.getSharpeRatio() + " (3Y) — " + quartile(ps),
                Evidence.calc("Sharpe (3Y) percentile", ps + " (0 = best)", null));
        if (ps != null) {
            b.spec("(Annualised return − risk-free rate) ÷ annualised volatility, 3Y, ranked within category", PCT_BAND,
                    null, "Assumes returns are roughly normal; penalises upside volatility too.");
            b.comparison(median(comparable, MfPerformanceMetrics::getSharpeRatio, ""));
        }
        else b.missing("Sharpe ratio vs peers");
        Integer pso = percentile(m.getSortinoRatio(), comparable, MfPerformanceMetrics::getSortinoRatio, true);
        if (pso != null) b.add(bandScore(pso), 1, "Sortino ratio " + m.getSortinoRatio() + " (3Y) — " + quartile(pso),
                Evidence.calc("Sortino (3Y) percentile", pso + " (0 = best)", null));
        if (pso != null) {
            b.spec("(Annualised return − risk-free rate) ÷ downside deviation, 3Y, ranked within category", PCT_BAND, null, null);
            b.comparison(median(comparable, MfPerformanceMetrics::getSortinoRatio, ""));
        }
        else b.missing("Sortino ratio vs peers");
        Integer pd = percentile(m.getMaxDrawdown3YPercent(), comparable, MfPerformanceMetrics::getMaxDrawdown3YPercent, false);
        if (pd != null) b.add(bandScore(pd), 0.8, "Worst fall in 3 years " + m.getMaxDrawdown3YPercent() + "% — " + quartile(pd) + " (smaller is better)",
                Evidence.calc("Max drawdown (3Y) percentile", pd + " (0 = shallowest)", null));
        if (pd != null) {
            b.spec("Largest peak-to-trough NAV fall in 3 years, ranked within category (smaller is better)", PCT_BAND + " (weight 0.8)",
                    null, "The next fall can be larger than the worst one observed.");
            b.comparison(median(comparable, MfPerformanceMetrics::getMaxDrawdown3YPercent, "%"));
        }
        else b.missing("3-year drawdown vs peers");
        FundRiskMetrics bm = in.vsBenchmark3Y();
        if (bm != null && bm.downCapture() != null) {
            double dc = bm.downCapture();
            double s = dc < 90 ? 1 : dc <= 105 ? 0 : -1;
            b.add(s, 0.8, String.format(Locale.ROOT, "Downside capture %.0f%% / upside %.0f%% vs %s", dc,
                            bm.upCapture() == null ? Double.NaN : bm.upCapture(), in.benchmark().name()),
                    Evidence.calc("Down-capture (3Y, monthly)", String.format(Locale.ROOT, "%.0f%%", dc), "100% = falls as much as the index"))
             .spec("Fund return ÷ benchmark return, over months when the benchmark fell", "<90% → +1 · ≤105% → 0 · >105% → −1 (weight 0.8)",
                   null, "Uses the price index as benchmark.");
        } else b.missing("capture ratios vs benchmark");
        if (bm != null && bm.beta() != null) {
            b.note(String.format(Locale.ROOT, "Beta %.2f, alpha %s a year vs %s", bm.beta(), pct(bm.alpha()), in.benchmark().name()), null);
        }
        return b.build(1);
    }

    static Dimension tracking(FundInputs in) {
        ScoreBuilder b = new ScoreBuilder(TRACKING);
        FundRiskMetrics t = in.vsTrackedIndex();
        if (in.trackedIndex() == null) {
            return Dimension.missing(TRACKING, "The index this fund tracks could not be identified from its name.");
        }
        if (t == null || t.trackingError() == null) {
            return Dimension.missing(TRACKING, "Not enough overlapping fund and " + in.trackedIndex().name() + " history to measure tracking.");
        }
        double te = t.trackingError();
        double s = te <= 0.005 ? 1.5 : te <= 0.01 ? 0.5 : te <= 0.02 ? -0.5 : -1.5;
        b.add(s, 1, String.format(Locale.ROOT, "Tracking error %.2f%% a year vs %s", te * 100, in.trackedIndex().name()),
                Evidence.calc("Tracking error (" + t.windowYears() + "Y)", String.format(Locale.ROOT, "%.2f%%", te * 100), "Std-dev of daily return differences × √252"))
         .spec("Standard deviation of (fund daily return − index daily return) × √252", "≤0.5% → +1.5 · ≤1% → +0.5 · ≤2% → −0.5 · >2% → −1.5",
               null, "Measured against the price index; NAV-timing differences add noise.");
        if (t.trackingDifference() != null) {
            b.note(String.format(Locale.ROOT, "Tracking difference %s a year vs the price index (the TRI includes ~%.1f%% dividends, so a fund matching the TRI shows about +%.1f%% here)",
                    pct(t.trackingDifference()), FundBenchmarks.PRICE_INDEX_BIAS * 100, FundBenchmarks.PRICE_INDEX_BIAS * 100),
                    Evidence.calc("Tracking difference vs price index", pct(t.trackingDifference()), null));
        }
        return b.build(1);
    }

    static Dimension cost(FundInputs in) {
        ScoreBuilder b = new ScoreBuilder(COST);
        if (in.direct()) {
            b.add(0.5, 1, "Direct plan — no distributor commission in the expense ratio",
                    Evidence.fact("Plan", "Direct", "AMFI scheme name", null))
             .spec("Plan type from the AMFI scheme name", "Direct → +0.5 · Regular → −1.5", null, "The actual TER is not ingested.");
        } else {
            b.add(-1.5, 1, "Regular plan — typically 0.5–1.5% a year costlier than the Direct plan of the same fund",
                    Evidence.fact("Plan", "Regular", "AMFI scheme name", null))
             .spec("Plan type from the AMFI scheme name", "Direct → +0.5 · Regular → −1.5", null, "The actual TER is not ingested.");
        }
        b.missing("expense ratio (TER is not ingested from AMC disclosures)");
        b.missing("exit load");
        return b.build(1);
    }
}
