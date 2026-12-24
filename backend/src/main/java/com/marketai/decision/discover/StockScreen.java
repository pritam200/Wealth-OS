package com.marketai.decision.discover;

import com.marketai.decision.calc.Technicals;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.decision.scoring.StockScorer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Screens for the Discover page, built only on the decision engine's own dimension scores and
 * the raw inputs behind them. A lens lists a stock only when its stated criteria hold on real
 * values; an empty lens stays empty — no stock is promoted to fill it.
 */
public final class StockScreen {

    /** Approximate market-cap cut-offs in ₹ crore (AMFI's half-yearly list boundaries, rounded). */
    public static final double LARGE_CAP_CR = 100_000;
    public static final double MID_CAP_CR = 33_000;

    private StockScreen() {}

    public record Metrics(Double pe, Double pb, Double roe, Double debtToEquity, Double dividendYield, Double revenueGrowth,
                          Double earningsGrowth, Double profitMargin, Double cashConversion, Double freeCashflowCr,
                          Double volatility1Y, Double maxDrawdown3Y, Double relativeStrength12M, Double return12M,
                          Double rsi14, Boolean aboveSma200, Boolean sma200Rising, boolean breakout, Double high52, Double low52) {}

    /** A warning shown in red, with the signal it comes from so the user can open the proof. */
    public record RedFlag(String code, String severity, String message, String signalId) {}

    public record Candidate(String symbol, String name, String sector, String industry, Double marketCapCr, String capBand,
                            Double price, String priceDate, Recommendation recommendation, String recommendationLabel,
                            String confidence, Double composite, String dataQuality, Map<String, Double> scores,
                            Metrics metrics, List<RedFlag> redFlags, List<String> lenses, Map<String, String> lensReasons,
                            String snapshotId, boolean financial) {}

    public record Lens(String id, String title, String description, String criteria, boolean available,
                       String unavailableReason, Function<Candidate, String> test) {}

    static Double score(InvestmentDecision d, String dim) {
        if (d.getDimensions() == null) return null;
        return d.getDimensions().stream().filter(x -> x.name().equals(dim) && x.usable()).map(Dimension::score).findFirst().orElse(null);
    }

    public static Candidate candidate(String symbol, String sector, String industry, InvestmentDecision d,
                                      StockFundamentals f, Technicals t) {
        Map<String, Double> scores = new LinkedHashMap<>();
        for (String dim : List.of(StockScorer.FUNDAMENTALS, StockScorer.GROWTH, StockScorer.VALUATION, StockScorer.TECHNICAL, StockScorer.RISK)) {
            scores.put(dim, score(d, dim));
        }
        Double ni = f == null ? null : f.impliedNetIncome();
        Double conv = f != null && !f.financial() && f.operatingCashflow() != null && ni != null && ni > 0 ? f.operatingCashflow() / ni : null;
        Metrics m = new Metrics(f == null ? null : f.computedPe(), f == null ? null : f.pb(), f == null ? null : f.roe(),
                f == null || f.financial() ? null : f.debtToEquity(), f == null ? null : f.dividendYield(),
                f == null ? null : f.revenueGrowth(), f == null ? null : f.earningsGrowth(), f == null ? null : f.profitMargin(),
                conv, f == null || f.freeCashflow() == null ? null : f.freeCashflow() / 1e7,
                t == null ? null : t.volatility1Y(), t == null ? null : t.maxDrawdown3Y(), t == null ? null : t.relativeStrength12M(),
                t == null ? null : t.return12M(), t == null ? null : t.rsi14(),
                t == null || t.sma200() == null ? null : t.close() > t.sma200(),
                t == null || t.sma200Slope() == null ? null : t.sma200Slope() > 0,
                t != null && t.breakout(), t == null ? null : t.high52(), t == null ? null : t.low52());
        Double capCr = f == null || f.marketCap() == null ? null : f.marketCap() / 1e7;
        String band = capCr == null ? null : capCr >= LARGE_CAP_CR ? "LARGE" : capCr >= MID_CAP_CR ? "MID" : "SMALL";
        List<RedFlag> flags = redFlags(d, f, t, m);
        Candidate c = new Candidate(symbol, d.getName(), sector, industry, capCr, band, d.getPrice(), d.getPriceDate(),
                d.getRecommendation(), d.getRecommendationLabel(), d.getConfidence() == null ? null : d.getConfidence().name(),
                d.getCompositeScore(), d.getDataQuality() == null ? null : d.getDataQuality().name(), scores, m, flags,
                new ArrayList<>(), new LinkedHashMap<>(), d.getScoreTrail() == null ? null : d.getScoreTrail().snapshotId(),
                f != null && f.financial());
        for (Lens l : LENSES) {
            if (!l.available()) continue;
            String why = l.test().apply(c);
            if (why != null) {
                c.lenses().add(l.id());
                c.lensReasons().put(l.id(), why);
            }
        }
        return c;
    }

