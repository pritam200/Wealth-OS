package com.marketai.decision.forecast;

import com.marketai.decision.calc.DatedSeries;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Scenario ranges per horizon, by the method that has held up best for that length:
 *
 * <ul>
 *   <li><b>Up to 6 months — volatility band.</b> Realised volatility of the last
 *   {@value #VOL_WINDOW} daily log returns, scaled by √sessions, zero drift, log-normal; bear,
 *   base and bull are its 10th, 50th and 90th percentiles. Short-horizon outcomes are dominated by
 *   the current volatility regime, which a long-history distribution averages away.</li>
 *   <li><b>12 months and beyond — empirical distribution.</b> Every past window of that length
 *   gives one realised return; the 10th, 50th and 90th percentiles are the cases. No model is
 *   fitted. A horizon is reported only when the history holds at least {@value #MIN_INDEPENDENT}
 *   non-overlapping windows; the independent count is shown beside every band.</li>
 * </ul>
 *
 * <p>Each band is checked walk-forward with its own method: at monthly origins the band is rebuilt
 * from data before the origin only, and the realised return after it is compared with the band.
 */
public final class ScenarioForecaster {

    public static final int MIN_INDEPENDENT = 3;
    public static final int MIN_INDEPENDENT_FOR_FREQUENCY = 5;
    static final int MIN_CALIBRATION_TESTS = 12;
    static final int STEP = 5;

    public record Horizon(String label, int days) {}

    public static final List<Horizon> STOCK_HORIZONS = List.of(new Horizon("3 months", 91), new Horizon("6 months", 182),
            new Horizon("12 months", 365), new Horizon("3 years", 1095), new Horizon("5 years", 1826));
    public static final List<Horizon> FUND_HORIZONS = List.of(new Horizon("1 year", 365), new Horizon("3 years", 1095),
            new Horizon("5 years", 1826));
    /** Market Forecast, Price Projections and the analysis details: nearer horizons first. */
    public static final List<Horizon> PROJECTION_HORIZONS = List.of(new Horizon("1 month", 30), new Horizon("3 months", 91),
            new Horizon("6 months", 182), new Horizon("12 months", 365), new Horizon("3 years", 1095));

    /** Horizons up to this many calendar days use the volatility band; longer ones the empirical distribution. */
    public static final int VOLATILITY_MAX_DAYS = 182;
    public static final int VOL_WINDOW = 120;
    static final double TRADING_DAYS_PER_YEAR = 252;
    static final double Z10 = com.marketai.quant.Stats.normInv(0.10);
    static final double Z90 = com.marketai.quant.Stats.normInv(0.90);

    public static final String METHOD_VOLATILITY = "VOLATILITY";
    public static final String METHOD_EMPIRICAL = "EMPIRICAL";

    public static final String METHOD = "Up to 6 months: volatility band — σ of the last 120 daily log returns, scaled by √sessions, "
            + "zero drift, log-normal; bear / base / bull = its 10th / 50th / 90th percentiles. "
            + "12 months and beyond: the empirical distribution of this instrument's own returns over every past window of the same "
            + "length (sampled every 5 sessions); bear / base / bull = 10th percentile / median / 90th percentile. "
            + "Calibration rebuilds each band with its own method at monthly past dates from earlier data only and counts how often "
            + "the realised return fell inside it.";

    private ScenarioForecaster() {}

    private static final List<String> ASSUMPTIONS = List.of(
            "Up to 6 months: volatility stays near its level over the last 120 sessions, returns have no drift and are roughly log-normal.",
            "12 months and beyond: the future distribution of returns resembles the past distribution for this instrument.",
            "Returns are price (or NAV) returns; dividends paid out are not included for stocks.",
            "No valuation, earnings or macro forecast is made.");
    private static final List<String> LIMITATIONS = List.of(
            "Past ranges do not bound future outcomes — a crisis outside the history is not represented.",
            "A volatility band is narrower than reality when volatility is about to jump; its calibration shows how often that happened.",
            "Overlapping windows are not independent; the independent-window count is the real sample size.",
            "Not a price target. Use the range to size risk, not to time entries.");

    /** No range at all, and why — the series exists but can't be trusted for one. */
    public static ScenarioForecast refused(String status, String note, Double lastValue) {
        return new ScenarioForecast(status, METHOD, null, lastValue, List.of(), ASSUMPTIONS, LIMITATIONS, note);
    }

    public static ScenarioForecast forecast(DatedSeries s, List<Horizon> horizons) {
        List<String> assumptions = ASSUMPTIONS;
        List<String> limitations = LIMITATIONS;
        if (s == null || s.size() < 60) {
            return new ScenarioForecast("INSUFFICIENT_HISTORY", METHOD, null, s == null ? null : s.last(), List.of(), assumptions, limitations,
                    "Fewer than 60 daily prices — too little history for any range.");
        }
        double start = s.last();
        List<ScenarioForecast.Band> out = new ArrayList<>();
        boolean any = false;
        for (Horizon h : horizons) {
            ScenarioForecast.Band b = band(s, h, start);
            if ("AVAILABLE".equals(b.status())) any = true;
            out.add(b);
        }
        return new ScenarioForecast(any ? "AVAILABLE" : "INSUFFICIENT_HISTORY", METHOD, s.lastDate().toString(), start, out,
                assumptions, limitations, null);
    }

    static ScenarioForecast.Band band(DatedSeries s, Horizon h, double start) {
        return h.days() <= VOLATILITY_MAX_DAYS ? volatilityBand(s, h, start) : empiricalBand(s, h, start);
    }

    static int sessions(int days) {
        return (int) Math.round(days * TRADING_DAYS_PER_YEAR / 365.25);
    }

    /** σ of the {@value #VOL_WINDOW} daily log returns ending at index {@code end} (inclusive); null without enough. */
    static Double dailySigma(List<Double> v, int end) {
        if (end < VOL_WINDOW) return null;
        return com.marketai.quant.PriceIndicators.stdev(
                com.marketai.quant.PriceIndicators.logReturns(v.subList(end - VOL_WINDOW, end + 1), VOL_WINDOW));
    }

    static ScenarioForecast.Band volatilityBand(DatedSeries s, Horizon h, double start) {
        long spanDays = s.lastDate().toEpochDay() - s.firstDate().toEpochDay();
        int independent = (int) (spanDays / h.days());
        Double sigma = dailySigma(s.values(), s.size() - 1);
        if (sigma == null) {
            return new ScenarioForecast.Band(h.label(), h.days(), "INSUFFICIENT_HISTORY", 0, independent,
                    null, null, null, null, null, null, null, null,
                    "Needs " + (VOL_WINDOW + 1) + " daily prices to measure volatility; the history holds " + s.size() + ".",
                    METHOD_VOLATILITY);
        }
        double hs = sigma * Math.sqrt(sessions(h.days()));
        double bear = Math.exp(hs * Z10) - 1, bull = Math.exp(hs * Z90) - 1;
        return new ScenarioForecast.Band(h.label(), h.days(), "AVAILABLE", VOL_WINDOW, independent,
                round(bear, 4), 0.0, round(bull, 4),
                round(start * (1 + bear), 2), round(start, 2), round(start * (1 + bull), 2),
                null, calibrateVolatility(s, h.days()),
                String.format(Locale.ROOT, "Daily volatility %.2f%% (%.1f%% a year) over the last %d sessions.",
                        sigma * 100, sigma * Math.sqrt(TRADING_DAYS_PER_YEAR) * 100, VOL_WINDOW),
                METHOD_VOLATILITY);
    }

    static ScenarioForecast.Band empiricalBand(DatedSeries s, Horizon h, double start) {
        List<Double> r = windowReturns(s, h.days(), s.lastDate());
        long spanDays = s.lastDate().toEpochDay() - s.firstDate().toEpochDay();
        int independent = (int) (spanDays / h.days());
        if (independent < MIN_INDEPENDENT || r.size() < 20) {
            return new ScenarioForecast.Band(h.label(), h.days(), "INSUFFICIENT_HISTORY", r.size(), independent,
                    null, null, null, null, null, null, null, null,
                    String.format(Locale.ROOT, "Needs at least %d non-overlapping %s windows; the history holds %d.", MIN_INDEPENDENT, h.label(), independent),
                    METHOD_EMPIRICAL);
        }
        List<Double> sorted = new ArrayList<>(r);
        Collections.sort(sorted);
        double p10 = percentile(sorted, 0.10), p50 = percentile(sorted, 0.50), p90 = percentile(sorted, 0.90);
        Double lossFreq = independent >= MIN_INDEPENDENT_FOR_FREQUENCY
                ? round(sorted.stream().filter(x -> x < 0).count() / (double) sorted.size(), 3) : null;
        ScenarioForecast.Calibration cal = calibrate(s, h.days());
        String note = independent < 10
                ? String.format(Locale.ROOT, "Only %d independent %s periods — treat the range as indicative.", independent, h.label())
                : null;
        return new ScenarioForecast.Band(h.label(), h.days(), "AVAILABLE", r.size(), independent,
                round(p10, 4), round(p50, 4), round(p90, 4),
                round(start * (1 + p10), 2), round(start * (1 + p50), 2), round(start * (1 + p90), 2),
                lossFreq, cal, note, METHOD_EMPIRICAL);
    }

    /** Returns of every window of {@code days} calendar days that ends on or before {@code until}. */
    static List<Double> windowReturns(DatedSeries s, int days, LocalDate until) {
        List<LocalDate> d = s.dates();
        List<Double> v = s.values();
        List<Double> out = new ArrayList<>();
        int j = 0;
        for (int i = 0; i < d.size(); i += STEP) {
            LocalDate end = d.get(i).plusDays(days);
            if (end.isAfter(until)) break;
            if (j < i) j = i;
            while (j < d.size() - 1 && d.get(j + 1).compareTo(end) <= 0) j++;
            // The end point must be within a week of the target date, or the window is not that length.
            if (end.toEpochDay() - d.get(j).toEpochDay() > 7) continue;
            if (v.get(i) > 0) out.add(v.get(j) / v.get(i) - 1);
        }
        return out;
    }

    /** Walk-forward check of the volatility band: σ from the 120 returns before each monthly origin only. */
    static ScenarioForecast.Calibration calibrateVolatility(DatedSeries s, int days) {
        List<LocalDate> d = s.dates();
        List<Double> v = s.values();
        double hs1 = Math.sqrt(sessions(days));
        int hits = 0, tests = 0;
        List<Double> errs = new ArrayList<>();
        LocalDate lastOrigin = null;
        for (int i = VOL_WINDOW; i < d.size(); i++) {
            LocalDate origin = d.get(i);
            if (lastOrigin != null && origin.isBefore(lastOrigin.plusDays(30))) continue;
            LocalDate target = origin.plusDays(days);
            if (target.isAfter(s.lastDate())) break;
            Double sigma = dailySigma(v, i);
            Double realisedEnd = s.valueOnOrBefore(target, 7);
            if (sigma == null || realisedEnd == null || v.get(i) <= 0) continue;
            lastOrigin = origin;
            double realised = realisedEnd / v.get(i) - 1;
            double lo = Math.exp(sigma * hs1 * Z10) - 1, hi = Math.exp(sigma * hs1 * Z90) - 1;
            if (realised >= lo && realised <= hi) hits++;
            errs.add(Math.abs(realised));
            tests++;
        }
        return verdict(hits, tests, errs);
    }

    static ScenarioForecast.Calibration calibrate(DatedSeries s, int days) {
        List<LocalDate> d = s.dates();
        List<Double> v = s.values();
        int hits = 0, tests = 0;
        List<Double> errs = new ArrayList<>();
        LocalDate lastOrigin = null;
        for (int i = 0; i < d.size(); i++) {
            LocalDate origin = d.get(i);
            if (lastOrigin != null && origin.isBefore(lastOrigin.plusDays(30))) continue;
            LocalDate target = origin.plusDays(days);
            if (target.isAfter(s.lastDate())) break;
            if (origin.toEpochDay() - s.firstDate().toEpochDay() < (long) days * MIN_INDEPENDENT) continue;
            List<Double> past = windowReturns(s, days, origin);
            if (past.size() < 20) continue;
            lastOrigin = origin;
            Collections.sort(past);
            Double realisedEnd = s.valueOnOrBefore(target, 7);
            if (realisedEnd == null || v.get(i) <= 0) continue;
            double realised = realisedEnd / v.get(i) - 1;
            double lo = percentile(past, 0.10), hi = percentile(past, 0.90);
            if (realised >= lo && realised <= hi) hits++;
            errs.add(Math.abs(realised - percentile(past, 0.50)));
            tests++;
        }
        return verdict(hits, tests, errs);
    }

    private static ScenarioForecast.Calibration verdict(int hits, int tests, List<Double> errs) {
        if (tests < MIN_CALIBRATION_TESTS) {
            return new ScenarioForecast.Calibration(tests, null, null,
                    "Not enough out-of-sample tests (" + tests + ") to judge calibration.");
        }
        Collections.sort(errs);
        double coverage = hits / (double) tests;
        String verdict = coverage >= 0.70 && coverage <= 0.90 ? "Well calibrated — the 10–90 band held about as often as it should (≈80%)."
                : coverage < 0.70 ? "Too narrow in the past — outcomes fell outside the band more often than 20% of the time. Expect wider swings."
                : "Too wide in the past — the band was conservative.";
        return new ScenarioForecast.Calibration(tests, round(coverage, 3), round(percentile(errs, 0.5), 4),
                verdict + " Tests overlap in time, so they are not fully independent.");
    }

    static double percentile(List<Double> sorted, double p) {
        if (sorted.isEmpty()) return Double.NaN;
        double idx = p * (sorted.size() - 1);
        int lo = (int) Math.floor(idx), hi = (int) Math.ceil(idx);
        return sorted.get(lo) + (sorted.get(hi) - sorted.get(lo)) * (idx - lo);
    }

    private static double round(double v, int dp) {
        double f = Math.pow(10, dp);
        return Math.round(v * f) / f;
    }
}
