package com.marketai.decision.market;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.SeriesMath;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The state of the broad market, from the Nifty 50 daily series (and India VIX when available).
 * Context only: it is shown with every decision and shapes entry advice (stagger buying in a
 * correction), but it never changes a score or a label — timing the market from one index is
 * not evidence about a company or a fund.
 *
 * @param regime UPTREND, SIDEWAYS, DOWNTREND, CORRECTION (10–20% off the high) or BEAR_MARKET (≥20% off)
 */
public record MarketContext(String index, Double level, String asOf, Double sma200, Boolean aboveSma200,
                            Double return1M, Double return3M, Double return12M, Double drawdownFromHigh,
                            Double volatility1Y, Double vix, String vixAsOf, String regime, String interpretation,
                            List<String> unavailable, String source, String sourceUrl) {

    public static final List<String> NOT_CONNECTED = List.of(
            "FII/DII flows (NSE publishes daily provisional figures; no licensed feed is connected)",
            "RBI policy repo rate and CPI inflation (RBI/MoSPI releases are not ingested)",
            "Market breadth (advance/decline counts are not ingested)");

    public static MarketContext compute(DatedSeries nifty, Double vix, String vixAsOf) {
        List<String> gaps = new ArrayList<>(NOT_CONNECTED);
        if (nifty == null || nifty.size() < 200) {
            gaps.add(0, "Nifty 50 history (fewer than 200 sessions available)");
            return new MarketContext("Nifty 50", nifty == null ? null : nifty.last(),
                    nifty == null || nifty.lastDate() == null ? null : nifty.lastDate().toString(),
                    null, null, null, null, null, null, null, vix, vixAsOf, "UNKNOWN",
                    "Market regime cannot be assessed without 200 sessions of index history.", gaps,
                    "Yahoo Finance ^NSEI daily closes", "https://finance.yahoo.com/quote/%5ENSEI/history");
        }
        List<Double> v = nifty.values();
        double close = nifty.last();
        Double sma200 = SeriesMath.sma(v, 200);
        Double r1 = SeriesMath.returnOver(nifty, nifty.lastDate(), 30);
        Double r3 = SeriesMath.returnOver(nifty, nifty.lastDate(), 91);
        Double r12 = SeriesMath.returnOver(nifty, nifty.lastDate(), 365);
        List<Double> last252 = v.subList(Math.max(0, v.size() - 252), v.size());
        double high = last252.stream().mapToDouble(Double::doubleValue).max().orElse(close);
        double dd = high > 0 ? 1 - close / high : 0;
        Double vol = SeriesMath.annualisedVol(SeriesMath.dailyReturns(nifty.since(nifty.lastDate().minusDays(365))));
        boolean above = sma200 != null && close > sma200;

        String regime;
        if (dd >= 0.20) regime = "BEAR_MARKET";
        else if (dd >= 0.10) regime = "CORRECTION";
        else if (above && r12 != null && r12 > 0) regime = "UPTREND";
        else if (!above) regime = "DOWNTREND";
        else regime = "SIDEWAYS";

        String interp = switch (regime) {
            case "BEAR_MARKET" -> String.format(Locale.ROOT, "Nifty 50 is %.0f%% below its 52-week high. Prices across the market are depressed; "
                    + "new equity money is better staggered over 6–12 months than invested at once.", dd * 100);
            case "CORRECTION" -> String.format(Locale.ROOT, "Nifty 50 is %.0f%% below its 52-week high — a correction. Stagger new equity purchases over 3–6 months.", dd * 100);
            case "UPTREND" -> "Nifty 50 is above a 200-day average and up over 12 months. Broad conditions are supportive; they say nothing about any single stock's value.";
            case "DOWNTREND" -> "Nifty 50 is below its 200-day average. Momentum is weak; prefer staggered entries.";
            default -> "Nifty 50 is moving sideways around its 200-day average.";
        };
        if (vix != null && vix >= 20) interp += String.format(Locale.ROOT, " India VIX at %.1f signals elevated expected volatility.", vix);
        if (vix == null) gaps.add("India VIX (quote unavailable)");
        return new MarketContext("Nifty 50", close, nifty.lastDate().toString(), sma200, above, r1, r3, r12, dd, vol,
                vix, vixAsOf, regime, interp, gaps, "Yahoo Finance ^NSEI daily closes", "https://finance.yahoo.com/quote/%5ENSEI/history");
    }

    /** Entry advice for a buy in this regime; null when the regime calls for no change. */
    public String entryNote() {
        return switch (regime) {
            case "BEAR_MARKET" -> "The broad market is in a bear phase — spread purchases over 6–12 months.";
            case "CORRECTION", "DOWNTREND" -> "The broad market is weak — spread purchases over 3–6 months rather than investing at once.";
            default -> null;
        };
    }
}
