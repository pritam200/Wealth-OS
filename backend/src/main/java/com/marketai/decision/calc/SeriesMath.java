package com.marketai.decision.calc;

import com.marketai.quant.PriceIndicators;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateless numeric helpers. Every function returns null rather than a number when its input is
 * too thin to support one — callers must treat null as "unknown", never as zero.
 */
public final class SeriesMath {

    public static final double TRADING_DAYS = 252d;
    /** Consecutive points further apart than this are not a daily return (a data hole). */
    public static final int MAX_DAILY_GAP_DAYS = 7;

    private SeriesMath() {}

    /* Indicator formulas live in {@link PriceIndicators}, the one reference-tested library; these are null-safe views of it. */

    public static Double sma(List<Double> v, int n) {
        return v == null ? null : PriceIndicators.sma(v, n);
    }

    /** Wilder RSI over {@code n} periods, on the whole series. */
    public static Double rsi(List<Double> v, int n) {
        return v == null ? null : PriceIndicators.rsi(v, n);
    }

    /** MACD(12,26,9) histogram at the last point, as a % of price so it is comparable across stocks. */
    public static Double macdHistogramPct(List<Double> v) {
        if (v == null || v.size() < 35) return null;
        double[] m = PriceIndicators.macd(v, 12, 26, 9);
        return m == null ? null : m[2] / v.get(v.size() - 1) * 100;
    }

    public static Double mean(List<Double> v) {
        if (v == null || v.isEmpty()) return null;
        double s = 0;
        for (double x : v) s += x;
        return s / v.size();
    }

    public static Double sampleStdDev(List<Double> v) {
        if (v == null || v.size() < 2) return null;
        double m = mean(v);
        double ss = 0;
        for (double x : v) ss += (x - m) * (x - m);
        return Math.sqrt(ss / (v.size() - 1));
    }

    /** Annualised volatility of daily simple returns, as a fraction. Needs 30 returns. */
    public static Double annualisedVol(List<Double> dailyReturns) {
        if (dailyReturns == null || dailyReturns.size() < 30) return null;
        return sampleStdDev(dailyReturns) * Math.sqrt(TRADING_DAYS);
    }

    /** Annualised downside deviation below a daily target, as a fraction (Sortino's denominator). */
    public static Double downsideDeviation(List<Double> dailyReturns, double dailyTarget) {
        if (dailyReturns == null || dailyReturns.size() < 30) return null;
        double ss = 0;
        for (double r : dailyReturns) if (r < dailyTarget) ss += (r - dailyTarget) * (r - dailyTarget);
        if (ss == 0) return null;
        return Math.sqrt(ss / dailyReturns.size()) * Math.sqrt(TRADING_DAYS);
    }

    /** Largest peak-to-trough fall, as a positive fraction. */
    public static Double maxDrawdown(List<Double> v) {
        if (v == null || v.size() < 2) return null;
        double peak = v.get(0), worst = 0;
        for (double x : v) {
            if (x > peak) peak = x;
            else worst = Math.max(worst, (peak - x) / peak);
        }
        return worst;
    }

    /** Compound annual growth between two values {@code days} apart, as a fraction. */
    public static Double cagr(double start, double end, long days) {
        if (start <= 0 || end <= 0 || days < 360) return null;
        return Math.pow(end / start, 365.25 / days) - 1;
    }

    /** Daily simple returns of a series, skipping pairs further apart than a normal market gap. */
    public static List<Double> dailyReturns(DatedSeries s) {
        List<Double> out = new ArrayList<>();
        for (int i = 1; i < s.size(); i++) {
            long gap = ChronoUnit.DAYS.between(s.dates().get(i - 1), s.dates().get(i));
            if (gap <= 0 || gap > MAX_DAILY_GAP_DAYS) continue;
            out.add(s.values().get(i) / s.values().get(i - 1) - 1);
        }
        return out;
    }

    public static Double covariance(List<Double> a, List<Double> b) {
        if (a == null || b == null || a.size() != b.size() || a.size() < 2) return null;
        double ma = mean(a), mb = mean(b), s = 0;
        for (int i = 0; i < a.size(); i++) s += (a.get(i) - ma) * (b.get(i) - mb);
        return s / (a.size() - 1);
    }

    public static Double correlation(List<Double> a, List<Double> b) {
        Double cov = covariance(a, b);
        Double sa = sampleStdDev(a), sb = sampleStdDev(b);
        if (cov == null || sa == null || sb == null || sa == 0 || sb == 0) return null;
        return cov / (sa * sb);
    }

    /**
     * Up- or down-market capture from monthly returns built out of aligned daily returns.
     * Ratio of the fund's geometric mean return to the benchmark's, over months where the
     * benchmark rose (up) or fell (down). Null when fewer than {@code minMonths} such months.
     */
    public static Double capture(DatedSeries.AlignedReturns r, boolean up, int minMonths) {
        Map<YearMonth, double[]> months = new LinkedHashMap<>();
        for (int i = 0; i < r.size(); i++) {
            double[] m = months.computeIfAbsent(YearMonth.from(r.dates().get(i)), k -> new double[]{1, 1});
            m[0] *= 1 + r.a().get(i);
            m[1] *= 1 + r.b().get(i);
        }
        double fp = 1, bp = 1;
        int n = 0;
        for (double[] m : months.values()) {
            double br = m[1] - 1;
            if (up ? br > 0 : br < 0) {
                fp *= m[0];
                bp *= m[1];
                n++;
            }
        }
        if (n < minMonths) return null;
        double fg = Math.pow(fp, 1d / n) - 1;
        double bg = Math.pow(bp, 1d / n) - 1;
        if (bg == 0) return null;
        return fg / bg * 100;
    }

    public static Double returnOver(DatedSeries s, LocalDate asOf, int days) {
        Double end = s.valueOnOrBefore(asOf, 10);
        Double start = s.valueOnOrBefore(asOf.minusDays(days), 10);
        if (end == null || start == null) return null;
        return end / start - 1;
    }
}
