package com.marketai.decision.scoring;

import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.decision.calc.FundRiskMetrics;
import com.marketai.decision.model.Dimension;
import com.marketai.mf.dto.MfPerformanceMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FundScorerTest {

    static MfPerformanceMetrics m(double r1, Double r3, Double r5, Double sharpe, Double sortino, Double dd3, Double roll3) {
        return MfPerformanceMetrics.builder()
                .return1Y(bd(r1)).return3YCagr(bd(r3)).return5YCagr(bd(r5))
                .sharpeRatio(bd(sharpe)).sortinoRatio(bd(sortino)).maxDrawdown3YPercent(bd(dd3))
                .rolling3YAvg(bd(roll3)).rolling3YMin(roll3 == null ? null : bd(roll3 - 6))
                .riskWindow(r3 != null ? "3Y" : "1Y").observationCount(1500).build();
    }

    static BigDecimal bd(Double v) {
        return v == null ? null : BigDecimal.valueOf(v);
    }

    /** Twelve peers spread evenly: 3Y CAGR 10…21%, Sharpe 0.4…1.5, drawdown 30…19%. */
    static List<MfPerformanceMetrics> peers() {
        List<MfPerformanceMetrics> p = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            p.add(m(15.0, 10.0 + i, 11.0 + i, 0.4 + i * 0.1, 0.6 + i * 0.15, 30.0 - i, 10.0 + i));
        }
        return p;
    }

    static FundScorer.FundInputs inputs(MfPerformanceMetrics own, boolean direct) {
        return new FundScorer.FundInputs("X Flexi Cap Fund - Direct Plan - Growth", MfCategoryBucket.FLEXI_CAP, direct,
                own, peers(), null, null, null, null, null);
    }

    @Test
    @DisplayName("A hot 1-year return cannot rescue a fund that lags its category over 3 and 5 years")
    void noReturnChasing() {
        MfPerformanceMetrics hot = m(48.0, 10.5, 11.5, 0.45, 0.65, 29.0, 10.5);
        Dimension perf = FundScorer.performance(inputs(hot, true));
        assertThat(perf.score()).isLessThan(0);
        assertThat(perf.findings()).anyMatch(s -> s.contains("1-year return 48.0% — shown for context, not scored"));
    }

    @Test
    void topQuartileOnRiskAdjustedBasisScoresPositive() {
        MfPerformanceMetrics strong = m(12.0, 21.5, 22.5, 1.6, 2.4, 18.0, 21.5);
        assertThat(FundScorer.riskAdjusted(inputs(strong, true)).score()).isGreaterThan(1.0);
        assertThat(FundScorer.performance(inputs(strong, true)).score()).isGreaterThan(1.0);
    }

    @Test
    @DisplayName("Too few peers → no rank, rather than a rank against a handful")
    void tooFewPeersIsMissing() {
        MfPerformanceMetrics own = m(12.0, 15.0, 16.0, 1.0, 1.5, 22.0, 15.0);
        FundScorer.FundInputs in = new FundScorer.FundInputs("X", MfCategoryBucket.MID_CAP, true, own,
                peers().subList(0, 5), null, null, null, null, null);
        assertThat(FundScorer.performance(in).usable()).isFalse();
    }

    @Test
    void regularPlanIsPenalisedOnCost() {
        MfPerformanceMetrics own = m(12.0, 15.0, 16.0, 1.0, 1.5, 22.0, 15.0);
        assertThat(FundScorer.cost(inputs(own, false)).score()).isLessThan(0);
        assertThat(FundScorer.cost(inputs(own, true)).score()).isGreaterThan(0);
    }

    @Test
    @DisplayName("Index funds are scored on tracking error, not on returns")
    void indexFundsUseTracking() {
        MfPerformanceMetrics own = m(12.0, 15.0, 16.0, 1.0, 1.5, 22.0, 15.0);
        FundRiskMetrics tight = new FundRiskMetrics(3, null, null, 750, 0.14, 0.15, 0.5, 0.7, 0.2, 0.13, 1.0, 0.0,
                100.0, 100.0, 0.003, 0.012, 0.999, 750);
        FundScorer.FundInputs in = new FundScorer.FundInputs("UTI Nifty 50 Index Fund - Direct Plan - Growth", MfCategoryBucket.INDEX, true,
                own, List.of(), null, null, null, tight, FundBenchmarks.trackedIndex("UTI Nifty 50 Index Fund"));
        List<Dimension> dims = FundScorer.score(in);
        assertThat(dims).extracting(Dimension::name).containsExactly(FundScorer.TRACKING, FundScorer.COST);
        assertThat(dims.get(0).score()).isGreaterThan(1.0);
    }

    @Test
    void benchmarkMappingIsCategorySpecific() {
        assertThat(FundBenchmarks.forCategory(MfCategoryBucket.MID_CAP).symbol()).isNotEqualTo(FundBenchmarks.forCategory(MfCategoryBucket.LARGE_CAP).symbol());
        assertThat(FundBenchmarks.forCategory(MfCategoryBucket.DEBT)).isNull();
        assertThat(FundBenchmarks.trackedIndex("ICICI Prudential Nifty Next 50 Index Fund").symbol()).isEqualTo("^NSMIDCP");
    }
}
