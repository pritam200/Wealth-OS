package com.marketai.decision.policy;

import com.marketai.decision.model.Confidence;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.scoring.FundScorer;
import com.marketai.decision.scoring.StockScorer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns scored evidence into one of the six labels, or refuses to. Pure and deterministic: the
 * same inputs always give the same output, and every override that changes the label is named
 * in {@link Outcome#adjustments()} so the user can see why.
 *
 * <p>Order of rules:
 * <ol>
 *   <li>Any failed critical quality check → INSUFFICIENT_DATA.</li>
 *   <li>A dimension the horizon requires is missing, or weighted coverage is under 50% → INSUFFICIENT_DATA.</li>
 *   <li>Composite score (horizon-weighted mean of available dimensions) → base label.</li>
 *   <li>Low confidence never supports adding capital: BUY/STRONG BUY fall back to HOLD (held) or AVOID (not held).</li>
 *   <li>Long horizon, sound fundamentals, weakness only in price → no sell on volatility (HOLD).</li>
 *   <li>Concentration: no adding to an overweight position; trim when far over the limit, even if the investment is good.</li>
 *   <li>Equity exposure for a horizon under a year → no new money.</li>
 *   <li>A redundant fund (moves with one already held) → no adding.</li>
 * </ol>
 * HOLD is never a fallback: each path that yields it states its reason in {@link Outcome#holdJustification()}.
 */
public final class DecisionPolicy {

    public enum Instrument { STOCK, ACTIVE_FUND, INDEX_FUND }

    public record Input(Instrument instrument, boolean equity, boolean thematic, List<Dimension> dimensions,
                        List<QualityCheck> checks, DataGrade grade, Horizon horizon, PositionContext position) {}

    public record Outcome(Recommendation recommendation, Confidence confidence, Double composite,
                          double coverage, String summary, String holdJustification,
                          List<String> keyReasons, List<String> risks, List<String> adjustments) {}

    /** Single stock as % of total assets beyond which we do not add — a stated assumption. */
    public static final double STOCK_LIMIT_PCT_OF_ASSETS = 10;
    /** One sector as % of direct-stock equity beyond which we do not add. */
    public static final double SECTOR_LIMIT_PCT_OF_EQUITY = 35;
    /** A sectoral/thematic fund as % of total assets. */
    public static final double THEMATIC_FUND_LIMIT_PCT = 10;
    /** Daily-return correlation above which two held funds are effectively the same exposure. */
    public static final double REDUNDANT_CORRELATION = 0.95;

    private DecisionPolicy() {}

    public static Map<String, Double> weights(Instrument instrument, Horizon h) {
        Map<String, Double> w = new LinkedHashMap<>();
        switch (instrument) {
            case STOCK -> {
                double[] v = switch (h) {
                    case SHORT -> new double[]{0.15, 0.10, 0.20, 0.35, 0.20};
                    case MEDIUM -> new double[]{0.25, 0.15, 0.25, 0.15, 0.20};
                    case LONG -> new double[]{0.30, 0.20, 0.25, 0.10, 0.15};
                    case VERY_LONG -> new double[]{0.35, 0.20, 0.25, 0.05, 0.15};
                };
                w.put(StockScorer.FUNDAMENTALS, v[0]);
                w.put(StockScorer.GROWTH, v[1]);
                w.put(StockScorer.VALUATION, v[2]);
                w.put(StockScorer.TECHNICAL, v[3]);
                w.put(StockScorer.RISK, v[4]);
            }
            case ACTIVE_FUND -> {
                w.put(FundScorer.PERFORMANCE, 0.30);
                w.put(FundScorer.CONSISTENCY, 0.20);
                w.put(FundScorer.RISK_ADJUSTED, 0.30);
                w.put(FundScorer.COST, 0.20);
            }
            case INDEX_FUND -> {
                w.put(FundScorer.TRACKING, 0.60);
                w.put(FundScorer.COST, 0.40);
            }
        }
        return w;
    }

    static List<String> required(Instrument instrument, Horizon h) {
        return switch (instrument) {
            case STOCK -> h == Horizon.SHORT
                    ? List.of(StockScorer.TECHNICAL, StockScorer.RISK)
                    : List.of(StockScorer.FUNDAMENTALS, StockScorer.VALUATION, StockScorer.RISK);
            case ACTIVE_FUND -> List.of(FundScorer.PERFORMANCE, FundScorer.RISK_ADJUSTED);
            case INDEX_FUND -> List.of(FundScorer.TRACKING);
        };
    }

    public static Outcome decide(Input in) {
        List<String> adjustments = new ArrayList<>();
        List<String> blocking = in.checks().stream().filter(QualityCheck::blocking)
                .map(c -> c.name() + ": " + c.detail()).toList();
        if (!blocking.isEmpty()) {
            return insufficient("A critical data check failed — " + String.join("; ", blocking), 0, blocking);
        }

        Map<String, Dimension> byName = new LinkedHashMap<>();
        in.dimensions().forEach(d -> byName.put(d.name(), d));
        List<String> missingRequired = required(in.instrument(), in.horizon()).stream()
                .filter(r -> byName.get(r) == null || !byName.get(r).usable()).toList();

        Map<String, Double> w = weights(in.instrument(), in.horizon());
        double coverage = 0, wSum = 0, sSum = 0;
        for (var e : w.entrySet()) {
            Dimension d = byName.get(e.getKey());
            if (d != null && d.usable()) {
                coverage += e.getValue() * d.coverage();
                wSum += e.getValue();
                sSum += e.getValue() * d.score();
            }
        }
        coverage = Math.round(coverage * 100) / 100d;
        if (!missingRequired.isEmpty()) {
            return insufficient("Required for a " + in.horizon().label() + " view but not available: "
                    + String.join(", ", missingRequired) + ".", coverage, missingRequired);
        }
        if (coverage < 0.5 || wSum == 0) {
            return insufficient(String.format(Locale.ROOT,
                    "Only %.0f%% of the evidence this model weighs is available — too little for a decision.", coverage * 100), coverage, List.of());
        }
        double composite = Math.round(sSum / wSum * 100) / 100d;
        if (!Double.isFinite(composite)) {
            return insufficient("The composite score could not be computed.", coverage, List.of());
        }

        List<Dimension> usable = byName.values().stream().filter(Dimension::usable).toList();
        boolean anyVeryWeak = usable.stream().anyMatch(d -> d.score() <= -1.0);
        double dispersion = dispersion(usable);
        Confidence conf = confidence(coverage, in.grade(), dispersion, composite);
        boolean held = in.position() != null && in.position().held();
        PositionContext pos = in.position() == null ? PositionContext.notHeld() : in.position();

        Recommendation rec;
        String hold = null;
        if (composite >= 1.0 && !anyVeryWeak) rec = Recommendation.STRONG_BUY;
        else if (composite >= 0.5) rec = Recommendation.BUY;
        else if (composite > -0.5) {
            rec = Recommendation.HOLD;
            hold = held
                    ? "The evidence is balanced (score " + composite + "): " + strengthsAndWeaknesses(usable)
                      + " Nothing in it justifies adding capital or selling; costs and tax make switching worse than staying."
                    : "Not owned. The evidence is mixed (score " + composite + "): " + strengthsAndWeaknesses(usable)
                      + " There is no case to start a position now — keep it on a watchlist.";
        } else if (held) rec = composite > -1.0 ? Recommendation.PARTIAL_SELL : Recommendation.SELL;
        else rec = Recommendation.AVOID;

        if (rec == Recommendation.STRONG_BUY && conf != Confidence.HIGH) {
            rec = Recommendation.BUY;
            adjustments.add("Downgraded STRONG BUY to BUY: confidence is " + conf + ", and a strong call needs HIGH.");
        }
        if (rec.isBuy() && conf == Confidence.LOW) {
            rec = held ? Recommendation.HOLD : Recommendation.AVOID;
            adjustments.add("The score leans positive but confidence is LOW — capital is not added on thin evidence.");
            if (held) hold = "The score leans positive (" + composite + ") but the evidence behind it is thin (confidence LOW), so there is no basis to add. Nothing points to selling either.";
        }
        if (rec == Recommendation.SELL && conf == Confidence.LOW) {
            rec = Recommendation.PARTIAL_SELL;
            adjustments.add("SELL softened to PARTIAL SELL: the negative evidence is real but thin (confidence LOW).");
        }

        // Do not sell a sound long-term holding on short-term price weakness.
        Dimension fund = byName.get(StockScorer.FUNDAMENTALS);
        if (held && rec.isSell() && in.instrument() == Instrument.STOCK && in.horizon().isLongTerm()
                && fund != null && fund.usable() && fund.score() >= 0.5) {
            Dimension growth = byName.get(StockScorer.GROWTH);
            if (growth == null || !growth.usable() || growth.score() >= 0) {
                adjustments.add("Not selling: fundamentals are sound (" + fund.score() + ") and the weakness is in price and risk, which matter less over " + in.horizon().label() + ".");
                rec = Recommendation.HOLD;
                hold = "The business looks sound (fundamentals " + fund.score() + ") and the weakness is in the share price. For a "
                        + in.horizon().label() + " horizon that is not a reason to sell. Reconsider if the fundamentals themselves deteriorate.";
            }
        }

        // A loss is not a reason to keep a deteriorating holding.
        if (held && rec == Recommendation.HOLD && fund != null && fund.usable() && fund.score() <= -1.0
                && pos.unrealisedPct() != null && pos.unrealisedPct() < 0) {
            rec = Recommendation.PARTIAL_SELL;
            hold = null;
            adjustments.add("Fundamentals are deteriorating (" + fund.score() + "). Being at a loss is not a reason to hold; the loss can offset taxable gains.");
        }

        // Concentration, judged on total assets rather than just the stock book. For a stock the
        // weight includes what is held through funds when their disclosures allow it; only the
        // direct position can be trimmed.
        boolean stock = in.instrument() == Instrument.STOCK;
        com.marketai.decision.model.Concentration lt = pos.concentration();
        boolean lookedThrough = stock && lt != null && lt.lookedThrough();
        Double weight = stock ? pos.capWeightPct() : pos.weightOfTotalAssetsPct();
        double limit = stock ? STOCK_LIMIT_PCT_OF_ASSETS : in.thematic() ? THEMATIC_FUND_LIMIT_PCT : Double.NaN;
        String viaFunds = lookedThrough && lt.viaFundsPctOfAssets() != null && lt.viaFundsPctOfAssets() > 0
                ? String.format(Locale.ROOT, " including %.1f%% through your funds", lt.viaFundsPctOfAssets()) : "";
        if ((held || !viaFunds.isEmpty()) && weight != null && !Double.isNaN(limit) && weight > limit) {
            if (held && weight > limit * 1.5 && !rec.isSell()) {
                adjustments.add(String.format(Locale.ROOT, "%.1f%% of total assets%s is well over the %.0f%% limit — trim even though the investment itself may be sound.", weight, viaFunds, limit));
                rec = Recommendation.PARTIAL_SELL;
                hold = null;
            } else if (rec.isBuy()) {
                adjustments.add(String.format(Locale.ROOT, "Already %.1f%% of total assets%s (limit %.0f%%) — do not add.", weight, viaFunds, limit));
                rec = Recommendation.HOLD;
                hold = held
                        ? String.format(Locale.ROOT, "The evidence is positive, but the position is already %.1f%% of total assets%s, above the %.0f%% single-holding limit. Keep it; direct new money elsewhere.", weight, viaFunds, limit)
                        : String.format(Locale.ROOT, "Not owned directly, but your funds already give you %.1f%% of total assets in it, above the %.0f%% single-holding limit. Keep it on a watchlist.", weight, limit);
            }
        }
        // Applies to a new position too: buying a fresh name in an overweight sector adds the same risk.
        Double sector = stock ? pos.capSectorPct() : null;
        boolean sectorLooked = lookedThrough && lt.sectorPctOfEquity() != null;
        if (stock && sector != null && sector > SECTOR_LIMIT_PCT_OF_EQUITY && rec.isBuy()) {
            String basis = sectorLooked ? " including fund holdings" : "";
            String book = sectorLooked ? "your stocks, direct and through funds" : "your direct equity";
            adjustments.add(String.format(Locale.ROOT, "%s is already %.0f%% of your stocks%s (limit %.0f%%) — do not add.", pos.sector(), sector, basis, SECTOR_LIMIT_PCT_OF_EQUITY));
            rec = Recommendation.HOLD;
            hold = held
                    ? String.format(Locale.ROOT, "The stock scores well, but %s is already %.0f%% of %s. Adding raises sector risk more than it adds return.", pos.sector(), sector, book)
                    : String.format(Locale.ROOT, "Not owned. The stock scores well, but %s is already %.0f%% of %s — a new name in the same sector adds the same risk. Keep it on a watchlist.", pos.sector(), sector, book);
        }

        if (in.equity() && in.instrument() != Instrument.STOCK && in.horizon() == Horizon.SHORT && rec.isBuy()) {
            adjustments.add("Equity funds can fall 20–30% within a year — unsuitable for money needed inside 12 months.");
            rec = held ? Recommendation.HOLD : Recommendation.AVOID;
            if (held) hold = "The fund is sound, but for money needed within a year no more should go into equity. Keep what is invested unless the money is needed.";
        }

        if (held && rec.isBuy() && pos.redundantWith() != null && pos.redundancyCorrelation() != null
                && pos.redundancyCorrelation() >= REDUNDANT_CORRELATION) {
            adjustments.add(String.format(Locale.ROOT, "Moves almost identically to %s (correlation %.2f) — adding here buys the same exposure twice.", pos.redundantWith(), pos.redundancyCorrelation()));
            rec = Recommendation.HOLD;
            hold = String.format(Locale.ROOT, "A good fund, but its daily returns move with %s (correlation %.2f), which you already hold. More money here adds little diversification.", pos.redundantWith(), pos.redundancyCorrelation());
        }

        if (rec != Recommendation.HOLD) hold = null;

        List<String> reasons = new ArrayList<>();
        List<String> risks = new ArrayList<>();
        usable.stream().sorted((a, b) -> Double.compare(Math.abs(b.score()), Math.abs(a.score())))
                .forEach(d -> {
                    String top = d.findings().isEmpty() ? d.name() : d.name() + ": " + d.findings().get(0);
                    if (d.score() >= 0.5) reasons.add(top);
                    else if (d.score() <= -0.5) risks.add(top);
                });
        reasons.addAll(0, adjustments);
        return new Outcome(rec, conf, composite, coverage, summary(rec, composite, conf, coverage), hold,
                reasons.stream().limit(5).toList(), risks, adjustments);
    }

    /**
     * Applies current news after the evidence-based decision. It can only make the call more
     * cautious: a verified or corroborated HIGH-materiality negative event stops new buying, and
     * current negative news is listed as a risk. It never creates a buy or a sell, and positive
     * news never raises a label.
     */
    public static Outcome applyNews(Outcome o, boolean held, com.marketai.decision.news.NewsIntelligence.Overlay news) {
        if (news == null || o.recommendation() == Recommendation.INSUFFICIENT_DATA) return o;
        List<String> risks = new ArrayList<>(o.risks());
        news.risks().forEach(r -> risks.add("News: " + r));
        if (!news.capBuy() || !o.recommendation().isBuy()) {
            return new Outcome(o.recommendation(), o.confidence(), o.composite(), o.coverage(), o.summary(),
                    o.holdJustification(), o.keyReasons(), risks, o.adjustments());
        }
        List<String> adj = new ArrayList<>(o.adjustments());
        adj.add("New buying paused by a material negative event: " + news.blockingEvents().get(0));
        List<String> reasons = new ArrayList<>(o.keyReasons());
        reasons.add(0, adj.get(adj.size() - 1));
        String hold = (held ? "The evidence scores " : "Not owned. The evidence scores ") + o.composite()
                + ", but a material negative event is unresolved: " + news.blockingEvents().get(0)
                + ". Wait for the company's response or the next filing before "
                + (held ? "adding." : "starting a position — keep it on a watchlist.");
        return new Outcome(Recommendation.HOLD, o.confidence(), o.composite(), o.coverage(),
                summary(Recommendation.HOLD, o.composite(), o.confidence(), o.coverage()), hold,
                reasons.stream().limit(5).toList(), risks, adj);
    }

    static Confidence confidence(double coverage, DataGrade grade, double dispersion, double composite) {
        if (grade == DataGrade.INSUFFICIENT) return Confidence.LOW;
        if (coverage >= 0.8 && grade == DataGrade.VERIFIED && dispersion <= 1.0 && Math.abs(composite) >= 0.75) return Confidence.HIGH;
        if (coverage >= 0.6 && dispersion <= 1.4) return Confidence.MEDIUM;
        return Confidence.LOW;
    }

    static double dispersion(List<Dimension> usable) {
        if (usable.size() < 2) return 0;
        double m = usable.stream().mapToDouble(Dimension::score).average().orElse(0);
        double ss = usable.stream().mapToDouble(d -> (d.score() - m) * (d.score() - m)).sum();
        return Math.sqrt(ss / usable.size());
    }

    private static String strengthsAndWeaknesses(List<Dimension> usable) {
        List<String> plus = usable.stream().filter(d -> d.score() >= 0.5).map(d -> d.name().toLowerCase(Locale.ROOT)).toList();
        List<String> minus = usable.stream().filter(d -> d.score() <= -0.5).map(d -> d.name().toLowerCase(Locale.ROOT)).toList();
        String p = plus.isEmpty() ? "no clear strength" : "strength in " + String.join(", ", plus);
        String m = minus.isEmpty() ? "no clear weakness" : "weakness in " + String.join(", ", minus);
        return p + "; " + m + ".";
    }

    private static String summary(Recommendation rec, double composite, Confidence conf, double coverage) {
        return String.format(Locale.ROOT, "%s — composite %.2f on a −2…+2 scale, confidence %s, %.0f%% of weighted evidence available.",
                rec.label(), composite, conf, coverage * 100);
    }

    private static Outcome insufficient(String why, double coverage, List<String> detail) {
        return new Outcome(Recommendation.INSUFFICIENT_DATA, Confidence.LOW, null, coverage, why, null,
                List.of(), List.of(), List.copyOf(detail));
    }
}
