package com.marketai.decision.discover;

import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.Technicals;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.Signal;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.service.MfPeerComparisonService.PeerMetrics;
import com.marketai.market.dto.QuoteDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ScreenTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final LocalDate QUARTER = LocalDate.of(2026, 9, 30);
    private static final DatedSeries NIFTY = Synth.series(TODAY, 6, 20000, 0.10, 0.15, 99);

    private static StockScreen.Candidate stock(QuoteDto q, DatedSeries closes) {
        InvestmentDecision d = StockDecisionService.evaluate("X", q, "OK", 0, closes, Synth.flatVolume(closes.size()), NIFTY,
                PositionContext.notHeld(), Horizon.LONG, false, TODAY, null, null);
        StockFundamentals f = q == null ? null : StockFundamentals.from(q, closes.last());
        Technicals t = Technicals.compute(closes, Synth.flatVolume(closes.size()), NIFTY);
        return StockScreen.candidate("X", "Industrials", "Machinery", d, f, t);
    }

    private static InvestmentDecision decision(QuoteDto q, DatedSeries closes) {
        return StockDecisionService.evaluate("X", q, "OK", 0, closes, Synth.flatVolume(closes.size()), NIFTY,
                PositionContext.notHeld(), Horizon.LONG, false, TODAY, null, null);
    }

    @Test
    @DisplayName("A healthy uptrending stock qualifies for lenses with reasons quoting real values")
    void healthyStockLenses() {
        DatedSeries up = Synth.series(TODAY, 5, 100, 0.30, 0.18, 1);
        StockScreen.Candidate c = stock(Synth.healthyQuote(up.last(), QUARTER).build(), up);
        assertThat(c.lenses()).isNotEmpty().doesNotContain("AVOID", "CONSISTENT_COMPOUNDERS", "TURNAROUND");
        c.lenses().forEach(l -> assertThat(c.lensReasons().get(l)).isNotBlank());
        assertThat(StockScreen.best(List.of(c), 5)).containsExactly(c);
    }

    @Test
    @DisplayName("Loss-making, leveraged stock: red flags link to real signal ids and it lands in Avoid, not Best")
    void redFlagsAndAvoid() {
        DatedSeries down = Synth.series(TODAY, 5, 100, -0.30, 0.45, 9);
        QuoteDto q = Synth.healthyQuote(down.last(), QUARTER).eps(new BigDecimal("-3")).profitMargin(new BigDecimal("-0.08"))
                .debtToEquity(new BigDecimal("3.1")).roe(new BigDecimal("0.02")).build();
        StockScreen.Candidate c = stock(q, down);
        assertThat(c.redFlags()).extracting(StockScreen.RedFlag::code).contains("LOSS_MAKING", "HIGH_LEVERAGE");
        assertThat(c.lenses()).contains("AVOID");
        assertThat(StockScreen.best(List.of(c), 5)).isEmpty();

        Set<String> ids = decision(q, down).getDimensions().stream().flatMap(d -> d.signals().stream()).map(Signal::id).collect(Collectors.toSet());
        c.redFlags().stream().filter(r -> r.signalId() != null).forEach(r -> assertThat(ids).as(r.code()).contains(r.signalId()));
    }

    @Test
    @DisplayName("Unavailable lenses (no multi-year data) never list a stock")
    void unavailableLensesStayEmpty() {
        DatedSeries up = Synth.series(TODAY, 5, 100, 0.30, 0.18, 1);
        StockScreen.Candidate c = stock(Synth.healthyQuote(up.last(), QUARTER).build(), up);
        StockScreen.LENSES.stream().filter(l -> !l.available()).forEach(l -> {
            assertThat(c.lenses()).doesNotContain(l.id());
            assertThat(l.unavailableReason()).isNotBlank();
        });
    }

    private static MfPerformanceMetrics m(double r1, Double r3, Double r5, double sharpe, double sortino, double dd3, double roll3, double vol) {
        return MfPerformanceMetrics.builder().return1Y(bd(r1)).return3YCagr(bd(r3)).return5YCagr(bd(r5))
                .sharpeRatio(bd(sharpe)).sortinoRatio(bd(sortino)).maxDrawdown3YPercent(bd(dd3)).annualisedVolatility(bd(vol))
                .rolling3YAvg(bd(roll3)).rolling3YMin(bd(roll3 - 6)).riskWindow("3Y").observationCount(1500)
                .firstNavDate(TODAY.minusYears(8)).lastNavDate(TODAY.minusDays(1)).build();
    }

    private static BigDecimal bd(Double v) {
        return v == null ? null : BigDecimal.valueOf(v);
    }

    private static List<PeerMetrics> category(double hotFund1Y) {
        List<PeerMetrics> p = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            p.add(new PeerMetrics("S" + i, "Fund " + i + " Direct Growth",
                    m(15, 10.0 + i, 11.0 + i, 0.4 + i * 0.1, 0.6 + i * 0.15, 30.0 - i, 10.0 + i, 18.0 - i * 0.3)));
        }
        // Last year's star: best 1-year return, but weak 3/5-year record and poor risk-adjusted numbers.
        p.add(new PeerMetrics("HOT", "Hot Fund Direct Growth", m(hotFund1Y, 9.0, 9.5, 0.3, 0.5, 33, 8, 22)));
        return p;
    }

    @Test
    @DisplayName("Funds: the 1-year return never moves the composite; last year's star is not 'best'")
    void fundsNotRankedOnRecentReturn() {
        String cat = "Equity Scheme - Flexi Cap Fund";
        List<FundScreen.Candidate> a = FundScreen.screen(cat, category(60), Horizon.LONG, TODAY);
        List<FundScreen.Candidate> b = FundScreen.screen(cat, category(5), Horizon.LONG, TODAY);
        FundScreen.Candidate hotA = a.stream().filter(c -> c.schemeCode().equals("HOT")).findFirst().orElseThrow();
        FundScreen.Candidate hotB = b.stream().filter(c -> c.schemeCode().equals("HOT")).findFirst().orElseThrow();
        assertThat(hotA.composite()).isEqualTo(hotB.composite());
        assertThat(FundScreen.best(a, 5)).extracting(FundScreen.Candidate::schemeCode).doesNotContain("HOT");
        assertThat(hotA.lenses()).contains("AVOID");
        assertThat(hotA.redFlags()).extracting(StockScreen.RedFlag::code).contains("PERSISTENT_UNDERPERFORMANCE");
    }

    @Test
    @DisplayName("Funds: category leaders are buy-rated and at the top of their own category")
    void fundLeaders() {
        List<FundScreen.Candidate> out = FundScreen.screen("Equity Scheme - Flexi Cap Fund", category(20), Horizon.LONG, TODAY);
        List<FundScreen.Candidate> leaders = out.stream().filter(c -> c.lenses().contains("CATEGORY_LEADERS")).toList();
        assertThat(leaders).isNotEmpty();
        leaders.forEach(c -> assertThat(c.recommendation().isBuy()).isTrue());
        assertThat(out).allMatch(c -> c.category().equals("Equity Scheme - Flexi Cap Fund"));
        assertThat(out).noneMatch(c -> c.lenses().contains("LOW_COST"));
    }

    @Test
    @DisplayName("Index funds are compared only with funds tracking the same index")
    void indexLens() {
        List<PeerMetrics> p = new ArrayList<>();
        double[] r3 = {14.0, 13.9, 13.5, 12.8};
        for (int i = 0; i < r3.length; i++) {
            p.add(new PeerMetrics("N" + i, "AMC" + i + " Nifty 50 Index Fund Direct Growth", m(12, r3[i], 14.0, 0.8, 1.1, 16, 12, 15)));
        }
        List<FundScreen.Candidate> out = FundScreen.screen("Other Scheme - Index Funds", p, Horizon.LONG, TODAY);
        FundScreen.Candidate best = out.stream().filter(c -> c.schemeCode().equals("N0")).findFirst().orElseThrow();
        FundScreen.Candidate worst = out.stream().filter(c -> c.schemeCode().equals("N3")).findFirst().orElseThrow();
        assertThat(best.lenses()).contains("INDEX");
        assertThat(worst.lenses()).doesNotContain("INDEX");
        assertThat(worst.trackingGapVsPeers()).isNegative();
    }
}
