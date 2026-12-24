package com.marketai.portfolio.util;

import com.marketai.market.entity.PriceHistory;
import com.marketai.portfolio.entity.Holding;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PortfolioRiskCalculatorTest {

    private static List<PriceHistory> series(String symbol, double start, double up, double down) {
        List<PriceHistory> out = new ArrayList<>();
        double px = start;
        LocalDate d = LocalDate.now().minusDays(60);
        for (int i = 0; i < 40; i++) {
            px *= 1 + (i % 2 == 0 ? up : down);
            out.add(PriceHistory.builder().symbol(symbol).date(d.plusDays(i)).close(BigDecimal.valueOf(px)).build());
        }
        return out;
    }

    private static Holding fund() {
        return Holding.builder().id(2L).symbol("PPFAS.MF").amfiSchemeCode("122639")
            .quantity(new BigDecimal("100")).averageCost(new BigDecimal("50")).currentPrice(new BigDecimal("60"))
            .priceAsOf(LocalDate.now()).build();
    }

    @Test
    void fundsWithStoredNavCountInVolatility() {
        Holding f = fund();
        var onlyFund = PortfolioRiskCalculator.compute(List.of(f), Map.of(), Map.of(),
            Map.of("PPFAS.MF", series("PPFAS.MF", 50, 0.01, -0.008)), List.of(),
            new BigDecimal("5000"), new BigDecimal("6000"));
        assertThat(onlyFund.volatility()).isNotNull().isPositive();
        assertThat(onlyFund.maxDrawdown()).isNotNull();
        assertThat(onlyFund.riskCoverage()).contains("1 fund").doesNotContain("left out");
    }

    @Test
    void aFundWithoutNavHistoryIsNamedAsLeftOut() {
        Holding stock = Holding.builder().id(1L).symbol("TCS.NS")
            .quantity(new BigDecimal("10")).averageCost(new BigDecimal("3000")).currentPrice(new BigDecimal("3500"))
            .priceAsOf(LocalDate.now()).build();
        var m = PortfolioRiskCalculator.compute(List.of(stock, fund()), Map.of(), Map.of(),
            Map.of("TCS.NS", series("TCS.NS", 3000, 0.012, -0.004)), List.of(),
            new BigDecimal("35000"), new BigDecimal("41000"));
        assertThat(m.volatility()).isNotNull();
        assertThat(m.riskCoverage()).contains("1 stock").contains("0 of 1 fund").contains("1 holding has no stored price or NAV history");
    }
}
