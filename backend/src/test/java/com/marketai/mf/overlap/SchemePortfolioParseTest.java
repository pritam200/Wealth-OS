package com.marketai.mf.overlap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchemePortfolioParseTest {

    @Test
    @DisplayName("Finds the header under a title block, keeps ISIN rows, skips cash/TREPS, adds split rows")
    void parsesDisclosure() {
        String csv = """
                ABC Flexi Cap Fund
                Monthly Portfolio Statement as on 30-Nov-2026
                Name of the Instrument,ISIN,Industry / Rating,Quantity,Market value (Rs. Lakhs),% to NAV
                HDFC Bank Limited,INE040A01034,Banks,"1,20,000",2100.5,8.25%
                Reliance Industries Limited,INE002A01018,Petroleum Products,90000,1800,7.10
                Reliance Industries Limited,INE002A01018,Petroleum Products,1000,20,0.10
                TREPS,,,,500,2.00
                Net Receivables / (Payables),,,,-20,-0.10
                """;
        SchemePortfolioService.Parsed p = SchemePortfolioService.parse(csv);
        assertThat(p.error()).isNull();
        assertThat(p.holdings()).hasSize(2);
        assertThat(p.holdings().get(1).pctToNav()).isEqualByComparingTo("7.20");
        assertThat(p.holdings().get(0).industry()).isEqualTo("Banks");
        assertThat(p.skipped()).anyMatch(s -> s.contains("TREPS"));
    }

    @Test
    @DisplayName("Rejects files it cannot read safely rather than guessing")
    void rejects() {
        assertThat(SchemePortfolioService.parse("a,b,c\n1,2,3").error()).contains("header");
        StringBuilder over = new StringBuilder("ISIN,% to NAV\n");
        for (int i = 0; i < 12; i++) over.append(String.format("INE0%02dA01018,10\n", i));
        assertThat(SchemePortfolioService.parse(over.toString()).error()).contains("more than 100%");
        StringBuilder frac = new StringBuilder("ISIN,% to NAV\n");
        for (int i = 0; i < 12; i++) frac.append(String.format("INE0%02dA01018,0.08\n", i));
        assertThat(SchemePortfolioService.parse(frac.toString()).error()).contains("fractions");
    }

    @Test
    @DisplayName("Overlap on parsed disclosures uses Σ min(weight) matched by ISIN")
    void overlapFromParsed() {
        var a = SchemePortfolioService.parse("ISIN,% to NAV\nINE040A01034,8\nINE002A01018,6\nINE009A01021,4\n").holdings();
        var b = SchemePortfolioService.parse("ISIN,% to NAV\nINE040A01034,5\nINE002A01018,9\nINE467B01029,7\n").holdings();
        var r = new OverlapCalculator().overlap(a, b, java.time.LocalDate.of(2026, 11, 30), java.time.LocalDate.of(2026, 12, 10));
        assertThat(r.overlapPercent()).isEqualByComparingTo("11");
        assertThat(r.isStale()).isFalse();
    }
}