    public static List<RedFlag> redFlags(InvestmentDecision d, StockFundamentals f, Technicals t, Metrics m) {
        List<RedFlag> out = new ArrayList<>();
        if (d.getDataQuality() == DataGrade.INSUFFICIENT) {
            out.add(new RedFlag("DATA_INSUFFICIENT", "HIGH", "A critical data check failed — no decision can be made.", null));
        }
        if (f != null) {
            if ((f.eps() != null && f.eps() <= 0) || (f.profitMargin() != null && f.profitMargin() < 0)) {
                out.add(new RedFlag("LOSS_MAKING", "HIGH", "Loss-making: net margin " + pct(f.profitMargin()) + ".", "fundamentals.net-margin"));
            }
            if (!f.financial() && f.debtToEquity() != null && f.debtToEquity() > 2.5) {
                out.add(new RedFlag("HIGH_LEVERAGE", "HIGH", String.format(Locale.ROOT, "Debt/equity %.2f — highly leveraged.", f.debtToEquity()), "fundamentals.debt-equity"));
            }
            if (m.cashConversion() != null && m.cashConversion() < 0.5) {
                out.add(new RedFlag("POOR_CASH_CONVERSION", "MEDIUM", String.format(Locale.ROOT,
                        "Operating cash flow is only %.0f%% of reported profit.", m.cashConversion() * 100), "fundamentals.cash-conversion-ocf-net-income"));
            }
            if (!f.financial() && f.freeCashflow() != null && f.freeCashflow() < 0) {
                out.add(new RedFlag("NEGATIVE_FCF", "MEDIUM", "Free cash flow is negative.", "fundamentals.free-cash-flow"));
            }
            Double pe = f.computedPe();
            if (pe != null && pe > 80) {
                out.add(new RedFlag("EXTREME_VALUATION", "MEDIUM", String.format(Locale.ROOT, "P/E %.0f — priced for years of high growth.", pe), "valuation.p-e-price-trailing-eps"));
            }
            if (f.revenueGrowth() != null && f.revenueGrowth() < -0.10) {
                out.add(new RedFlag("REVENUE_DECLINE", "MEDIUM", "Revenue down " + pct(-f.revenueGrowth()) + " year on year.", "growth.revenue-growth-yoy-quarterly"));
            }
            if (f.anomalies() != null) {
                for (String a : f.anomalies()) out.add(new RedFlag("DATA_ANOMALY", "MEDIUM", a, null));
            }
        }
        if (t != null) {
            if (t.volatility1Y() != null && t.volatility1Y() > 0.50) {
                out.add(new RedFlag("HIGH_VOLATILITY", "MEDIUM", "1-year volatility " + pct(t.volatility1Y()) + ".", "risk.annualised-volatility-1y"));
            }
            if (t.maxDrawdown3Y() != null && t.maxDrawdown3Y() > 0.60) {
                out.add(new RedFlag("DEEP_DRAWDOWN", "MEDIUM", "Fell " + pct(t.maxDrawdown3Y()) + " peak to trough within 3 years.", "risk.max-drawdown-3y"));
            }
            if (t.sma200() != null && t.sma200Slope() != null && t.close() < t.sma200() && t.sma200Slope() < 0) {
                out.add(new RedFlag("DOWNTREND", "MEDIUM", "Price below a falling 200-day average.", "technical.200-dma"));
            }
        }
        if (d.getNews() != null) {
            NewsIntelligence.Overlay ov = NewsIntelligence.overlay(d.getNews().events());
            for (String b : ov.blockingEvents()) out.add(new RedFlag("MATERIAL_NEGATIVE_NEWS", "HIGH", b, null));
        }
        return out;
    }

