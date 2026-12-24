package com.marketai.decision.service;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.decision.Synth;
import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.PositionContext;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.scoring.FundBenchmarks;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.MfPerformanceService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FundDecisionPipelineTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final MfPerformanceService PERF = new MfPerformanceService(null);
    private static final DatedSeries NIFTY500 = Synth.series(TODAY, 8, 15000, 0.11, 0.16, 500);
    private static final FundBenchmarks.Benchmark BM = FundBenchmarks.forCategory(MfCategoryBucket.FLEXI_CAP);

    private static MfPerformanceMetrics metrics(DatedSeries nav) {
        List<MfNavHistory> rows = new ArrayList<>();
        for (int i = 0; i < nav.size(); i++) {
            rows.add(MfNavHistory.builder().schemeCode("S").date(nav.dates().get(i)).nav(BigDecimal.valueOf(nav.values().get(i))).build());
        }
        return PERF.computeFrom("S", rows);
    }

    /** Twelve flexi-cap peers that track the index with a spread of skill (−3%…+3.6% a year). */
    private static List<MfPerformanceMetrics> peers() {
        List<MfPerformanceMetrics> out = new ArrayList<>();
        for (int i = 0; i < 12; i++) out.add(metrics(Synth.follower(NIFTY500, 0.95, -0.03 + i * 0.006, 0.04, 1000 + i)));
        return out;
    }

    private static AmfiNavResult scheme(String name, DatedSeries nav) {
        return AmfiNavResult.builder().schemeCode("120000").schemeName(name).nav(BigDecimal.valueOf(nav.last()))
                .asOf(nav.lastDate()).category("Equity Scheme - Flexi Cap Fund").categoryBucket(MfCategoryBucket.FLEXI_CAP).build();
    }

    private static InvestmentDecision run(String name, DatedSeries nav, PositionContext pos, Horizon h) {
        return FundDecisionService.evaluate(scheme(name, nav), MfCategoryBucket.FLEXI_CAP, nav, metrics(nav), peers(),
                BM, NIFTY500, null, null, pos, h, false, TODAY);
    }

    @Test
    @DisplayName("Consistent category leader with lower downside → a buy-side call, verified data")
    void leader() {
        DatedSeries nav = Synth.follower(NIFTY500, 0.85, 0.06, 0.03, 42);
        InvestmentDecision d = run("Alpha Flexi Cap Fund - Direct Plan - Growth", nav, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getDataQuality()).isEqualTo(DataGrade.VERIFIED);
        assertThat(d.getRecommendation().isBuy()).isTrue();
        assertThat(d.getActionPlan().getEntry()).contains("SIP");
        assertThat(d.getActionPlan().getStopLoss()).contains("Not applicable");
    }

    @Test
    @DisplayName("A category laggard is not bought because of a strong last year")
    void laggardWithHotYear() {
        DatedSeries base = Synth.follower(NIFTY500, 1.0, -0.08, 0.04, 43);
        java.util.Map<LocalDate, Double> pts = new java.util.LinkedHashMap<>();
        LocalDate oneYearAgo = TODAY.minusYears(1);
        double boost = 1;
        for (int i = 0; i < base.size(); i++) {
            LocalDate d = base.dates().get(i);
            if (d.isAfter(oneYearAgo)) boost *= 1 + 0.25 / 252;
            pts.put(d, base.values().get(i) * boost);
        }
        DatedSeries nav = DatedSeries.of(pts);
        InvestmentDecision d = run("Momentum Flexi Cap Fund - Direct Plan - Growth", nav, PositionContext.notHeld(), Horizon.LONG);
        List<Double> peer1Y = peers().stream().map(p -> p.getReturn1Y().doubleValue()).sorted().toList();
        assertThat(metrics(nav).getReturn1Y().doubleValue() - peer1Y.get(peer1Y.size() / 2))
                .as("the last year really was hot relative to the category").isGreaterThan(10);
        assertThat(d.getRecommendation().isBuy()).isFalse();
    }

    @Test
    @DisplayName("Regular plan of a good fund → the Direct plan is named as the alternative")
    void regularPlan() {
        DatedSeries nav = Synth.follower(NIFTY500, 0.9, 0.03, 0.03, 44);
        InvestmentDecision d = run("Alpha Flexi Cap Fund - Regular Plan - Growth", nav,
                new PositionContext(true, 20.0, 1500L, 6.0, 10.0, null, null, null, null), Horizon.LONG);
        assertThat(d.getAlternative()).contains("Direct plan");
    }

    @Test
    @DisplayName("IDCW option → blocked: its NAV understates returns")
    void idcwBlocked() {
        DatedSeries nav = Synth.follower(NIFTY500, 0.9, 0.03, 0.03, 45);
        InvestmentDecision d = run("Alpha Flexi Cap Fund - Direct Plan - IDCW", nav, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
    }

    @Test
    @DisplayName("Young fund with under 3 years of NAVs → INSUFFICIENT DATA, not a call on 1-year returns")
    void youngFund() {
        DatedSeries nav = Synth.follower(NIFTY500, 0.9, 0.08, 0.03, 46).since(TODAY.minusYears(2));
        InvestmentDecision d = run("New Flexi Cap Fund - Direct Plan - Growth", nav, PositionContext.notHeld(), Horizon.LONG);
        assertThat(d.getRecommendation()).isEqualTo(Recommendation.INSUFFICIENT_DATA);
    }
}
