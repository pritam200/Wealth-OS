package com.marketai.research.service;

import com.marketai.verdict.StockVerdicts;
import com.marketai.research.model.QuantAssessment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResearchDecisionQuantTest {

    private final StockVerdicts verdicts = mock(StockVerdicts.class);
    private final ResearchContextBuilder builder = builder(verdicts);

    @SuppressWarnings("unchecked")
    private static ResearchContextBuilder builder(StockVerdicts svc) {
        ResearchContextBuilder b = new ResearchContextBuilder(null, null, null, null, null, null, null, null, null);
        ObjectProvider<StockVerdicts> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(svc);
        ReflectionTestUtils.setField(b, "verdicts", p);
        return b;
    }

    private static QuantAssessment signal(String rating, boolean validated, Integer hit) {
        return new QuantAssessment(rating, rating, validated, hit, "rule record", "UPTREND", null, List.of(), null, "OK", "2026-12-22",
                validated ? "Validated " + rating + " call." : "No validated directional edge.");
    }

    private void decide(String rec, boolean buy, boolean sell) {
        when(verdicts.forSymbol("TCS.NS")).thenReturn(Optional.of(
                new StockVerdicts.Verdict(rec, rec.replace('_', ' '), "MEDIUM", "Summary text.", buy, sell)));
    }

    @Test
    @DisplayName("Research is checked against the decision engine's call, with the signal rule kept as evidence")
    void usesTheDecision() {
        decide("STRONG_BUY", true, false);
        QuantAssessment q = builder.withDecision(signal("NO_ACTIONABLE_SIGNAL", false, null), "TCS.NS");
        assertThat(q.rating()).isEqualTo("BUY");
        assertThat(q.validated()).isTrue();
        assertThat(q.hitRatePct()).isNull();
        assertThat(q.summary()).startsWith("Decision engine: STRONG BUY (medium confidence)").contains("Signal rule: No validated");

        decide("AVOID", false, false);
        QuantAssessment avoid = builder.withDecision(signal("SELL", true, 64), "TCS.NS");
        assertThat(avoid.rating()).isEqualTo("SELL");
        assertThat(avoid.hitRatePct()).isEqualTo(64);
    }

    @Test
    @DisplayName("A decision engine HOLD is no directional call, even when the signal rule reads BUY")
    void holdIsNoCall() {
        decide("HOLD", false, false);
        QuantAssessment q = builder.withDecision(signal("BUY", true, 64), "TCS.NS");
        assertThat(q.rating()).isEqualTo("NO_ACTIONABLE_SIGNAL");
        assertThat(q.validated()).isFalse();
    }

    @Test
    @DisplayName("Unusable price data, or no decision, leaves the signal-only view untouched")
    void fallsBack() {
        QuantAssessment stale = signal("STALE_DATA", false, null);
        assertThat(builder.withDecision(stale, "TCS.NS")).isSameAs(stale);
        when(verdicts.forSymbol("TCS.NS")).thenReturn(Optional.empty());
        QuantAssessment none = signal("NO_ACTIONABLE_SIGNAL", false, null);
        assertThat(builder.withDecision(none, "TCS.NS")).isSameAs(none);
    }
}
