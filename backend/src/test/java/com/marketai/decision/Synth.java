package com.marketai.decision;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.market.dto.QuoteDto;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Deterministic synthetic market data for engine tests. */
public final class Synth {

    private Synth() {}

    /**
     * Weekday series ending on {@code end}, {@code years} long, with annual drift and volatility
     * (fractions) and a fixed seed, so every run sees the same numbers.
     */
    public static DatedSeries series(LocalDate end, double years, double start, double drift, double vol, long seed) {
        return DatedSeries.of(points(end, years, start, drift, vol, seed));
    }

    public static Map<LocalDate, Double> points(LocalDate end, double years, double start, double drift, double vol, long seed) {
        Random r = new Random(seed);
        List<LocalDate> days = weekdays(end.minusDays(Math.round(years * 365.25)), end);
        Map<LocalDate, Double> out = new LinkedHashMap<>();
        double dt = 1 / 252d, v = start;
        for (LocalDate d : days) {
            out.put(d, v);
            v *= Math.exp((drift - vol * vol / 2) * dt + vol * Math.sqrt(dt) * r.nextGaussian());
        }
        return out;
    }

    /** A series that is {@code beta}× the daily returns of {@code base} plus independent noise. */
    public static DatedSeries follower(DatedSeries base, double beta, double extraDrift, double noiseVol, long seed) {
        Random r = new Random(seed);
        Map<LocalDate, Double> out = new LinkedHashMap<>();
        double v = 100;
        out.put(base.dates().get(0), v);
        for (int i = 1; i < base.size(); i++) {
            double br = base.values().get(i) / base.values().get(i - 1) - 1;
            v *= 1 + beta * br + extraDrift / 252 + noiseVol / Math.sqrt(252) * r.nextGaussian();
            out.put(base.dates().get(i), v);
        }
        return DatedSeries.of(out);
    }

    public static List<LocalDate> weekdays(LocalDate from, LocalDate to) {
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) out.add(d);
        }
        return out;
    }

    public static List<Double> flatVolume(int n) {
        List<Double> v = new ArrayList<>(n);
        for (int i = 0; i < n; i++) v.add(1_000_000d);
        return v;
    }

    /** A profitable, conservatively financed, fairly valued non-financial company. */
    public static QuoteDto.QuoteDtoBuilder healthyQuote(double price, LocalDate quarter) {
        return QuoteDto.builder()
                .symbol("GOODCO").name("Good Co Ltd").currentPrice(bd(price))
                .eps(bd(price / 22)).pe(bd(22)).pb(bd(4)).roe(bd(0.22)).debtToEquity(bd(0.2))
                .revenueGrowth(bd(0.16)).earningsGrowth(bd(0.22)).profitMargin(bd(0.15)).operatingMargin(bd(0.2))
                .totalRevenue(bd(1e11)).ebitda(bd(2.2e10)).operatingCashflow(bd(1.8e10)).freeCashflow(bd(1e10))
                .totalDebt(bd(1e10)).totalCash(bd(2e10)).marketCap(bd(3.2e11))
                .sector("Industrials").industry("Specialty Industrial Machinery")
                .mostRecentQuarter(quarter).source("Yahoo Finance quoteSummary");
    }

    public static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }
}
