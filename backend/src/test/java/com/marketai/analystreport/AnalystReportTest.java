package com.marketai.analystreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmErrorCategory;
import com.marketai.ai.llm.LlmJsonParser;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.llm.LlmUnavailableException;
import com.marketai.decision.model.Confidence;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.model.Evidence;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.model.ScoreTrail;
import com.marketai.decision.news.NewsDigest;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.market.entity.PriceHistory;
import com.marketai.research.service.NumberGuard;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalystReportTest {

    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate RATING = LocalDate.of(2026, 12, 23);

    /* ───────────── inputs ───────────── */

    @Test
    void missingFieldsAreMarkedAndLedgered() {
        ReportInputs in = ReportInputs.build(decision(List.of()), fundamentals("Technology", "Software"), PriceStats.none());

        assertThat(row(in.snapshot(), "Interest coverage").value()).isNull();
        assertThat(row(in.snapshot(), "Pledged promoter shares").note()).isEqualTo(ReportInputs.NO_SHAREHOLDING);
        assertThat(row(in.trend(), "Share price 5-year CAGR").value()).isNull();
        assertThat(in.missingLedger()).anyMatch(s -> s.startsWith("Interest coverage"))
                .anyMatch(s -> s.startsWith("Revenue 5-year CAGR"))
                .anyMatch(s -> s.startsWith("Historical 5-year median P/E"));
        assertThat(in.context("X")).contains("Interest coverage (EBIT ÷ interest): " + AnalystReport.MISSING);
    }

    @Test
    void presentFieldsAreComputedNotDefaulted() {
        ReportInputs in = ReportInputs.build(decision(List.of()), fundamentals("Technology", "Software"), PriceStats.none());

        assertThat(row(in.snapshot(), "Revenue (trailing").value()).isEqualTo("₹1,000 Cr");
        assertThat(row(in.snapshot(), "Operating profit").value()).isEqualTo("₹200 Cr");
        assertThat(row(in.snapshot(), "Net debt").value()).isEqualTo("₹300 Cr");
        assertThat(row(in.snapshot(), "Debt-to-equity").value()).isEqualTo("0.40");
        // operating cash flow ₹150 Cr ÷ net profit ₹100 Cr
        assertThat(row(in.snapshot(), "Operating cash flow ÷ net profit").value()).isEqualTo("1.50");
    }

    @Test
    void lendersAreExemptFromLeverage() {
        ReportInputs in = ReportInputs.build(decision(List.of()), fundamentals("Financial Services", "Banks - Regional"), PriceStats.none());
        assertThat(row(in.snapshot(), "Debt-to-equity").value()).startsWith("Exempt");
        assertThat(in.missingLedger()).noneMatch(s -> s.startsWith("Debt-to-equity"));
    }

    @Test
    void newsAfterTheRatingDateIsExcluded() {
        ReportInputs in = ReportInputs.build(decision(List.of(
                event("Q3 results", RATING.minusDays(3)), event("Later filing", RATING.plusDays(1)))), null, PriceStats.none());
        assertThat(in.news()).extracting(AnalystReport.NewsItem::headline).containsExactly("Q3 results");
    }

    @Test
    void auditNamesFallbackAndCapsWithScope() {
        InvestmentDecision d = decision(List.of());
        d.setScoreTrail(new ScoreTrail(List.of(new ScoreTrail.Step("Fundamentals", 1.0, 0.30, 0.3, 1.0, "AVAILABLE", 3)),
                0.9, 1.0, "Composite ≥ 0.75 → BUY",
                List.of("BUY held at HOLD: confidence is LOW — capital is not added on thin evidence.",
                        "Already 12.0% of total assets (limit 10%) — do not add."), "HOLD", "snap-1"));
        AnalystReport.EngineAudit a = ReportInputs.build(d, null, PriceStats.none()).audit();

        assertThat(a.lowConfidenceFallback()).isTrue();
        assertThat(a.singleHoldingCap()).startsWith("Triggered");
        assertThat(a.sectorCap()).isEqualTo("Not triggered");
        assertThat(a.thematicCap()).isEqualTo("Not applicable");
        assertThat(a.capsBasis()).isEqualTo("Not evaluated");
        assertThat(a.capsScope()).contains("not evaluated");
        assertThat(a.checksPassed()).isEqualTo(1);
        assertThat(a.failedChecks()).containsExactly("Fundamentals fresh: older than a year");
    }

    @Test
    void priceStatsNeedTheFullWindow() {
        List<PriceHistory> six = bars(LocalDate.of(2020, 12, 1), RATING, 100, 200);
        PriceStats ps = PriceStats.compute(six, six);
        assertThat(ps.price5yCagr()).isNotNull().isPositive();
        assertThat(ps.adtvCrore()).isNotNull();

        List<PriceHistory> two = bars(RATING.minusYears(2), RATING, 100, 200);
        PriceStats short_ = PriceStats.compute(two, two);
        assertThat(short_.price5yCagr()).isNull();
        assertThat(short_.maxDrawdown5y()).isNull();
    }

    @Test
    void auditShowsLookThroughBasisAndDisclosures() {
        InvestmentDecision d = decision(List.of());
        d.setConcentration(new com.marketai.decision.model.Concentration(com.marketai.decision.model.Concentration.LOOK_THROUGH_PARTIAL,
                11.0, 6.0, 5.0, 50.0, 50.0, "Financial Services", "ISIN",
                List.of(new com.marketai.decision.model.Concentration.Disclosure("100001", "Fund A", "2026-11-30", "USED", 50.0),
                        new com.marketai.decision.model.Concentration.Disclosure("200002", "Fund B", "2026-09-30", "STALE", 30.0)),
                List.of("LOOKTHROUGH_PARTIAL: Fund B (200002)'s latest disclosure is dated 2026-09-30, 85 days old (limit 45), so its underlying stocks are not counted (direct-only for this fund).")));
        AnalystReport.EngineAudit a = ReportInputs.build(d, null, PriceStats.none()).audit();

        assertThat(a.capsBasis()).isEqualTo("Look-through (partial)");
        assertThat(a.capsScope()).contains("11.0% of total assets").contains("through funds 5.0%");
        assertThat(a.capsDisclosures()).containsExactly("Fund A (100001): disclosure of 2026-11-30 used",
                "Fund B (200002): disclosure of 2026-09-30 is too old — not used");
        assertThat(a.capsWarnings()).singleElement().asString().startsWith("LOOKTHROUGH_PARTIAL");
        // the figures in the audit may be repeated by the narrative without being masked
        ReportValidator v = new ReportValidator(ReportInputs.build(d, null, PriceStats.none()));
        var r = v.validate(json("{\"executiveVerdict\":{\"text\":\"Single-stock exposure is 11.0% of total assets, 5.0% through funds; Fund B's 85-day-old disclosure was not used.\",\"evidence\":[]}}"));
        assertThat(r.removed()).isEmpty();
    }

    /* ───────────── validator ───────────── */

    @Test
    void aDifferentRatingIsRejected() {
        ReportValidator v = new ReportValidator(inputs());
        assertThatThrownBy(() -> v.validate(json("{\"executiveVerdict\":{\"text\":\"We see this as a BUY.\",\"evidence\":[]}}")))
                .isInstanceOf(ReportValidator.Rejected.class).hasMessageContaining("BUY");
        assertThatThrownBy(() -> v.validate(json("{\"executiveVerdict\":{\"text\":\"We recommend patience.\",\"evidence\":[]}}")))
                .isInstanceOf(ReportValidator.Rejected.class);
    }

    @Test
    void theEnginesOwnWordsAreAllowed() {
        ReportValidator v = new ReportValidator(inputs());
        var r = v.validate(json("{\"executiveVerdict\":{\"text\":\"The engine rates it HOLD; the HOLD_BACK_RISK items are noted.\",\"evidence\":[\"S1\",\"Z9\"]}}"));
        assertThat(r.narrative().executiveVerdict().evidence()).containsExactly("S1");
    }

    @Test
    void unknownFiguresAreMaskedAndUnknownItemsDropped() {
        ReportValidator v = new ReportValidator(inputs());
        var r = v.validate(json("""
                {"executiveVerdict":{"text":"Revenue was ₹1,000 Cr and margins may reach 47%.","evidence":["S1"]},
                 "news":[{"id":"N1","classification":"HOLD_BACK_RISK","text":"Results were weak."},
                         {"id":"N7","classification":"HOLD_BACK_RISK","text":"Invented."},
                         {"id":"N1","classification":"BULLISH","text":"Bad class."}],
                 "pillars":[{"name":"Fundamentals","text":"Solid.","evidence":["S1"]},{"name":"Made up","text":"x"}]}
                """));
        assertThat(r.narrative().executiveVerdict().text()).contains("₹1,000 Cr").contains(NumberGuard.MARKER).doesNotContain("47%");
        assertThat(r.removed()).contains("47%");
        assertThat(r.news()).containsOnlyKeys("N1");
        assertThat(r.news().get("N1").classification()).isEqualTo("HOLD_BACK_RISK");
        assertThat(r.pillars()).containsOnlyKeys("Fundamentals");
    }

    /* ───────────── service ───────────── */

    @Test
    void unavailableModelStillReturnsTheEngineSheet() {
        LlmService llm = mock(LlmService.class);
        when(llm.complete(any(), any(), any())).thenThrow(new LlmUnavailableException(LlmErrorCategory.PROVIDER_ERROR, "down"));
        AnalystReportService s = new AnalystReportService(null, null, null, llm, new LlmJsonParser(M));

        AnalystReport r = s.report(1L, decision(List.of()), inputs(), false);
        assertThat(r.status()).isEqualTo("UNAVAILABLE");
        assertThat(r.narrative()).isNull();
        assertThat(r.audit().rating()).isEqualTo("HOLD");
        assertThat(r.snapshot()).isNotEmpty();
    }

    @Test
    void aRejectedNarrativeIsRetriedOnceThenDropped() {
        LlmService llm = mock(LlmService.class);
        LlmCompletion c = LlmCompletion.builder().text("{\"executiveVerdict\":{\"text\":\"Upgrade to STRONG BUY.\",\"evidence\":[]}}").build();
        when(llm.complete(any(), any(), any())).thenReturn(c);
        AnalystReportService s = new AnalystReportService(null, null, null, llm, new LlmJsonParser(M));

        AnalystReport r = s.report(1L, decision(List.of()), inputs(), false);
        verify(llm, times(2)).complete(any(), any(), any());
        assertThat(r.status()).isEqualTo("UNAVAILABLE");
        assertThat(r.statusReason()).contains("rejected twice");
    }

    @Test
    void aValidNarrativeIsCachedPerSnapshot() {
        LlmService llm = mock(LlmService.class);
        LlmCompletion c = LlmCompletion.builder().text("{\"executiveVerdict\":{\"text\":\"The engine rates it HOLD.\",\"evidence\":[\"S1\"]}}").build();
        when(llm.complete(any(), any(), any())).thenReturn(c);
        AnalystReportService s = new AnalystReportService(null, null, null, llm, new LlmJsonParser(M));

        assertThat(s.report(1L, decision(List.of()), inputs(), false).status()).isEqualTo("OK");
        s.report(1L, decision(List.of()), inputs(), false);
        verify(llm, times(1)).complete(any(), any(), any());
        s.report(1L, decision(List.of()), inputs(), true);
        verify(llm, times(2)).complete(any(), any(), any());
    }

    /* ───────────── fixtures ───────────── */

    private static ReportInputs inputs() {
        return ReportInputs.build(decision(List.of(event("Q3 results", RATING.minusDays(3)))),
                fundamentals("Technology", "Software"), PriceStats.none());
    }

    private static InvestmentDecision decision(List<NewsIntelligence.MarketEvent> events) {
        return InvestmentDecision.builder()
                .instrumentType("STOCK").symbol("ABC").name("ABC Ltd").priceDate(RATING.toString())
                .generatedAt(Instant.parse("2026-12-23T12:00:00Z"))
                .recommendation(Recommendation.HOLD).confidence(Confidence.MEDIUM)
                .horizon(Horizon.LONG).horizonLabel(Horizon.LONG.label()).compositeScore(0.2)
                .summary("Mixed evidence.")
                .dimensions(List.of(new Dimension("Fundamentals", 0.5, 1.0, Dimension.Status.AVAILABLE, List.of("ROE is healthy."),
                        List.of(new Evidence(Evidence.Kind.FACT, "ROE", "18.0%", "Yahoo", null, null)))))
                .scoreTrail(new ScoreTrail(List.of(new ScoreTrail.Step("Fundamentals", 0.5, 0.30, 0.15, 1.0, "AVAILABLE", 3)),
                        0.2, 1.0, "−0.25 < composite < 0.75 → HOLD", List.of(), "HOLD", "snap-1"))
                .qualityChecks(List.of(new QualityCheck("Price fresh", true, true, null),
                        new QualityCheck("Fundamentals fresh", false, false, "older than a year")))
                .dataGaps(List.of())
                .news(new NewsDigest(events, List.of(), List.of(), 0, 0, 0, 0, Instant.now(), "test"))
                .build();
    }

    private static StockFundamentals fundamentals(String sector, String industry) {
        return new StockFundamentals(500.0, 20.0, 25.0, 4.0, 0.18, 0.40, 0.12, 0.10, 0.10, 0.20,
                1e10, 2.5e9, 1.5e9, 1.0e9, 5e9, 2e9, 1e11, 0.01, sector, industry,
                LocalDateTime.now(), LocalDate.of(2026, 9, 30), "Yahoo", List.of());
    }

    private static NewsIntelligence.MarketEvent event(String headline, LocalDate on) {
        return new NewsIntelligence.MarketEvent(headline, headline, "NSE", null, on.atTime(10, 0), Instant.now(), "RESULTS",
                "HIGH", "NEGATIVE", "NEGATIVE", "SHORT", true, "OFFICIAL", 1, true, List.of());
    }

    private static List<PriceHistory> bars(LocalDate from, LocalDate to, double start, double end) {
        List<PriceHistory> out = new ArrayList<>();
        long days = to.toEpochDay() - from.toEpochDay();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            double v = start + (end - start) * (d.toEpochDay() - from.toEpochDay()) / days;
            out.add(PriceHistory.builder().date(d).close(BigDecimal.valueOf(v)).volume(1_000_000L).build());
        }
        return out;
    }

    private static AnalystReport.Row row(List<AnalystReport.Row> rows, String prefix) {
        return rows.stream().filter(r -> r.label().startsWith(prefix)).findFirst().orElseThrow();
    }

    private static JsonNode json(String s) {
        try {
            return M.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
