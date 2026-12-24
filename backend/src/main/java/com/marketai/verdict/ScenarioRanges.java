package com.marketai.verdict;

import java.util.List;
import java.util.Optional;

/**
 * The scenario ranges the app shows for an instrument (empirical bear/base/bull per horizon),
 * as research reads them. Implemented by the decision engine's scenario service.
 */
public interface ScenarioRanges {

    /** Empty only when the lookup itself failed; a refused series comes back with its status and note. */
    Optional<Ranges> forSymbol(String symbol);

    /**
     * @param status AVAILABLE, INSUFFICIENT_HISTORY, STALE_DATA or DATA_QUALITY_WARNING
     * @param note   why no range is shown, when refused
     */
    record Ranges(String status, String asOf, Double startValue, String method, String note, List<Band> bands) {}

    /**
     * Returns are fractions (0.05 = 5%); values are prices. Coverage is the share of past
     * walk-forward tests in which the 10–90 band held; null when too few tests.
     */
    record Band(String horizon, String status, Double bear, Double base, Double bull,
                Double bearValue, Double baseValue, Double bullValue, int independentWindows,
                Double lossFrequency, Integer calibrationTests, Double coverage, String calibrationVerdict, String note,
                String method) {

        public boolean volatility() {
            return "VOLATILITY".equals(method);
        }
    }
}
