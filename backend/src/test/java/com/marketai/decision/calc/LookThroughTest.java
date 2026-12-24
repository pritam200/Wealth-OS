package com.marketai.decision.calc;

import com.marketai.decision.model.Concentration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LookThroughTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
    private static final String HDFC = "INE040A01034";
    private static final String ICICI = "INE090A01021";
    private static final String INFY = "INE009A01021";
    private static final String BOND = "INE040A08BB1";

    /** ₹1,000 of assets: ₹60 of HDFC Bank direct; direct stocks ₹100 Financials, ₹100 Technology. */
    private static Map<String, Double> directSectors() {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("Financial Services", 100.0);
        m.put("Technology", 100.0);
        return m;
    }

    private static LookThrough.Fund fund(String code, double value, LocalDate asOf) {
        return new LookThrough.Fund(code, "Fund " + code, value, asOf, List.of(
                new LookThrough.Line(HDFC, "HDFC Bank Ltd.", "Banks", 10),
                new LookThrough.Line(ICICI, "ICICI Bank Limited", "Banks", 10),
                new LookThrough.Line(INFY, "Infosys Limited", "IT - Software", 20),
                new LookThrough.Line(BOND, "HDFC Bank NCD", "CRISIL AAA", 30)));
    }

    private static Concentration run(String isin, String name, List<LookThrough.Fund> funds) {
        return LookThrough.compute(isin, name, "Financial Services", 60, directSectors(), 1000.0, funds, TODAY);
    }

    @Test
    @DisplayName("No funds held → direct-only, with nothing to look through")
    void directOnly() {
        Concentration c = run(HDFC, null, List.of());
        assertThat(c.basis()).isEqualTo(Concentration.DIRECT_ONLY);
        assertThat(c.singleStockPctOfAssets()).isEqualTo(6.0);
        assertThat(c.sectorPctOfEquity()).isEqualTo(50.0);
        assertThat(c.warnings()).isEmpty();
    }

    @Test
    @DisplayName("A fresh disclosure adds the stock and its sector held through the fund; debt rows are not stocks")
    void lookThrough() {
        Concentration c = run(HDFC, null, List.of(fund("100001", 500, TODAY.minusDays(30))));
        assertThat(c.basis()).isEqualTo(Concentration.LOOK_THROUGH);
        assertThat(c.matchedBy()).isEqualTo("ISIN");
        // ₹500 × 10% = ₹50 through the fund, plus ₹60 direct, of ₹1,000
        assertThat(c.viaFundsPctOfAssets()).isEqualTo(5.0);
        assertThat(c.singleStockPctOfAssets()).isEqualTo(11.0);
        // Financials: ₹100 direct + ₹100 via banks; stocks: ₹200 direct + ₹200 fund equity (the ₹150 bond is excluded)
        assertThat(c.sectorPctOfEquity()).isEqualTo(50.0);
        assertThat(c.disclosures()).singleElement().satisfies(d -> {
            assertThat(d.status()).isEqualTo("USED");
            assertThat(d.asOf()).isEqualTo(TODAY.minusDays(30).toString());
        });
    }

    @Test
    @DisplayName("A disclosure older than 45 days is not used: direct-only fallback with LOOKTHROUGH_PARTIAL")
    void stale() {
        Concentration c = run(HDFC, null, List.of(fund("100001", 500, TODAY.minusDays(46))));
        assertThat(c.basis()).isEqualTo(Concentration.DIRECT_ONLY_FALLBACK);
        assertThat(c.singleStockPctOfAssets()).isEqualTo(6.0);
        assertThat(c.viaFundsPctOfAssets()).isNull();
        assertThat(c.warnings()).singleElement().asString().startsWith("LOOKTHROUGH_PARTIAL").contains("46 days old");
    }

    @Test
    @DisplayName("One fund used, one without a disclosure → partial look-through, the missing one named")
    void partial() {
        LookThrough.Fund missing = new LookThrough.Fund("200002", "Other Fund", 300, null, List.of());
        Concentration c = run(HDFC, null, List.of(fund("100001", 500, TODAY.minusDays(10)), missing));
        assertThat(c.basis()).isEqualTo(Concentration.LOOK_THROUGH_PARTIAL);
        assertThat(c.singleStockPctOfAssets()).isEqualTo(11.0);
        assertThat(c.warnings()).anyMatch(w -> w.startsWith("LOOKTHROUGH_PARTIAL") && w.contains("Other Fund") && w.contains("no portfolio disclosure"));
    }

    @Test
    @DisplayName("Without an ISIN, only an exact normalised name match counts")
    void nameMatch() {
        Concentration byName = run(null, "HDFC Bank Limited", List.of(fund("100001", 500, TODAY.minusDays(10))));
        assertThat(byName.matchedBy()).isEqualTo("NAME");
        assertThat(byName.viaFundsPctOfAssets()).isEqualTo(5.0);

        Concentration unknown = run(null, "HDFC Bank Financial", List.of(fund("100001", 500, TODAY.minusDays(10))));
        assertThat(unknown.matchedBy()).isNull();
        assertThat(unknown.basis()).isEqualTo(Concentration.LOOK_THROUGH_PARTIAL);
        assertThat(unknown.viaFundsPctOfAssets()).isNull();
        assertThat(unknown.singleStockPctOfAssets()).isEqualTo(6.0);
        assertThat(unknown.warnings()).anyMatch(w -> w.contains("ISIN is not on record"));
    }

    @Test
    @DisplayName("Unknown total assets → no percentages at all, rather than zeros")
    void unknownAssets() {
        assertThat(LookThrough.compute(HDFC, null, "Financial Services", 60, directSectors(), null, List.of(), TODAY)).isNull();
    }

    @Test
    void industryMapping() {
        assertThat(LookThrough.sectorOf("Banks")).isEqualTo("Financial Services");
        assertThat(LookThrough.sectorOf("IT - Software")).isEqualTo("Technology");
        assertThat(LookThrough.sectorOf("Gas")).isEqualTo("Utilities");
        assertThat(LookThrough.sectorOf("Petroleum Products")).isEqualTo("Energy");
        assertThat(LookThrough.sectorOf("Agricultural, Commercial & Construction Vehicles")).isEqualTo("Industrials");
        assertThat(LookThrough.sectorOf("CRISIL AAA")).isNull();
        assertThat(LookThrough.equity(HDFC)).isTrue();
        assertThat(LookThrough.equity(BOND)).isFalse();
    }
}