    private static boolean hasHigh(Candidate c) {
        return c.redFlags().stream().anyMatch(r -> "HIGH".equals(r.severity()));
    }

    private static boolean notAvoid(Candidate c) {
        return c.recommendation() != null && c.recommendation() != Recommendation.INSUFFICIENT_DATA
                && c.recommendation() != Recommendation.AVOID && !hasHigh(c);
    }

    private static double s(Candidate c, String dim) {
        Double v = c.scores().get(dim);
        return v == null ? Double.NaN : v;
    }

    public static final List<Lens> LENSES = List.of(
            new Lens("FUNDAMENTALLY_STRONG", "Fundamentally strong", "High returns on capital, conservative balance sheet, profits backed by cash.",
                    "Fundamentals score ≥ 1.0, risk score ≥ 0, no high-severity red flag.", true, null,
                    c -> s(c, StockScorer.FUNDAMENTALS) >= 1.0 && s(c, StockScorer.RISK) >= 0 && notAvoid(c)
                            ? String.format(Locale.ROOT, "Fundamentals %+.2f (ROE %s, D/E %s), risk %+.2f", s(c, StockScorer.FUNDAMENTALS),
                            pct(c.metrics().roe()), num(c.metrics().debtToEquity()), s(c, StockScorer.RISK)) : null),
            new Lens("QUALITY_GROWTH", "Quality growth", "Sound fundamentals with strong recent growth.",
                    "Fundamentals ≥ 0.5 and growth ≥ 1.0, no high-severity red flag.", true, null,
                    c -> s(c, StockScorer.FUNDAMENTALS) >= 0.5 && s(c, StockScorer.GROWTH) >= 1.0 && notAvoid(c)
                            ? String.format(Locale.ROOT, "Revenue growth %s, earnings growth %s, fundamentals %+.2f",
                            pct(c.metrics().revenueGrowth()), pct(c.metrics().earningsGrowth()), s(c, StockScorer.FUNDAMENTALS)) : null),
            new Lens("ATTRACTIVE_VALUATION", "Attractive valuation", "Not expensive on the valuation measures available, with fundamentals that are not deteriorating.",
                    "Valuation ≥ 0.5 and fundamentals ≥ 0 — a low multiple alone never qualifies.", true, null,
                    c -> s(c, StockScorer.VALUATION) >= 0.5 && s(c, StockScorer.FUNDAMENTALS) >= 0 && notAvoid(c)
                            ? String.format(Locale.ROOT, "Valuation %+.2f (P/E %s, P/B %s), fundamentals %+.2f", s(c, StockScorer.VALUATION),
                            num(c.metrics().pe()), num(c.metrics().pb()), s(c, StockScorer.FUNDAMENTALS)) : null),
            new Lens("CONSISTENT_COMPOUNDERS", "Consistent compounders", "Steady multi-year growth in revenue and profit.",
                    "Needs 5–10 years of annual results.", false,
                    "Multi-year annual statements are not stored — only the latest quarter's growth is available, which cannot show consistency.", c -> null),
            new Lens("DIVIDEND", "Dividend", "Meaningful dividend yield from a business that can afford it.",
                    "Dividend yield ≥ 2%, fundamentals ≥ 0, free cash flow not negative.", true, null,
                    c -> c.metrics().dividendYield() != null && c.metrics().dividendYield() >= 0.02 && s(c, StockScorer.FUNDAMENTALS) >= 0
                            && (c.metrics().freeCashflowCr() == null || c.metrics().freeCashflowCr() >= 0) && notAvoid(c)
                            ? "Dividend yield " + pct(c.metrics().dividendYield()) + ", fundamentals " + String.format(Locale.ROOT, "%+.2f", s(c, StockScorer.FUNDAMENTALS)) : null),
            new Lens("EMERGING_GROWTH", "Emerging growth", "Mid- and small-caps growing fast with sound fundamentals.",
                    "Market cap below ₹1 lakh crore, growth ≥ 1.0, fundamentals ≥ 0.", true, null,
                    c -> c.marketCapCr() != null && c.marketCapCr() < LARGE_CAP_CR && s(c, StockScorer.GROWTH) >= 1.0
                            && s(c, StockScorer.FUNDAMENTALS) >= 0 && notAvoid(c)
                            ? String.format(Locale.ROOT, "%s-cap (₹%,.0f Cr), revenue growth %s", cap(c.capBand()), c.marketCapCr(), pct(c.metrics().revenueGrowth())) : null),
            new Lens("TURNAROUND", "Turnaround", "Businesses recovering from a poor patch.",
                    "Needs several quarters of results to see a trend change.", false,
                    "Quarterly results history is not stored — one quarter cannot distinguish a turnaround from a blip.", c -> null),
            new Lens("TECHNICAL_BREAKOUT", "Technical breakout", "Breaking above the 52-week high on heavy volume, in a rising long-term trend.",
                    "Breakout on ≥1.5× volume and technical score ≥ 0.5. A technical signal only — check the fundamentals.", true, null,
                    c -> c.metrics().breakout() && s(c, StockScorer.TECHNICAL) >= 0.5 && !hasHigh(c)
                            ? String.format(Locale.ROOT, "Closed above its prior 52-week high; technical %+.2f", s(c, StockScorer.TECHNICAL)) : null),
            new Lens("DEFENSIVE", "Defensive", "Lower volatility and shallower drawdowns with sound fundamentals.",
                    "Risk score ≥ 1.0 (volatility ≤ 25% and 3-year drawdown ≤ 25%) and fundamentals ≥ 0.5.", true, null,
                    c -> s(c, StockScorer.RISK) >= 1.0 && s(c, StockScorer.FUNDAMENTALS) >= 0.5 && notAvoid(c)
                            ? "Volatility " + pct(c.metrics().volatility1Y()) + ", worst 3-year fall " + pct(c.metrics().maxDrawdown3Y()) : null),
            new Lens("AVOID", "Stocks to avoid", "Weak evidence or a serious red flag.",
                    "Decision AVOID, composite ≤ −0.5, or any high-severity red flag.", true, null,
                    c -> c.recommendation() == Recommendation.AVOID || (c.composite() != null && c.composite() <= -0.5) || hasHigh(c)
                            ? (hasHigh(c) ? c.redFlags().stream().filter(r -> "HIGH".equals(r.severity())).findFirst().get().message()
                            : "Composite " + c.composite() + " — " + c.recommendationLabel()) : null)
    );

    /** Buy-rated candidates, strongest evidence first: confidence, then composite. */
    public static List<Candidate> best(List<Candidate> all, int n) {
        return all.stream()
                .filter(c -> c.recommendation() != null && c.recommendation().isBuy() && !hasHigh(c))
                .sorted(Comparator.comparing((Candidate c) -> confRank(c.confidence()))
                        .thenComparing(c -> -(c.composite() == null ? -9 : c.composite())))
                .limit(n).toList();
    }

    static int confRank(String c) {
        return "HIGH".equals(c) ? 0 : "MEDIUM".equals(c) ? 1 : 2;
    }

    private static String cap(String band) {
        return band == null ? "Unknown" : band.charAt(0) + band.substring(1).toLowerCase(Locale.ROOT);
    }

    static String pct(Double f) {
        return f == null ? "—" : String.format(Locale.ROOT, "%.1f%%", f * 100);
    }

    static String num(Double v) {
        return v == null ? "—" : String.format(Locale.ROOT, "%.2f", v);
    }
}
