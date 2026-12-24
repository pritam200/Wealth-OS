package com.marketai.decision.backtest;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.FundRiskMetrics;
import com.marketai.decision.calc.SeriesMath;
import com.marketai.decision.calc.Technicals;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.scoring.StockScorer;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Point-in-time replays of the parts of the engine that can be replayed honestly.
 *
 * <p><b>What is and is not tested.</b> The app stores daily prices and NAVs going back years, but
 * only the <em>current</em> fundamentals. Replaying the fundamentals and valuation dimensions
 * would use today's ROE to judge a 2019 decision — look-ahead bias — so they are not backtested.
 * The stock replay covers the price-based dimensions (technical and risk); the fund replay covers
 * the selection rule (rank by 3-year risk-adjusted return within a category).
 *
 * <p>Every evaluation date sees only data dated on or before it ({@link DatedSeries#upTo}).
 * Evaluation dates are spaced one horizon apart so outcomes do not overlap and each counts once.
 */
public final class Backtester {

    /** Round-trip cost: brokerage, STT, exchange charges, stamp duty and slippage — an assumption. */
    public static final double ROUND_TRIP_COST = 0.0025;

    private Backtester() {}

    public record Trade(LocalDate date, String signal, String regime, double score,
                        double stockReturn, double benchmarkReturn, double netExcess) {}

    public record SideStats(int count, Double hitRate, Double avgNetExcessPct) {}

    public record StockReport(String symbol, int horizonDays, LocalDate from, LocalDate to, int evaluations,
                              SideStats buy, SideStats sell, SideStats neutral,
                              Map<String, SideStats> buyByRegime, Map<String, SideStats> sellByRegime,
                              int falsePositives, int missedWinners, Double strategyCagrPct,
                              Double benchmarkCagrPct, Double strategyMaxDrawdownPct, List<Trade> trades,
                              List<String> caveats) {}

    /**
     * Replays the technical and risk scoring every {@code horizonDays} and measures the following
     * {@code horizonDays} against the benchmark, net of costs and tax on gains.
     */
    public static StockReport stock(String symbol, DatedSeries closes, DatedSeries bench, int horizonDays) {
        List<Trade> trades = new ArrayList<>();
        List<String> caveats = new ArrayList<>(List.of(
                "Fundamentals and valuation are not replayed: historical fundamentals are not stored, and using today's would be look-ahead.",
                String.format("Costs: %.2f%% round trip per trade; tax at 20%% STCG (under 1 year) or 12.5%% LTCG on gains.", ROUND_TRIP_COST * 100),
                "Benchmark is the Nifty 50 price index (dividends excluded).",
                "One stock's history gives few independent samples; treat hit rates with wide error bars."));
        if (closes == null || closes.size() < 300 || bench == null || bench.isEmpty()) {
            return new StockReport(symbol, horizonDays, null, null, 0, empty(), empty(), empty(), Map.of(), Map.of(),
                    0, 0, null, null, null, List.of(), List.of("Under 300 daily bars — nothing to replay."));
        }
        double tax = horizonDays < 365 ? 0.20 : 0.125;
        LocalDate first = closes.dates().get(260);
        LocalDate lastStart = closes.lastDate().minusDays(horizonDays);
        double equity = 1, benchEquity = 1, peak = 1, worst = 0;
        for (LocalDate t = first; !t.isAfter(lastStart); t = t.plusDays(horizonDays)) {
            DatedSeries past = closes.upTo(t);
            DatedSeries benchPast = bench.upTo(t);
            if (past.size() < 260) continue;
            Technicals tech = Technicals.compute(past, null, benchPast);
            Dimension td = StockScorer.technical(tech);
            Dimension rd = StockScorer.risk(tech);
            if (!td.usable() || !rd.usable()) continue;
            double score = (0.35 * td.score() + 0.20 * rd.score()) / 0.55;
            String signal = score >= 0.5 ? "BUY" : score <= -0.5 ? "SELL" : "NEUTRAL";

            Double s0 = closes.valueOnOrBefore(t, 7), s1 = closes.valueOnOrBefore(t.plusDays(horizonDays), 7);
            Double b0 = bench.valueOnOrBefore(t, 7), b1 = bench.valueOnOrBefore(t.plusDays(horizonDays), 7);
            if (s0 == null || s1 == null || b0 == null || b1 == null) continue;
            double sr = s1 / s0 - 1, br = b1 / b0 - 1;
            double netStock = sr - ROUND_TRIP_COST - Math.max(0, sr) * tax;
            double netBench = br - Math.max(0, br) * tax;
            double netExcess = netStock - netBench;
            Double b12 = SeriesMath.returnOver(benchPast, t, 365);
            String regime = b12 == null ? "UNKNOWN" : b12 > 0.10 ? "BULL" : b12 < -0.10 ? "BEAR" : "SIDEWAYS";
            trades.add(new Trade(t, signal, regime, Math.round(score * 100) / 100d, sr, br, netExcess));

            equity *= 1 + ("BUY".equals(signal) ? netStock : netBench);
            benchEquity *= 1 + netBench;
            peak = Math.max(peak, equity);
            worst = Math.max(worst, (peak - equity) / peak);
        }
        if (trades.isEmpty()) {
            return new StockReport(symbol, horizonDays, null, null, 0, empty(), empty(), empty(), Map.of(), Map.of(),
                    0, 0, null, null, null, List.of(), caveats);
        }
        double years = (double) java.time.temporal.ChronoUnit.DAYS.between(trades.get(0).date(),
                trades.get(trades.size() - 1).date().plusDays(horizonDays)) / 365.25;
        int falsePos = (int) trades.stream().filter(t -> "BUY".equals(t.signal()) && t.netExcess() < 0).count();
        int missed = (int) trades.stream().filter(t -> !"BUY".equals(t.signal()) && t.netExcess() > 0.10).count();
        return new StockReport(symbol, horizonDays, trades.get(0).date(), trades.get(trades.size() - 1).date(), trades.size(),
                stats(trades, "BUY", true), stats(trades, "SELL", false), stats(trades, "NEUTRAL", true),
                byRegime(trades, "BUY", true), byRegime(trades, "SELL", false), falsePos, missed,
                pct(Math.pow(equity, 1 / years) - 1), pct(Math.pow(benchEquity, 1 / years) - 1), pct(worst), trades, caveats);
    }

    private static SideStats stats(List<Trade> trades, String signal, boolean buySide) {
        List<Trade> side = trades.stream().filter(t -> signal.equals(t.signal())).toList();
        if (side.isEmpty()) return empty();
        long hits = side.stream().filter(t -> buySide ? t.netExcess() > 0 : t.netExcess() < 0).count();
        double avg = side.stream().mapToDouble(Trade::netExcess).average().orElse(0);
        return new SideStats(side.size(), pct((double) hits / side.size()), pct(avg));
    }

    private static Map<String, SideStats> byRegime(List<Trade> trades, String signal, boolean buySide) {
        Map<String, SideStats> out = new LinkedHashMap<>();
        for (String r : List.of("BULL", "SIDEWAYS", "BEAR")) {
            out.put(r, stats(trades.stream().filter(t -> r.equals(t.regime())).toList(), signal, buySide));
        }
        return out;
    }

    private static SideStats empty() {
        return new SideStats(0, null, null);
    }

    private static Double pct(double f) {
        return Double.isFinite(f) ? Math.round(f * 10000) / 100d : null;
    }

    public record FundPeriod(LocalDate date, int ranked, Double topQuartileForwardPct, Double medianForwardPct,
                             Double bottomQuartileForwardPct, boolean topBeatMedian) {}

    public record FundReport(int periods, Double topBeatMedianRatePct, Double avgTopMinusMedianPct,
                             Double avgTopMinusBottomPct, List<FundPeriod> detail, List<String> caveats) {}

    /**
     * At each yearly date, ranks the category's funds by 3-year Sharpe using NAVs up to that date,
     * then measures each quartile's following 1-year return. A selection rule with skill shows the
     * top quartile beating the median more often than half the time.
     */
    public static FundReport fundSelection(Map<String, DatedSeries> navs, LocalDate from, LocalDate to, double riskFreePct) {
        List<FundPeriod> periods = new ArrayList<>();
        for (LocalDate t = from; !t.plusYears(1).isAfter(to); t = t.plusYears(1)) {
            record Ranked(double sharpe, double fwd) {}
            List<Ranked> ranked = new ArrayList<>();
            for (DatedSeries nav : navs.values()) {
                DatedSeries past = nav.upTo(t);
                if (!past.covers(3) || past.lastDate().isBefore(t.minusDays(10))) continue;
                FundRiskMetrics m = FundRiskMetrics.compute(past, null, 3, riskFreePct);
                Double n0 = nav.valueOnOrBefore(t, 7), n1 = nav.valueOnOrBefore(t.plusYears(1), 7);
                if (m.sharpe() == null || n0 == null || n1 == null) continue;
                ranked.add(new Ranked(m.sharpe(), n1 / n0 - 1));
            }
            if (ranked.size() < 8) continue;
            ranked.sort(Comparator.comparingDouble(Ranked::sharpe).reversed());
            int q = ranked.size() / 4;
            double top = ranked.subList(0, q).stream().mapToDouble(Ranked::fwd).average().orElse(0);
            double bottom = ranked.subList(ranked.size() - q, ranked.size()).stream().mapToDouble(Ranked::fwd).average().orElse(0);
            List<Double> fwd = ranked.stream().map(Ranked::fwd).sorted().toList();
            double median = fwd.get(fwd.size() / 2);
            periods.add(new FundPeriod(t, ranked.size(), pct(top), pct(median), pct(bottom), top > median));
        }
        List<String> caveats = List.of(
                "Only schemes that exist today are in the universe — merged or closed funds are missing, which flatters the results (survivorship bias).",
                "Returns are NAV-based and so already net of the fund's expenses; exit loads and tax are not deducted.");
        if (periods.isEmpty()) return new FundReport(0, null, null, null, List.of(), caveats);
        double beat = periods.stream().filter(FundPeriod::topBeatMedian).count() * 100.0 / periods.size();
        double tm = periods.stream().mapToDouble(p -> p.topQuartileForwardPct() - p.medianForwardPct()).average().orElse(0);
        double tb = periods.stream().mapToDouble(p -> p.topQuartileForwardPct() - p.bottomQuartileForwardPct()).average().orElse(0);
        return new FundReport(periods.size(), Math.round(beat * 10) / 10d, Math.round(tm * 100) / 100d,
                Math.round(tb * 100) / 100d, periods, caveats);
    }
}
