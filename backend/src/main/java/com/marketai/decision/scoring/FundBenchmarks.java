package com.marketai.decision.scoring;

import com.marketai.amfi.dto.MfCategoryBucket;

import java.util.Locale;

/**
 * Which market index a fund is measured against. Active equity funds are judged first against
 * their SEBI-category peers (same plan, growth option); the index is a secondary check.
 *
 * <p>The indices available here are Yahoo price indices. SEBI benchmarks are Total Return
 * Indices, which also include dividends (roughly 1–1.5% a year for Indian large caps), so a fund
 * will look that much better against a price index than it really is. {@link #PRICE_INDEX_BIAS}
 * is subtracted before any "beat the benchmark" judgement, and the proxy is disclosed.
 */
public final class FundBenchmarks {

    /** Approximate annual dividend yield a price index omits, as a fraction. */
    public static final double PRICE_INDEX_BIAS = 0.013;

    public record Benchmark(String symbol, String name, String sebiBenchmark) {}

    private FundBenchmarks() {}

    /** Null when no meaningful index exists for the category (debt, hybrid, sectoral, overseas…). */
    public static Benchmark forCategory(MfCategoryBucket bucket) {
        if (bucket == null) return null;
        return switch (bucket) {
            case LARGE_CAP -> new Benchmark("^CNX100", "Nifty 100 (price index)", "Nifty 100 TRI");
            case MID_CAP -> new Benchmark("^NSEMDCP50", "Nifty Midcap 50 (price index)", "Nifty Midcap 150 TRI");
            case SMALL_CAP -> new Benchmark("^CNXSC", "Nifty Smallcap 100 (price index)", "Nifty Smallcap 250 TRI");
            case LARGE_AND_MID_CAP, FLEXI_CAP, MULTI_CAP, ELSS -> new Benchmark("^CRSLDX", "Nifty 500 (price index)", "Nifty 500 TRI");
            default -> null;
        };
    }

    /** The index an index fund or ETF tracks, read from its name. Null when it cannot be identified. */
    public static Benchmark trackedIndex(String schemeName) {
        if (schemeName == null) return null;
        String n = schemeName.toLowerCase(Locale.ROOT);
        if (n.contains("next 50")) return new Benchmark("^NSMIDCP", "Nifty Next 50", "Nifty Next 50 TRI");
        if (n.contains("nifty 50") || n.contains("nifty50")) return new Benchmark("^NSEI", "Nifty 50", "Nifty 50 TRI");
        if (n.contains("sensex")) return new Benchmark("^BSESN", "BSE Sensex", "BSE Sensex TRI");
        if (n.contains("nifty 100") && !n.contains("low vol") && !n.contains("quality")) return new Benchmark("^CNX100", "Nifty 100", "Nifty 100 TRI");
        if (n.contains("nifty 500") || n.contains("nifty500")) return new Benchmark("^CRSLDX", "Nifty 500", "Nifty 500 TRI");
        if (n.contains("bank")) return new Benchmark("^NSEBANK", "Nifty Bank", "Nifty Bank TRI");
        if (n.contains("nifty it") || n.contains("nifty 50 it")) return new Benchmark("^CNXIT", "Nifty IT", "Nifty IT TRI");
        return null;
    }

    public static boolean isEquity(MfCategoryBucket b) {
        return switch (b) {
            case LARGE_CAP, MID_CAP, SMALL_CAP, LARGE_AND_MID_CAP, FLEXI_CAP, MULTI_CAP, ELSS,
                 INDEX, SECTORAL_THEMATIC, INTERNATIONAL -> true;
            default -> false;
        };
    }
}
