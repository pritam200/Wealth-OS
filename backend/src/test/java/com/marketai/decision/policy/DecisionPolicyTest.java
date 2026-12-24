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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.marketai.decision.policy.DecisionPolicy.Instrument.ACTIVE_FUND;
import static com.marketai.decision.policy.DecisionPolicy.Instrument.STOCK;
import static org.assertj.core.api.Assertions.assertThat;

class DecisionPolicyTest {

    static Dimension dim(String name, double score) {
        return new Dimension(name, score, 1.0, Dimension.Status.AVAILABLE, List.of(name + " finding"), List.of());
    }

    static List<Dimension> stock(double fund, double growth, double val, double tech, double risk) {
        return List.of(dim(StockScorer.FUNDAMENTALS, fund), dim(StockScorer.GROWTH, growth), dim(StockScorer.VALUATION, val),
                dim(StockScorer.TECHNICAL, tech), dim(StockScorer.RISK, risk));
    }

    static final List<QualityCheck> OK = List.of(QualityCheck.pass("Price is current", true, "ok"),
            QualityCheck.pass("NAV cross-check", false, "ok"));

    static PositionContext held(Double gainPct, Double weight) {
        return new PositionContext(true, gainPct, 800L, weight, null, null, null, null, null);
    }

    static DecisionPolicy.Outcome run(DecisionPolicy.Instrument i, List<Dimension> dims, Horizon h, PositionContext p, DataGrade g) {
        return DecisionPolicy.decide(new DecisionPolicy.Input(i, true, false, dims, OK, g, h, p));
    }

