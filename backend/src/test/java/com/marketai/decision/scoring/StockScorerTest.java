package com.marketai.decision.scoring;

import com.marketai.decision.Synth;
import com.marketai.decision.model.Dimension;
import com.marketai.market.dto.QuoteDto;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.marketai.decision.Synth.bd;
import static org.assertj.core.api.Assertions.assertThat;

class StockScorerTest {

    private static final LocalDate Q = LocalDate.of(2026, 9, 30);

    private static StockFundamentals f(QuoteDto q) {
        return StockFundamentals.from(q, q.getCurrentPrice().doubleValue());
    }

    @Test
    @DisplayName("A low P/E is never, on its own, scored as value")
    void lowPeIsNotAPositive() {
        QuoteDto cheap = Synth.healthyQuote(100, Q).eps(bd(100 / 6.0)).pe(bd(6)).earningsGrowth(null)
                .ebitda(null).build();
        Dimension v = StockScorer.valuation(f(cheap), 6.5);
        assertThat(v.usable()).isTrue();
        assertThat(v.score()).isLessThanOrEqualTo(0.0);
    }

    @Test
    void veryExpensiveStockScoresNegativeOnValuation() {
        QuoteDto rich = Synth.healthyQuote(1000, Q).eps(bd(1000 / 95.0)).pe(bd(95)).ebitda(bd(4e9)).build();
        assertThat(StockScorer.valuation(f(rich), 6.5).score()).isLessThan(-1.0);
    }

    @Test
    @DisplayName("Banks are not penalised for leverage and are valued on P/B, not EV/EBITDA")
    void financialsUseDifferentCriteria() {
        QuoteDto bank = Synth.healthyQuote(500, Q).sector("Financial Services").industry("Banks—Regional")
                .debtToEquity(bd(8)).pb(bd(1.4)).roe(bd(0.16)).build();
        Dimension fund = StockScorer.fundamentals(f(bank));
        assertThat(fund.findings()).anyMatch(s -> s.contains("not scored for a lender"));
        assertThat(fund.findings()).noneMatch(s -> s.startsWith("Debt/equity 8"));
        Dimension val = StockScorer.valuation(f(bank), 6.5);
        assertThat(val.findings()).anyMatch(s -> s.startsWith("P/B"));
        assertThat(val.findings()).noneMatch(s -> s.startsWith("EV/EBITDA"));
    }

    @Test
    @DisplayName("Implausible provider values are dropped and reported, not scored")
    void anomaliesAreDropped() {
        QuoteDto bad = Synth.healthyQuote(100, Q).roe(bd(9.0)).build();
        StockFundamentals sf = f(bad);
        assertThat(sf.roe()).isNull();
        assertThat(sf.anomalies()).anyMatch(s -> s.startsWith("ROE"));
    }

    @Test
    @DisplayName("Data the app has no source for lowers coverage instead of being assumed")
    void missingSourcesAreGaps() {
        Dimension d = StockScorer.fundamentals(f(Synth.healthyQuote(100, Q).build()));
        assertThat(d.status()).isEqualTo(Dimension.Status.PARTIAL);
        assertThat(d.coverage()).isLessThan(1.0);
        assertThat(d.findings()).anyMatch(s -> s.contains("promoter holding and pledging"));
        assertThat(d.findings()).anyMatch(s -> s.contains("ROCE"));
    }

    @Test
    void lossMakerIsPenalised() {
        QuoteDto loss = Synth.healthyQuote(100, Q).eps(bd(-4)).pe(null).profitMargin(bd(-0.08)).build();
        assertThat(StockScorer.fundamentals(f(loss)).score()).isLessThan(0.5);
        assertThat(StockScorer.valuation(f(loss), 6.5).findings()).anyMatch(s -> s.startsWith("Loss-making"));
    }

    @Test
    void noFundamentalsIsMissingNotNeutral() {
        assertThat(StockScorer.fundamentals(null).usable()).isFalse();
        assertThat(StockScorer.technical(null).usable()).isFalse();
    }
}
