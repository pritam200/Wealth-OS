package com.marketai.decision.forecast;

import java.util.List;

/**
 * Bear / base / bull ranges per horizon from the instrument's own history, with how well the
 * same method would have done in the past. Not a price target.
 *
 * @param status AVAILABLE when at least one horizon has a band; INSUFFICIENT_HISTORY when none
 *               does; STALE_DATA or DATA_QUALITY_WARNING when the price series can't be used
 * @param note   why no range is shown, when the series was refused; null otherwise
 */
public record ScenarioForecast(String status, String method, String asOf, Double startValue,
                               List<Band> horizons, List<String> assumptions, List<String> limitations, String note) {

    /**
     * @param windows            overlapping historical windows of this length
     * @param independentWindows non-overlapping windows — the real sample size
     * @param bear               10th-percentile return over the horizon (fraction)
     * @param base               median return
     * @param bull               90th-percentile return
     * @param lossFrequency      share of historical windows that lost money; null unless there are
     *                           at least {@link ScenarioForecaster#MIN_INDEPENDENT_FOR_FREQUENCY} independent windows
     *                           (empirical bands only)
     * @param windows            for a volatility band, the daily returns its σ was measured on
     * @param method             VOLATILITY (horizons up to 6 months) or EMPIRICAL (12 months and beyond)
     */
    public record Band(String horizon, int days, String status, int windows, int independentWindows,
                       Double bear, Double base, Double bull, Double bearValue, Double baseValue, Double bullValue,
                       Double lossFrequency, Calibration calibration, String note, String method) {}

    /**
     * Walk-forward check: at past dates, build the band from data before that date only, then
     * see whether the realised return landed inside it. A well-calibrated 10–90 band holds about
     * 80% of outcomes.
     *
     * @param coverage       share of realised outcomes inside the 10–90 band
     * @param medianAbsError median |realised − base| (fraction)
     */
    public record Calibration(int tests, Double coverage, Double medianAbsError, String verdict) {}
}