    @Test
    @DisplayName("A failed critical check blocks the decision whatever the scores say")
    void criticalFailureBlocks() {
        List<QualityCheck> stale = List.of(QualityCheck.fail("Price is current", true, "12 sessions behind"));
        DecisionPolicy.Outcome o = DecisionPolicy.decide(new DecisionPolicy.Input(STOCK, true, false,
                stock(2, 2, 2, 2, 2), stale, DataGrade.INSUFFICIENT, Horizon.LONG, PositionContext.notHeld()));
        assertThat(o.recommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
        assertThat(o.summary()).contains("12 sessions behind");
    }

    @Test
    @DisplayName("Long horizon without fundamentals → INSUFFICIENT DATA, not a technical call")
    void requiredDimensionMissing() {
        List<Dimension> dims = List.of(Dimension.missing(StockScorer.FUNDAMENTALS, "none"), dim(StockScorer.VALUATION, 1),
                dim(StockScorer.TECHNICAL, 2), dim(StockScorer.RISK, 1));
        assertThat(run(STOCK, dims, Horizon.LONG, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.INSUFFICIENT_DATA);
        assertThat(run(STOCK, dims, Horizon.SHORT, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation())
                .as("a short horizon rests on price, so the same data supports a view").isNotEqualTo(Recommendation.INSUFFICIENT_DATA);
    }

    @Test
    void lowCoverageIsInsufficient() {
        List<Dimension> thin = List.of(
                new Dimension(StockScorer.FUNDAMENTALS, 1.5, 0.2, Dimension.Status.PARTIAL, List.of("x"), List.of()),
                new Dimension(StockScorer.VALUATION, 1.0, 0.2, Dimension.Status.PARTIAL, List.of("x"), List.of()),
                new Dimension(StockScorer.RISK, 1.0, 0.5, Dimension.Status.PARTIAL, List.of("x"), List.of()));
        assertThat(run(STOCK, thin, Horizon.LONG, PositionContext.notHeld(), DataGrade.PARTIALLY_VERIFIED).recommendation())
                .isEqualTo(Recommendation.INSUFFICIENT_DATA);
    }

    @Test
    @DisplayName("HOLD always carries a stated justification")
    void holdIsJustified() {
        DecisionPolicy.Outcome o = run(STOCK, stock(0.5, 0, -0.5, 0, 0), Horizon.LONG, held(5.0, 3.0), DataGrade.PARTIALLY_VERIFIED);
        assertThat(o.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(o.holdJustification()).isNotBlank().contains("balanced");
    }

    @Test
    void strongEvidenceBuysAndWeakEvidenceSells() {
        assertThat(run(STOCK, stock(1.5, 1.5, 1, 1, 1), Horizon.LONG, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.STRONG_BUY);
        assertThat(run(STOCK, stock(-1.5, -1.5, -1.5, -1.5, -1.5), Horizon.LONG, held(10.0, 3.0), DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.SELL);
        assertThat(run(STOCK, stock(-1.5, -1.5, -1.5, -1.5, -1.5), Horizon.LONG, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.AVOID);
    }

    @Test
    @DisplayName("STRONG BUY needs HIGH confidence; partially verified data caps it at BUY")
    void strongBuyNeedsHighConfidence() {
        DecisionPolicy.Outcome o = run(STOCK, stock(1.5, 1.5, 1, 1, 1), Horizon.LONG, PositionContext.notHeld(), DataGrade.PARTIALLY_VERIFIED);
        assertThat(o.confidence()).isNotEqualTo(Confidence.HIGH);
        assertThat(o.recommendation()).isEqualTo(Recommendation.BUY);
    }

    @Test
    @DisplayName("Low confidence never adds capital")
    void lowConfidenceDoesNotBuy() {
        List<Dimension> partial = List.of(
                new Dimension(StockScorer.FUNDAMENTALS, 1.5, 0.5, Dimension.Status.PARTIAL, List.of("x"), List.of()),
                new Dimension(StockScorer.GROWTH, 1.0, 0.5, Dimension.Status.PARTIAL, List.of("x"), List.of()),
                new Dimension(StockScorer.VALUATION, 0.5, 0.3, Dimension.Status.PARTIAL, List.of("x"), List.of()),
                dim(StockScorer.TECHNICAL, 1), dim(StockScorer.RISK, 1));
        DecisionPolicy.Outcome o = run(STOCK, partial, Horizon.LONG, PositionContext.notHeld(), DataGrade.PARTIALLY_VERIFIED);
        assertThat(o.confidence()).isEqualTo(Confidence.LOW);
        assertThat(o.recommendation()).isEqualTo(Recommendation.AVOID);
    }

    @Test
    @DisplayName("Long horizon: a sound business is not sold on price weakness")
    void noSellingOnVolatility() {
        DecisionPolicy.Outcome o = run(STOCK, stock(0.5, 0.5, -2, -2, -2), Horizon.VERY_LONG, held(-18.0, 4.0), DataGrade.VERIFIED);
        assertThat(o.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(o.holdJustification()).contains("share price");
        assertThat(o.adjustments()).anyMatch(s -> s.startsWith("Not selling"));
        DecisionPolicy.Outcome shortTerm = run(STOCK, stock(0.5, 0.5, -2, -2, -2), Horizon.SHORT, held(-18.0, 4.0), DataGrade.VERIFIED);
        assertThat(shortTerm.recommendation().isSell()).as("the same evidence over a short horizon is a sell").isTrue();
    }

    @Test
    @DisplayName("Being at a loss is not a reason to keep a deteriorating business")
    void noLossAversion() {
        DecisionPolicy.Outcome o = run(STOCK, stock(-1.5, -0.5, 0.5, 0.5, 0.5), Horizon.LONG, held(-25.0, 3.0), DataGrade.VERIFIED);
        assertThat(o.recommendation().isSell()).isTrue();
        assertThat(o.adjustments()).anyMatch(s -> s.contains("loss is not a reason"));
    }

    @Test
    @DisplayName("Concentration: no adding over the limit; trim far over it even when the stock is good")
    void concentration() {
        DecisionPolicy.Outcome over = run(STOCK, stock(1.5, 1, 1, 1, 1), Horizon.LONG, held(40.0, 12.0), DataGrade.VERIFIED);
        assertThat(over.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(over.holdJustification()).contains("single-holding limit");
        DecisionPolicy.Outcome farOver = run(STOCK, stock(1.5, 1, 1, 1, 1), Horizon.LONG, held(40.0, 22.0), DataGrade.VERIFIED);
        assertThat(farOver.recommendation()).isEqualTo(Recommendation.PARTIAL_SELL);
    }

    @Test
    void equityFundNotBoughtForAShortHorizon() {
        List<Dimension> good = List.of(dim(FundScorer.PERFORMANCE, 1.5), dim(FundScorer.CONSISTENCY, 1.5),
                dim(FundScorer.RISK_ADJUSTED, 1.5), dim(FundScorer.COST, 0.5));
        assertThat(run(ACTIVE_FUND, good, Horizon.LONG, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation().isBuy()).isTrue();
        assertThat(run(ACTIVE_FUND, good, Horizon.SHORT, PositionContext.notHeld(), DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.AVOID);
    }

    @Test
    void redundantFundIsNotAddedTo() {
        List<Dimension> good = List.of(dim(FundScorer.PERFORMANCE, 1.5), dim(FundScorer.CONSISTENCY, 1.5),
                dim(FundScorer.RISK_ADJUSTED, 1.5), dim(FundScorer.COST, 0.5));
        PositionContext twin = new PositionContext(true, 12.0, 900L, 8.0, null, null, null, "Other Flexi Cap Fund", 0.98);
        DecisionPolicy.Outcome o = run(ACTIVE_FUND, good, Horizon.LONG, twin, DataGrade.VERIFIED);
        assertThat(o.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(o.holdJustification()).contains("Other Flexi Cap Fund");
    }

    @Test
    void deterministic() {
        List<Dimension> d = stock(0.7, 0.3, -0.2, 0.9, 0.1);
        DecisionPolicy.Outcome a = run(STOCK, d, Horizon.MEDIUM, held(3.0, 2.0), DataGrade.PARTIALLY_VERIFIED);
        DecisionPolicy.Outcome b = run(STOCK, d, Horizon.MEDIUM, held(3.0, 2.0), DataGrade.PARTIALLY_VERIFIED);
        assertThat(a).isEqualTo(b);
    }

    static com.marketai.decision.model.Concentration lookThrough(double single, double via, Double sector) {
        return new com.marketai.decision.model.Concentration(com.marketai.decision.model.Concentration.LOOK_THROUGH,
                single, single - via, via, sector, null, "Banks", "ISIN", List.of(), List.of());
    }

    @Test
    @DisplayName("Look-through: a stock not held directly but over 10% through funds is not bought")
    void lookThroughSingleStockBlocksBuy() {
        PositionContext p = PositionContext.notHeld().withConcentration(lookThrough(12.0, 12.0, null));
        DecisionPolicy.Outcome o = run(STOCK, stock(2, 2, 2, 2, 2), Horizon.LONG, p, DataGrade.VERIFIED);
        assertThat(o.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(o.adjustments()).anyMatch(a -> a.contains("of total assets including 12.0% through your funds (limit 10%)"));
        assertThat(o.holdJustification()).contains("Not owned directly");
    }

    @Test
    @DisplayName("Look-through: well over the limit trims the direct position; fund exposure alone never triggers a sell")
    void lookThroughTrimOnlyDirect() {
        PositionContext held = held(10.0, 5.0).withConcentration(lookThrough(16.0, 11.0, null));
        assertThat(run(STOCK, stock(1, 1, 1, 1, 1), Horizon.LONG, held, DataGrade.VERIFIED).recommendation())
                .isEqualTo(Recommendation.PARTIAL_SELL);
        PositionContext notHeld = PositionContext.notHeld().withConcentration(lookThrough(16.0, 16.0, null));
        assertThat(run(STOCK, stock(1, 1, 1, 1, 1), Horizon.LONG, notHeld, DataGrade.VERIFIED).recommendation())
                .isNotEqualTo(Recommendation.PARTIAL_SELL);
    }

    @Test
    @DisplayName("Look-through: the sector cap counts fund holdings, and says so")
    void lookThroughSector() {
        PositionContext p = new PositionContext(false, null, null, null, null, 20.0, "Financial Services", null, null)
                .withConcentration(lookThrough(0, 0, 40.0));
        DecisionPolicy.Outcome o = run(STOCK, stock(2, 2, 2, 2, 2), Horizon.LONG, p, DataGrade.VERIFIED);
        assertThat(o.recommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(o.adjustments()).anyMatch(a -> a.contains("40% of your stocks including fund holdings (limit 35%)"));
    }

    @Test
    @DisplayName("Direct-only fallback: the caps use direct weights, worded as before")
    void fallbackUsesDirect() {
        var c = new com.marketai.decision.model.Concentration(com.marketai.decision.model.Concentration.DIRECT_ONLY_FALLBACK,
                6.0, 6.0, null, 20.0, 20.0, "Financial Services", null, List.of(), List.of("LOOKTHROUGH_PARTIAL: x"));
        PositionContext p = new PositionContext(false, null, null, null, null, 40.0, "Financial Services", null, null).withConcentration(c);
        DecisionPolicy.Outcome o = run(STOCK, stock(2, 2, 2, 2, 2), Horizon.LONG, p, DataGrade.VERIFIED);
        // the concentration's own direct figure (20%) is what the cap uses, not the stale context value
        assertThat(o.recommendation()).isNotEqualTo(Recommendation.HOLD);
    }
}
