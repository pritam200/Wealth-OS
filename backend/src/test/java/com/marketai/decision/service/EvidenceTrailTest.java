package com.marketai.decision.service;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.market.MarketContext;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.model.ScoreTrail;
import com.marketai.decision.model.Signal;
import com.marketai.decision.news.NewsDigest;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.market.dto.QuoteDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** Evidence Centre, score trail, the non-held sector rule, news and market context on the stock pipeline. */
class EvidenceTrailTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final LocalDate QUARTER = LocalDate.of(2026, 9, 30);
    private static final DatedSeries NIFTY = Synth.series(TODAY, 6, 20000, 0.10, 0.15, 99);
    private static final DatedSeries UP = Synth.series(TODAY, 5, 100, 0.30, 0.18, 1);

    private static InvestmentDecision run(PositionContext pos, NewsDigest news, MarketContext market) {
        QuoteDto q = Synth.healthyQuote(UP.last(), QUARTER).build();
        return StockDecisionService.evaluate("GOODCO", q, "OK", 0, UP, Synth.flatVolume(UP.size()), NIFTY, pos, Horizon.LONG,
                false, TODAY, news, market);
    }

    @Test
    @DisplayName("Every scored signal carries a formula, threshold, score, source link and data date")
    void signalsAreFullyEvidenced() {
        InvestmentDecision d = run(PositionContext.notHeld(), null, null);
        List<Signal> scored = d.getDimensions().stream().flatMap(x -> x.signals().stream()).filter(s -> s.score() != null).toList();
        assertThat(scored).hasSizeGreaterThan(8);
        for (Signal s : scored) {
            assertThat(s.formula()).as(s.id()).isNotBlank();
            assertThat(s.threshold()).as(s.id()).isNotBlank();
            assertThat(s.sourceUrl()).as(s.id()).startsWith("https://");
            assertThat(s.dataAsOf()).as(s.id()).isNotBlank();
            assertThat(s.limitation()).as(s.id()).isNotBlank();
            assertThat(s.id()).matches("[a-z0-9-]+\\.[a-z0-9-]+");
        }
        assertThat(scored).extracting(Signal::id).contains("fundamentals.return-on-equity", "technical.200-dma", "risk.max-drawdown-3y");
    }

    @Test
    @DisplayName("Signal ids and the snapshot id are stable across identical runs")
    void stableIds() {
        InvestmentDecision a = run(PositionContext.notHeld(), null, null), b = run(PositionContext.notHeld(), null, null);
        assertThat(a.getScoreTrail().snapshotId()).isEqualTo(b.getScoreTrail().snapshotId());
        assertThat(a.getDimensions().stream().flatMap(x -> x.signals().stream()).map(Signal::id).toList())
                .isEqualTo(b.getDimensions().stream().flatMap(x -> x.signals().stream()).map(Signal::id).toList());
    }

    @Test
    @DisplayName("Score trail: contributions add up to the composite and name the final label")
    void trailAddsUp() {
        InvestmentDecision d = run(PositionContext.notHeld(), null, null);
        ScoreTrail t = d.getScoreTrail();
        assertThat(t.composite()).isEqualTo(d.getCompositeScore());
        double sum = t.steps().stream().filter(s -> s.contribution() != null).mapToDouble(ScoreTrail.Step::contribution).sum();
        assertThat(sum).isCloseTo(d.getCompositeScore(), within(0.02));
        assertThat(t.finalLabel()).isEqualTo(d.getRecommendationLabel());
        assertThat(t.baseRule()).contains("STRONG BUY");
        for (ScoreTrail.Step s : t.steps()) {
            Dimension dim = d.getDimensions().stream().filter(x -> x.name().equals(s.dimension())).findFirst().orElseThrow();
            assertThat(s.signalCount()).isEqualTo(dim.signals().size());
        }
    }

    @Test
    @DisplayName("A new buy in a sector already over the limit becomes HOLD (watchlist), not BUY")
    void sectorLimitAppliesToNewBuys() {
        InvestmentDecision base = run(PositionContext.notHeld(), null, null);
        assertThat(base.getRecommendation().isBuy()).isTrue();
        InvestmentDecision d = run(PositionContext.notHeldIn("Industrials", 48.0), null, null);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(d.getHoldJustification()).contains("Not owned").contains("Industrials");
        assertThat(d.getScoreTrail().adjustments()).anyMatch(a -> a.contains("Industrials"));
    }

    @Test
    @DisplayName("A verified material negative filing pauses buying; it never turns into a SELL")
    void materialNewsCapsBuy() {
        NewsIntelligence.Result r = NewsIntelligence.classify(List.of(new NewsIntelligence.RawItem(
                "Resignation of Statutory Auditors", "NSE filing", "https://www.nseindia.com/x.pdf",
                TODAY.atStartOfDay().minusDays(3), true, null)), List.of("GOODCO"), TODAY.atStartOfDay(), Instant.now());
        NewsDigest news = new NewsDigest(r.events(), List.of("NSE"), List.of(), 0, 0, 0, 0, Instant.now(), r.method());
        InvestmentDecision d = run(PositionContext.notHeld(), news, null);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.HOLD);
        assertThat(d.getHoldJustification()).contains("material negative event");
        assertThat(d.getRisks()).anyMatch(x -> x.startsWith("News:"));
        assertThat(d.getNews().events()).hasSize(1);
    }

    @Test
    @DisplayName("Unverified single media report is listed as a risk but does not block")
    void unverifiedNewsDoesNotBlock() {
        NewsIntelligence.Result r = NewsIntelligence.classify(List.of(new NewsIntelligence.RawItem(
                "GOODCO faces fraud allegations, says blog", "Some Blog", "https://example.org/a",
                TODAY.atStartOfDay().minusDays(1), false, null)), List.of("GOODCO"), TODAY.atStartOfDay(), Instant.now());
        NewsDigest news = new NewsDigest(r.events(), List.of("Google News"), List.of(), 0, 0, 0, 0, Instant.now(), r.method());
        InvestmentDecision d = run(PositionContext.notHeld(), news, null);
        assertThat(d.getRecommendation().isBuy()).isTrue();
        assertThat(d.getRisks()).anyMatch(x -> x.contains("fraud"));
    }

    @Test
    @DisplayName("Market correction adds staggering advice to a buy's entry but does not change the label")
    void marketContextIsContextOnly() {
        DatedSeries falling = Synth.series(TODAY, 3, 24000, -0.25, 0.15, 7);
        MarketContext m = MarketContext.compute(falling, 22.0, TODAY.toString());
        InvestmentDecision with = run(PositionContext.notHeld(), null, m), without = run(PositionContext.notHeld(), null, null);
        assertThat(with.getRecommendation()).isEqualTo(without.getRecommendation());
        assertThat(with.getCompositeScore()).isEqualTo(without.getCompositeScore());
        if (m.entryNote() != null) assertThat(with.getActionPlan().getEntry()).contains("spread purchases");
        assertThat(with.getMarketContext().unavailable()).anyMatch(x -> x.contains("FII/DII"));
    }

    @Test
    @DisplayName("Every decision carries a scenario forecast with calibration or an explicit insufficiency")
    void forecastAttached() {
        InvestmentDecision d = run(PositionContext.notHeld(), null, null);
        assertThat(d.getForecast()).isNotNull();
        assertThat(d.getForecast().horizons()).isNotEmpty();
        d.getForecast().horizons().forEach(b -> {
            if ("AVAILABLE".equals(b.status())) assertThat(b.bear()).isLessThanOrEqualTo(b.base());
            else assertThat(b.note()).isNotBlank();
        });
    }
}
