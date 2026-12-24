package com.marketai.technical.service;

import com.marketai.market.entity.PriceHistory;
import com.marketai.quant.PriceIndicators;

import java.util.List;

/**
 * Standard indicator definitions, as pure functions over oldest-first data. The close-based
 * ones delegate to {@link PriceIndicators}; ATR and ADX need full bars and are defined here. Each returns null
 * (never 0 or a default) when there are too few bars for its definition. Every formula here is
 * checked against an independent implementation in {@code IndicatorReferenceTest}.
 */
public final class Indicators {

    private Indicators() {}

    /* Close-based formulas live in PriceIndicators, shared with the decision engine. */

    public static Double sma(List<Double> v, int period) { return PriceIndicators.sma(v, period); }

    public static Double smaAt(List<Double> v, int period, int barsAgo) { return PriceIndicators.smaAt(v, period, barsAgo); }

    public static List<Double> emaSeries(List<Double> v, int period) { return PriceIndicators.emaSeries(v, period); }

    public static Double ema(List<Double> v, int period) { return PriceIndicators.ema(v, period); }

    public static int emaBarsRequired(int period) { return PriceIndicators.emaBarsRequired(period); }

    public static Double rsi(List<Double> closes, int period) { return PriceIndicators.rsi(closes, period); }

    /** @return {line, signal, histogram} or null */
    public static double[] macd(List<Double> closes, int fast, int slow, int signal) { return PriceIndicators.macd(closes, fast, slow, signal); }

    /** @return {upper, middle, lower} or null */
    public static double[] bollinger(List<Double> closes, int period, double k) { return PriceIndicators.bollinger(closes, period, k); }

    /** True range of bar i: max(high − low, |high − prev close|, |low − prev close|). */
    static double trueRange(List<PriceHistory> bars, int i) {
        double h = bars.get(i).getHigh().doubleValue(), l = bars.get(i).getLow().doubleValue();
        double pc = bars.get(i - 1).getClose().doubleValue();
        return Math.max(h - l, Math.max(Math.abs(h - pc), Math.abs(l - pc)));
    }

    /**
     * Wilder ATR through the latest bar: the first value is the mean of the first n true ranges,
     * then atr = (atr·(n−1) + tr)/n. In price units, not a percentage. Needs n+1 bars.
     */
    public static Double atr(List<PriceHistory> bars, int period) {
        if (period <= 0 || bars.size() < period + 1) return null;
        double atr = 0;
        for (int i = 1; i < bars.size(); i++) {
            double tr = trueRange(bars, i);
            atr = i <= period ? atr + tr / period : (atr * (period - 1) + tr) / period;
        }
        return atr;
    }

    /**
     * Wilder ADX(n) with +DI/−DI. +DM = up-move when it exceeds the down-move and is positive
     * (−DM likewise); TR, +DM and −DM are Wilder-smoothed (first value = sum of n, then
     * S − S/n + x); DX = 100·|+DI − −DI|/(+DI + −DI); ADX = the Wilder average of DX, seeded
     * with the mean of the first n DX values. Needs 2n + 1 bars.
     * @return {adx, plusDi, minusDi} or null
     */
    public static double[] adx(List<PriceHistory> bars, int period) {
        if (period <= 0 || bars.size() < 2 * period + 1) return null;
        double tr = 0, pdm = 0, mdm = 0, adx = 0, pdi = 0, mdi = 0;
        int dxCount = 0;
        for (int i = 1; i < bars.size(); i++) {
            double up = bars.get(i).getHigh().doubleValue() - bars.get(i - 1).getHigh().doubleValue();
            double down = bars.get(i - 1).getLow().doubleValue() - bars.get(i).getLow().doubleValue();
            double p = up > down && up > 0 ? up : 0;
            double m = down > up && down > 0 ? down : 0;
            double t = trueRange(bars, i);
            if (i <= period) {
                tr += t; pdm += p; mdm += m;
                if (i < period) continue;
            } else {
                tr = tr - tr / period + t;
                pdm = pdm - pdm / period + p;
                mdm = mdm - mdm / period + m;
            }
            pdi = tr > 0 ? 100 * pdm / tr : 0;
            mdi = tr > 0 ? 100 * mdm / tr : 0;
            double dx = pdi + mdi > 0 ? 100 * Math.abs(pdi - mdi) / (pdi + mdi) : 0;
            dxCount++;
            if (dxCount <= period) {
                adx += dx / period;
            } else {
                adx = (adx * (period - 1) + dx) / period;
            }
        }
        return dxCount >= period ? new double[]{adx, pdi, mdi} : null;
    }

    public static List<Double> logReturns(List<Double> closes, int window) { return PriceIndicators.logReturns(closes, window); }

    public static Double stdev(List<Double> v) { return PriceIndicators.stdev(v); }
}
