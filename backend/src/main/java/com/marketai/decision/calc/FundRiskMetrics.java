package com.marketai.decision.calc;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Risk and return of a NAV (or price) series over ONE fixed trailing window, with every ratio
 * computed on that same window. Mixing a 3-year return with volatility from a 10-year history
 * (what the old Sharpe did) gives a number that describes no real period.
 *
 * <p>Fractions throughout (0.12 = 12%). Capture ratios are percentages (100 = moved with the
 * benchmark). Any field the window cannot support is null.
 */
public record FundRiskMetrics(
        int windowYears,
        LocalDate from,
        LocalDate to,
        int observations,
        Double cagr,
        Double volatility,
        Double sharpe,
        Double sortino,
        Double maxDrawdown,
        Double benchmarkCagr,
        Double beta,
        Double alpha,
        Double upCapture,
        Double downCapture,
        Double trackingError,
        Double trackingDifference,
        Double correlation,
        int benchmarkObservations) {

    private static final int MAX_BASE_GAP_DAYS = 15;

    /**
     * @param fund        the fund's NAV series, already cut at the as-of date
     * @param benchmark   the comparison index or null; only dates common to both are used for relative figures
     * @param years       window length; null metrics when the fund's history does not reach back that far
     * @param riskFreePct annual risk-free rate, % (an assumption — reported with the result)
     */
    public static FundRiskMetrics compute(DatedSeries fund, DatedSeries benchmark, int years, double riskFreePct) {
        if (fund == null || fund.isEmpty() || !fund.covers(years)) {
            return new FundRiskMetrics(years, null, null, 0, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, 0);
        }
        LocalDate to = fund.lastDate();
        LocalDate start = to.minusYears(years);
        Double base = fund.valueOnOrBefore(start, MAX_BASE_GAP_DAYS);
        LocalDate baseDate = fund.dateOnOrBefore(start);
        DatedSeries win = fund.since(baseDate != null ? baseDate : start);
        long days = ChronoUnit.DAYS.between(win.firstDate(), to);

        Double cagr = base == null ? null : SeriesMath.cagr(base, fund.last(), ChronoUnit.DAYS.between(start, to));
        List<Double> rets = SeriesMath.dailyReturns(win);
        Double vol = SeriesMath.annualisedVol(rets);
        double rf = riskFreePct / 100d;
        double dailyRf = Math.pow(1 + rf, 1 / SeriesMath.TRADING_DAYS) - 1;
        Double dd = SeriesMath.downsideDeviation(rets, dailyRf);
        Double sharpe = cagr != null && vol != null && vol > 0 ? (cagr - rf) / vol : null;
        Double sortino = cagr != null && dd != null && dd > 0 ? (cagr - rf) / dd : null;
        Double mdd = SeriesMath.maxDrawdown(win.values());

        Double bCagr = null, beta = null, alpha = null, upC = null, downC = null, te = null, td = null, corr = null;
        int bObs = 0;
        if (benchmark != null && !benchmark.isEmpty() && days > 0) {
            DatedSeries bWin = benchmark.upTo(to).since(win.firstDate());
            Double bBase = benchmark.valueOnOrBefore(start, MAX_BASE_GAP_DAYS);
            Double bEnd = benchmark.valueOnOrBefore(to, MAX_BASE_GAP_DAYS);
            if (bBase != null && bEnd != null) bCagr = SeriesMath.cagr(bBase, bEnd, ChronoUnit.DAYS.between(start, to));
            DatedSeries.AlignedReturns ar = win.alignWith(bWin);
            bObs = ar.size();
            if (ar.size() >= 120) {
                Double cov = SeriesMath.covariance(ar.a(), ar.b());
                Double sb = SeriesMath.sampleStdDev(ar.b());
                if (cov != null && sb != null && sb > 0) beta = cov / (sb * sb);
                if (beta != null && cagr != null && bCagr != null) alpha = (cagr - rf) - beta * (bCagr - rf);
                List<Double> diff = new ArrayList<>(ar.size());
                for (int i = 0; i < ar.size(); i++) diff.add(ar.a().get(i) - ar.b().get(i));
                Double sdDiff = SeriesMath.sampleStdDev(diff);
                te = sdDiff == null ? null : sdDiff * Math.sqrt(SeriesMath.TRADING_DAYS);
                corr = SeriesMath.correlation(ar.a(), ar.b());
                int minMonths = Math.max(4, years * 3);
                upC = SeriesMath.capture(ar, true, minMonths);
                downC = SeriesMath.capture(ar, false, Math.max(3, years * 2));
            }
            if (cagr != null && bCagr != null) td = cagr - bCagr;
        }
        return new FundRiskMetrics(years, start, to, win.size(), cagr, vol, sharpe, sortino, mdd,
                bCagr, beta, alpha, upC, downC, te, td, corr, bObs);
    }

    public boolean available() {
        return cagr != null;
    }
}
