package com.marketai.decision.calc;

import java.time.LocalDate;
import java.util.List;

/**
 * Price-derived readings for a stock at the last bar of {@code closes}. Computed only from data
 * on or before that bar. Percentages are fractions (0.05 = 5%).
 */
public record Technicals(
        int bars,
        LocalDate asOf,
        double close,
        Double sma20, Double sma50, Double sma100, Double sma200,
        /** Change in the 200-DMA over the last 20 sessions — the long-term trend's direction. */
        Double sma200Slope,
        Double rsi14,
        Double macdHistPct,
        Double return3M, Double return6M, Double return12M,
        /** 12-month return minus the benchmark's over the same dates. */
        Double relativeStrength12M,
        Double high52, Double low52,
        Double volatility1Y,
        Double maxDrawdown3Y,
        /** Last 20 sessions' average volume over the prior 50 sessions'. */
        Double volumeRatio,
        boolean breakout) {

    public static Technicals compute(DatedSeries closes, List<Double> volumes, DatedSeries benchmark) {
        List<Double> v = closes.values();
        int n = v.size();
        LocalDate asOf = closes.lastDate();
        double close = closes.last();

        Double sma200 = SeriesMath.sma(v, 200);
        Double sma200Prev = n >= 220 ? SeriesMath.sma(v.subList(0, n - 20), 200) : null;
        Double slope = sma200 != null && sma200Prev != null ? sma200 / sma200Prev - 1 : null;

        Double r3 = SeriesMath.returnOver(closes, asOf, 91);
        Double r6 = SeriesMath.returnOver(closes, asOf, 182);
        Double r12 = SeriesMath.returnOver(closes, asOf, 365);
        Double rs = null;
        if (r12 != null && benchmark != null && !benchmark.isEmpty()) {
            Double b12 = SeriesMath.returnOver(benchmark.upTo(asOf), asOf, 365);
            if (b12 != null) rs = r12 - b12;
        }

        List<Double> last252 = v.subList(Math.max(0, n - 252), n);
        Double hi = n >= 200 ? last252.stream().mapToDouble(Double::doubleValue).max().orElse(close) : null;
        Double lo = n >= 200 ? last252.stream().mapToDouble(Double::doubleValue).min().orElse(close) : null;

        DatedSeries oneYear = closes.since(asOf.minusYears(1));
        Double vol = SeriesMath.annualisedVol(SeriesMath.dailyReturns(oneYear));
        Double mdd3 = closes.covers(3) ? SeriesMath.maxDrawdown(closes.since(asOf.minusYears(3)).values()) : null;

        Double volRatio = null;
        boolean breakout = false;
        if (volumes != null && volumes.size() == n && n >= 70) {
            double recent = avg(volumes.subList(n - 20, n));
            double prior = avg(volumes.subList(n - 70, n - 20));
            if (prior > 0) volRatio = recent / prior;
            double priorHigh = v.subList(Math.max(0, n - 257), n - 5).stream().mapToDouble(Double::doubleValue).max().orElse(Double.MAX_VALUE);
            breakout = close > priorHigh && volRatio != null && volRatio >= 1.5;
        }

        return new Technicals(n, asOf, close,
                SeriesMath.sma(v, 20), SeriesMath.sma(v, 50), SeriesMath.sma(v, 100), sma200, slope,
                SeriesMath.rsi(v, 14), SeriesMath.macdHistogramPct(v),
                r3, r6, r12, rs, hi, lo, vol, mdd3, volRatio, breakout);
    }

    private static double avg(List<Double> xs) {
        double s = 0;
        int c = 0;
        for (Double x : xs) if (x != null) { s += x; c++; }
        return c == 0 ? 0 : s / c;
    }
}
