package com.marketai.decision.service;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.Recommendation;
import com.marketai.market.dto.QuoteDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.marketai.decision.Synth.bd;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole pipeline after data collection — normalisation, calculation, scoring, quality gate
 * and decision — on synthetic but realistic inputs, including missing, stale and contradictory data.
 */
class StockDecisionPipelineTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final LocalDate QUARTER = LocalDate.of(2026, 9, 30);
    private static final DatedSeries NIFTY = Synth.series(TODAY, 6, 20000, 0.10, 0.15, 99);

    private static InvestmentDecision run(QuoteDto q, DatedSeries closes, String status, int behind, PositionContext pos, Horizon h) {
        return StockDecisionService.evaluate("GOODCO", q, status, behind, closes, Synth.flatVolume(closes.size()), NIFTY, pos, h, false, TODAY);
    }

    @Test
    @DisplayName("Sound, fairly valued business in an uptrend → a BUY with a full report")
    void healthyUptrend() {
        DatedSeries up = Synth.series(TODAY, 5, 100, 0.30, 0.18, 1);
        InvestmentDecision d = run(Synth.healthyQuote(up.last(), QUARTER).build(), up, "OK", 0, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation().isBuy()).isTrue();
        assertThat(d.getDataQuality()).isEqualTo(DataGrade.PARTIALLY_VERIFIED);
        assertThat(d.getKeyReasons()).isNotEmpty();
        assertThat(d.getActionPlan().getEntry()).startsWith("Buy in 2–3 tranches");
        assertThat(d.getActionPlan().getStopLoss()).startsWith("No price stop-loss");
        assertThat(d.getSources()).anyMatch(s -> s.url().contains("nseindia.com"));
        assertThat(d.getPriceDate()).isEqualTo(up.lastDate().toString());
        assertThat(d.getDataGaps()).anyMatch(g -> g.contains("promoter"));
    }

    @Test
    @DisplayName("Missing fundamentals → INSUFFICIENT DATA for a long-term view")
    void missingFundamentals() {
        DatedSeries up = Synth.series(TODAY, 5, 100, 0.30, 0.18, 2);
        InvestmentDecision d = run(null, up, "OK", 0, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
        assertThat(d.getRecommendationLabel()).contains("DO NOT MAKE A DECISION YET");
        assertThat(d.getCompositeScore()).isNull();
    }

    @Test
    @DisplayName("Stale prices → INSUFFICIENT DATA, however good the fundamentals")
    void stalePrices() {
        DatedSeries old = Synth.series(TODAY.minusDays(40), 5, 100, 0.30, 0.18, 3);
        InvestmentDecision d = run(Synth.healthyQuote(old.last(), QUARTER).build(), old, "STALE_DATA", 28, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
        assertThat(d.getDataQuality()).isEqualTo(DataGrade.INSUFFICIENT);
    }

    @Test
    @DisplayName("Contradictory evidence: strong business, crashing price, long horizon, held → not a SELL")
    void contradictoryLongTerm() {
        DatedSeries crash = Synth.series(TODAY, 5, 100, -0.35, 0.40, 4);
        QuoteDto q = Synth.healthyQuote(crash.last(), QUARTER).build();
        PositionContext held = new PositionContext(true, -30.0, 1200L, 4.0, 8.0, 10.0, "Industrials", null, null);
        InvestmentDecision d = run(q, crash, "OK", 0, held, Horizon.VERY_LONG);
        assertThat(d.getRecommendation().isSell()).isFalse();
        assertThat(d.getRecommendation()).isNotEqualTo(Recommendation.INSUFFICIENT_DATA);
        if (d.getRecommendation() == Recommendation.HOLD) assertThat(d.getHoldJustification()).isNotBlank();
    }

    @Test
    @DisplayName("Expensive, loss-making and falling → AVOID when not owned")
    void weakEverywhere() {
        DatedSeries down = Synth.series(TODAY, 5, 100, -0.30, 0.45, 5);
        QuoteDto q = Synth.healthyQuote(down.last(), QUARTER).eps(bd(-2)).pe(null).profitMargin(bd(-0.1)).roe(bd(-0.05))
                .debtToEquity(bd(3)).revenueGrowth(bd(-0.12)).earningsGrowth(bd(-0.4)).freeCashflow(bd(-5e9)).build();
        InvestmentDecision d = run(q, down, "OK", 0, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.AVOID);
        assertThat(d.getAlternative()).contains("index fund");
    }

    @Test
    @DisplayName("Provider quote wildly off the stored close → blocked, not averaged away")
    void contradictoryPrices() {
        DatedSeries up = Synth.series(TODAY, 5, 100, 0.20, 0.18, 6);
        QuoteDto q = Synth.healthyQuote(up.last() * 4, QUARTER).build();
        assertThat(run(q, up, "OK", 0, PositionContext.notHeld(), Horizon.LONG).getRecommendation())
                .isEqualTo(Recommendation.INSUFFICIENT_DATA);
    }

    @Test
    void noPriceHistoryAtAll() {
        InvestmentDecision d = run(Synth.healthyQuote(100, QUARTER).build(), DatedSeries.empty(), "INSUFFICIENT_DATA", 0,
                PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
    }
}
