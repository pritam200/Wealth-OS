package com.marketai.decision.scoring;

import com.marketai.market.dto.QuoteDto;
import com.marketai.market.entity.Stock;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Normalised fundamentals for scoring. Fractions stay fractions (0.18 = 18%). A value outside a
 * physically plausible range is dropped and named in {@link #anomalies} rather than scored — a
 * corrupt 900% ROE must not turn into a BUY.
 */
public record StockFundamentals(
        Double price, Double eps, Double pe, Double pb, Double roe, Double debtToEquity,
        Double revenueGrowth, Double earningsGrowth, Double profitMargin, Double operatingMargin,
        Double totalRevenue, Double ebitda, Double operatingCashflow, Double freeCashflow,
        Double totalDebt, Double totalCash, Double marketCap, Double dividendYield,
        String sector, String industry, LocalDateTime fetchedAt, LocalDate mostRecentQuarter,
        String source, List<String> anomalies) {

    public boolean financial() {
        String s = (sector == null ? "" : sector) + " " + (industry == null ? "" : industry);
        s = s.toLowerCase(Locale.ROOT);
        return s.contains("financial") || s.contains("bank") || s.contains("insurance")
                || s.contains("credit services") || s.contains("capital markets");
    }

    /** P/E from price and trailing EPS. Null for loss-makers — a negative P/E is not a valuation. */
    public Double computedPe() {
        if (price == null || eps == null || eps <= 0) return null;
        return price / eps;
    }

    public Double evToEbitda() {
        if (marketCap == null || ebitda == null || ebitda <= 0) return null;
        double ev = marketCap + (totalDebt == null ? 0 : totalDebt) - (totalCash == null ? 0 : totalCash);
        return ev > 0 ? ev / ebitda : null;
    }

    /** Net income implied by reported margin × revenue, used only to judge cash conversion. */
    public Double impliedNetIncome() {
        if (profitMargin == null || totalRevenue == null) return null;
        return profitMargin * totalRevenue;
    }

    public static StockFundamentals from(QuoteDto q, Double lastClose) {
        List<String> anomalies = new ArrayList<>();
        Double price = lastClose != null ? lastClose : d(q.getCurrentPrice());
        Double roe = bounded("ROE", d(q.getRoe()), -2, 2, anomalies);
        Double de = bounded("Debt/equity", d(q.getDebtToEquity()), 0, 20, anomalies);
        Double pm = bounded("Profit margin", d(q.getProfitMargin()), -5, 1, anomalies);
        Double om = bounded("Operating margin", d(q.getOperatingMargin()), -5, 1, anomalies);
        Double rg = bounded("Revenue growth", d(q.getRevenueGrowth()), -1, 10, anomalies);
        Double eg = bounded("Earnings growth", d(q.getEarningsGrowth()), -10, 20, anomalies);
        Double pe = d(q.getPe());
        Double eps = d(q.getEps());
        roe = consistentRoe(roe, pm, eps, anomalies);
        if (pe != null && eps != null && eps > 0 && price != null) {
            double recomputed = price / eps;
            if (Math.abs(recomputed - pe) / recomputed > 0.25) {
                anomalies.add(String.format(Locale.ROOT,
                        "Provider P/E %.1f disagrees with price ÷ EPS %.1f by more than 25%%; the recomputed figure is used.", pe, recomputed));
            }
        }
        return new StockFundamentals(price, eps, pe, d(q.getPb()), roe, de, rg, eg, pm, om,
                d(q.getTotalRevenue()), d(q.getEbitda()), d(q.getOperatingCashflow()), d(q.getFreeCashflow()),
                d(q.getTotalDebt()), d(q.getTotalCash()), d(q.getMarketCap()), d(q.getDividendYield()),
                q.getSector(), q.getIndustry(), q.getFundamentalsUpdatedAt(), q.getMostRecentQuarter(),
                q.getSource() == null ? "Yahoo Finance quoteSummary" : q.getSource(), List.copyOf(anomalies));
    }

    /** The same normalisation applied to the fundamentals stored on a {@link Stock} row. */
    public static StockFundamentals fromStock(Stock s) {
        List<String> anomalies = new ArrayList<>();
        Double roe = bounded("ROE", d(s.getRoe()), -2, 2, anomalies);
        Double de = bounded("Debt/equity", d(s.debtToEquityRatio()), 0, 20, anomalies);
        Double pm = bounded("Profit margin", d(s.getProfitMargin()), -5, 1, anomalies);
        Double om = bounded("Operating margin", d(s.getOperatingMargin()), -5, 1, anomalies);
        Double rg = bounded("Revenue growth", d(s.getRevenueGrowth()), -1, 10, anomalies);
        Double eg = bounded("Earnings growth", d(s.getEarningsGrowth()), -10, 20, anomalies);
        Double eps = d(s.getEps());
        roe = consistentRoe(roe, pm, eps, anomalies);
        return new StockFundamentals(d(s.getCurrentPrice()), eps, d(s.getPe()), d(s.getPb()), roe, de, rg, eg, pm, om,
                d(s.getTotalRevenue()), d(s.getEbitda()), d(s.getOperatingCashflow()), d(s.getFreeCashflow()),
                d(s.getTotalDebt()), d(s.getTotalCash()), d(s.getMarketCap()), d(s.getDividendYield()),
                s.getSector(), s.getIndustry(), s.getFundamentalsUpdatedAt(), s.getMostRecentQuarter(),
                "Stored fundamentals (Yahoo Finance quoteSummary)", List.copyOf(anomalies));
    }

    private static Double consistentRoe(Double roe, Double pm, Double eps, List<String> anomalies) {
        if (roe != null && roe > 0 && ((pm != null && pm < 0) || (eps != null && eps < 0))) {
            anomalies.add("ROE " + String.format(Locale.ROOT, "%.1f%%", roe * 100)
                    + " is positive while the company reports a loss — the figures contradict each other, so ROE was not used.");
            return null;
        }
        return roe;
    }

    private static Double bounded(String name, Double v, double lo, double hi, List<String> anomalies) {
        if (v == null) return null;
        if (!Double.isFinite(v) || v < lo || v > hi) {
            anomalies.add(name + " value " + v + " is outside the plausible range and was not used.");
            return null;
        }
        return v;
    }

    private static Double d(BigDecimal b) {
        return b == null ? null : b.doubleValue();
    }
}
