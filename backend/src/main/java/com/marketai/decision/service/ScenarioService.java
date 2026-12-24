package com.marketai.decision.service;

import com.marketai.decision.forecast.ScenarioForecast;
import com.marketai.decision.forecast.ScenarioForecaster;
import com.marketai.market.quality.DailySeries;
import com.marketai.market.quality.SeriesStatus;
import com.marketai.market.service.MarketDataService;
import com.marketai.verdict.ScenarioRanges;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Scenario ranges for any instrument with a stored daily series — stocks and indices — on the
 * projection horizons. The one forecaster behind the Market Forecast and Price Projections tabs,
 * the analysis details, research and the decision report.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScenarioService implements ScenarioRanges {

    static final String SPLIT = "POSSIBLE_UNADJUSTED_SPLIT";

    /** Index code → display name, in display order. */
    public static final java.util.SequencedMap<String, String> INDICES = indices();

    private static java.util.SequencedMap<String, String> indices() {
        java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<>();
        m.put("NIFTY50", "Nifty 50");
        m.put("BANKNIFTY", "Bank Nifty");
        m.put("SENSEX", "Sensex");
        m.put("NIFTYMIDCAP", "Nifty Midcap 50");
        return java.util.Collections.unmodifiableSequencedMap(m);
    }

    private final MarketDataService marketData;

    public ScenarioForecast forecast(String symbol) {
        DailySeries ds = marketData.getDailySeries(symbol, 60);
        return forecast(ds);
    }

    static ScenarioForecast forecast(DailySeries ds) {
        ScenarioForecast refused = refusal(ds);
        return refused != null ? refused
                : ScenarioForecaster.forecast(StockDecisionService.toSeries(ds), ScenarioForecaster.PROJECTION_HORIZONS);
    }

    /**
     * A series that can't support any range: stale (the start price is out of date), or a
     * suspected unadjusted split or bonus anywhere in it (every window spanning it would carry a
     * fake jump). Too little history is left to the forecaster, which says so per horizon.
     */
    static ScenarioForecast refusal(DailySeries ds) {
        if (ds == null || ds.isEmpty()) {
            return ScenarioForecaster.refused("INSUFFICIENT_HISTORY", "No stored daily prices for this instrument yet.", null);
        }
        Double last = ds.last().getClose() == null ? null : ds.last().getClose().doubleValue();
        if (ds.status() == SeriesStatus.STALE_DATA) {
            return ScenarioForecaster.refused("STALE_DATA", String.format(
                    "Newest price is from %s, %d session(s) behind, and could not be refreshed. A range from stale data is not shown.",
                    ds.lastBarDate(), ds.sessionsBehind()), last);
        }
        if (ds.hasWarningWithin(ds.size(), SPLIT)) {
            return ScenarioForecaster.refused("DATA_QUALITY_WARNING",
                    "A price discontinuity that looks like an unadjusted split or bonus is in the history, so past returns "
                    + "across it are wrong. No range is shown until the history is corrected.", last);
        }
        return null;
    }

    @Override
    public Optional<Ranges> forSymbol(String symbol) {
        try {
            return Optional.of(ranges(forecast(symbol)));
        } catch (RuntimeException e) {
            log.debug("Scenario ranges unavailable for {}: {}", symbol, e.getMessage());
            return Optional.empty();
        }
    }

    static Ranges ranges(ScenarioForecast f) {
        return new Ranges(f.status(), f.asOf(), f.startValue(), f.method(), f.note(), f.horizons().stream()
                .map(b -> new Band(b.horizon(), b.status(), b.bear(), b.base(), b.bull(), b.bearValue(), b.baseValue(), b.bullValue(),
                        b.independentWindows(), b.lossFrequency(),
                        b.calibration() == null ? null : b.calibration().tests(),
                        b.calibration() == null ? null : b.calibration().coverage(),
                        b.calibration() == null ? null : b.calibration().verdict(), b.note(), b.method()))
                .toList());
    }
}
