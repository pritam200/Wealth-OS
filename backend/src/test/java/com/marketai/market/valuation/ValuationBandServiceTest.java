package com.marketai.market.valuation;

import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ValuationBandServiceTest {

    @Test
    @DisplayName("the five-year band gives the range, median and where the last close sits; ROCE and P/E bands say why they are missing")
    void bandAndUnavailableStates() {
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        LocalDate d = LocalDate.of(2021, 1, 4);
        for (int i = 1; i <= 5; i++) closes.put(d.plusDays(i), BigDecimal.valueOf(i * 100L));

        StockValuation.PriceBand band = ValuationBandService.band(closes);
        assertThat(band.getLow()).isEqualByComparingTo("100");
        assertThat(band.getHigh()).isEqualByComparingTo("500");
        assertThat(band.getMedian()).isEqualByComparingTo("300");
        assertThat(band.getLastClose()).isEqualByComparingTo("500");
        assertThat(band.getLastClosePercentile()).isEqualByComparingTo("100.0");
        assertThat(band.getObservations()).isEqualTo(5);

        PriceHistoryRepository repo = mock(PriceHistoryRepository.class);
        when(repo.findDailyBySymbolsAndDateBetween(any(), any(), any())).thenReturn(List.of(
            PriceHistory.builder().symbol("INFY.NS").date(LocalDate.of(2026, 1, 2)).close(new BigDecimal("1500")).build()));
        StockValuation v = new ValuationBandService(repo).valuation("infy.ns");
        assertThat(v.getRoce()).isNull();
        assertThat(v.getRoceStatus()).startsWith("UNAVAILABLE");
        assertThat(v.getPeBandStatus()).startsWith("UNAVAILABLE");
        assertThat(v.getFiveYearPriceBand().getObservations()).isEqualTo(1);
    }
}
