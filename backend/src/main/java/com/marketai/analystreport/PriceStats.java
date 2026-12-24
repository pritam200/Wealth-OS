package com.marketai.analystreport;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.calc.SeriesMath;
import com.marketai.market.entity.PriceHistory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-year price figures computed from stored daily bars. Each is null when the history does
 * not cover its window — never shortened to fit.
 *
 * @param adtvCrore mean of close × volume over the last 20 sessions, in ₹ crore; null without volumes
 */
public record PriceStats(LocalDate asOf, Double price5yCagr, Double benchmark5yCagr,
                         Double maxDrawdown5y, Double maxDrawdown3y, Double adtvCrore) {

    static final int ADTV_SESSIONS = 20;

    public static PriceStats none() {
        return new PriceStats(null, null, null, null, null, null);
    }

    public static PriceStats compute(List<PriceHistory> bars, List<PriceHistory> benchmark) {
        DatedSeries s = series(bars);
        if (s.isEmpty()) return none();
        LocalDate asOf = s.lastDate();
        return new PriceStats(asOf, cagr(s, asOf, 5), cagr(series(benchmark).upTo(asOf), asOf, 5),
                drawdown(s, asOf, 5), drawdown(s, asOf, 3), adtv(bars));
    }

    static Double cagr(DatedSeries s, LocalDate asOf, int years) {
        if (s.isEmpty() || !s.covers(years)) return null;
        LocalDate from = asOf.minusYears(years);
        Double start = s.valueOnOrBefore(from, 7);
        Double end = s.valueOnOrBefore(asOf, 7);
        if (start == null || end == null || start <= 0) return null;
        return SeriesMath.cagr(start, end, ChronoUnit.DAYS.between(from, asOf));
    }

    static Double drawdown(DatedSeries s, LocalDate asOf, int years) {
        if (!s.covers(years)) return null;
        return SeriesMath.maxDrawdown(s.since(asOf.minusYears(years)).values());
    }

    static Double adtv(List<PriceHistory> bars) {
        if (bars == null || bars.size() < ADTV_SESSIONS) return null;
        double sum = 0;
        for (PriceHistory b : bars.subList(bars.size() - ADTV_SESSIONS, bars.size())) {
            if (b.getClose() == null || b.getVolume() == null || b.getVolume() <= 0) return null;
            sum += b.getClose().doubleValue() * b.getVolume();
        }
        return sum / ADTV_SESSIONS / 1e7;
    }

    private static DatedSeries series(List<PriceHistory> bars) {
        if (bars == null || bars.isEmpty()) return DatedSeries.empty();
        Map<LocalDate, BigDecimal> m = new LinkedHashMap<>();
        for (PriceHistory b : bars) if (b.getClose() != null) m.put(b.getDate(), b.getClose());
        return DatedSeries.of(m);
    }
}
