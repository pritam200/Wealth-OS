package com.marketai.market.valuation;

import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
public class ValuationBandService {

    static final String ROCE_UNAVAILABLE =
        "UNAVAILABLE: EBIT and capital employed are not stored, so ROCE is not computed.";
    static final String PE_BAND_UNAVAILABLE =
        "UNAVAILABLE: historical EPS is not stored, so a historical P/E band cannot be built. The band shown is the price range.";
    private static final int YEARS = 5;

    private final PriceHistoryRepository priceHistoryRepo;

    @Transactional(readOnly = true)
    public StockValuation valuation(String symbol) {
        String sym = symbol.trim().toUpperCase(java.util.Locale.ROOT);
        LocalDate today = LocalDate.now();
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        for (PriceHistory bar : priceHistoryRepo.findDailyBySymbolsAndDateBetween(Set.of(sym), today.minusYears(YEARS), today)) {
            if (bar.getDate() != null && bar.getClose() != null && bar.getClose().signum() > 0) {
                closes.put(bar.getDate(), bar.getClose());
            }
        }
        List<String> notes = new ArrayList<>();
        StockValuation.PriceBand band = closes.isEmpty() ? null : band(closes);
        if (band == null) notes.add("No daily closes are stored for " + sym + " in the last " + YEARS + " years.");
        return StockValuation.builder()
            .symbol(sym)
            .roce(null).roceStatus(ROCE_UNAVAILABLE)
            .fiveYearPriceBand(band)
            .peBandStatus(PE_BAND_UNAVAILABLE)
            .notes(notes)
            .build();
    }

    static StockValuation.PriceBand band(TreeMap<LocalDate, BigDecimal> closes) {
        List<BigDecimal> sorted = new ArrayList<>(closes.values());
        sorted.sort(null);
        int n = sorted.size();
        BigDecimal median = n % 2 == 1
            ? sorted.get(n / 2)
            : sorted.get(n / 2 - 1).add(sorted.get(n / 2)).divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP);
        BigDecimal last = closes.lastEntry().getValue();
        long atOrBelow = sorted.stream().filter(c -> c.compareTo(last) <= 0).count();
        return StockValuation.PriceBand.builder()
            .from(closes.firstKey()).to(closes.lastKey()).observations(n)
            .low(sorted.get(0)).median(median).high(sorted.get(n - 1))
            .lastClose(last)
            .lastClosePercentile(BigDecimal.valueOf(atOrBelow * 100.0 / n).setScale(1, RoundingMode.HALF_UP))
            .build();
    }
}
