package com.marketai.decision.history;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class RecommendationHistoryEvaluateTest {

    private static RecommendationRecord rec(String call, LocalDate on) {
        return RecommendationRecord.builder().id(1L).symbol("X").instrumentType("STOCK").recommendation(call)
                .confidence("MEDIUM").horizon("LONG").price(new BigDecimal("100")).benchmarkLevel(new BigDecimal("20000"))
                .benchmarkSymbol("^NSEI").createdAt(on.atStartOfDay()).build();
    }

    @Test
    void buyThatBeatTheBenchmarkIsCorrect() {
        var o = RecommendationHistoryService.evaluate(rec("BUY", LocalDate.of(2026, 1, 1)), 130.0, 22000.0, "BUY", LocalDate.of(2026, 12, 1));
        assertThat(o.returnPct()).isEqualTo(30.0);
        assertThat(o.benchmarkReturnPct()).isEqualTo(10.0);
        assertThat(o.excessPct()).isEqualTo(20.0);
        assertThat(o.verdict()).isEqualTo("CORRECT");
        assertThat(o.thesisStillValid()).isTrue();
    }

    @Test
    void sellIsJudgedOnUnderperformanceAndThesisChangeIsShown() {
        var o = RecommendationHistoryService.evaluate(rec("SELL", LocalDate.of(2026, 1, 1)), 120.0, 22000.0, "BUY", LocalDate.of(2026, 12, 1));
        assertThat(o.verdict()).isEqualTo("INCORRECT");
        assertThat(o.thesisStillValid()).isFalse();
    }

    @Test
    void tooEarlyAndNoCallAreNotScored() {
        assertThat(RecommendationHistoryService.evaluate(rec("BUY", LocalDate.of(2026, 11, 20)), 130.0, 22000.0, null, LocalDate.of(2026, 12, 1)).verdict())
                .isEqualTo("TOO_EARLY");
        assertThat(RecommendationHistoryService.evaluate(rec("INSUFFICIENT_DATA", LocalDate.of(2026, 1, 1)), 130.0, 22000.0, null, LocalDate.of(2026, 12, 1)).verdict())
                .isEqualTo("NO_CALL");
    }

    @Test
    void recordCreatedAtIsKept() {
        LocalDateTime t = LocalDate.of(2026, 1, 1).atStartOfDay();
        assertThat(rec("HOLD", LocalDate.of(2026, 1, 1)).getCreatedAt()).isEqualTo(t);
    }
}
