package com.marketai.technical.service;

import com.marketai.technical.dto.TechnicalAnalysisDto;

import java.util.Locale;

/**
 * "Nifty below X" trigger for a staged deployment: the lower edge of the one-σ range over
 * {@code sessions} from the last close, P·exp(−σ·√h), using realised close-to-close volatility.
 */
public final class PullbackTrigger {

    private PullbackTrigger() {}

    /** Null when volatility or price is unavailable or the data is stale. */
    public static String of(TechnicalAnalysisDto ta, int sessions) {
        if (ta == null || ta.getPrice() == null || ta.getDailyVolatilityPct() == null || Boolean.TRUE.equals(ta.getStale())) return null;
        double price = ta.getPrice().doubleValue();
        double hs = ta.getDailyVolatilityPct().doubleValue() / 100 * Math.sqrt(sessions);
        double level = price * Math.exp(-hs);
        return String.format(Locale.ROOT, "Nifty 50 closes below %.0f — a one-σ %d-session pullback (%.1f%%) from the %s close of %.0f",
                level, sessions, (1 - level / price) * 100, ta.getLastBarDate(), price);
    }
}
