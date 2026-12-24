package com.marketai.portfolio.util;

import com.marketai.market.dto.QuoteDto;
import com.marketai.market.entity.PriceHistory;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Pure portfolio-level return & risk calculator backed strictly by recorded transactions and
 * locally stored daily price history. Returns {@code null} for any metric that lacks sufficient
 * observations (minimum 20 daily sessions for volatility/Sharpe/drawdown/beta; minimum 30 days
 * for CAGR) — never fabricates defaults.
 *
 * <p>Mutual funds count in volatility, drawdown, Sharpe and beta when the caller supplies their
 * stored NAV series in {@code dailyBarsBySymbol} under the holding's symbol; a fund without one is
 * left out and named in {@link Metrics#riskCoverage()}.
 */
public final class PortfolioRiskCalculator {

    private static final double RISK_FREE_RATE = 0.065;
    private static final int MIN_RETURN_OBS = 20;
    private static final int MIN_CAGR_DAYS = 30;
    private static final double TRADING_DAYS_PER_YEAR = 252.0;

    private PortfolioRiskCalculator() {}

    public record Metrics(
        BigDecimal xirr,
        BigDecimal cagr,
        BigDecimal dayChange,
        BigDecimal dayChangePercent,
        BigDecimal volatility,
        BigDecimal maxDrawdown,
        BigDecimal sharpeRatio,
        BigDecimal beta,
        /** Headline return under the horizon policy: simple under a year, XIRR after. */
        XirrCalculator.ReturnFigure portfolioReturn,
        /** Which holdings the risk figures cover, e.g. "5 stocks and 3 of 4 funds (1 has no stored NAV history)". */
        String riskCoverage
    ) {
        public Metrics(BigDecimal xirr, BigDecimal cagr, BigDecimal dayChange, BigDecimal dayChangePercent,
                       BigDecimal volatility, BigDecimal maxDrawdown, BigDecimal sharpeRatio, BigDecimal beta) {
            this(xirr, cagr, dayChange, dayChangePercent, volatility, maxDrawdown, sharpeRatio, beta, null, null);
        }
    }

    public static Metrics compute(List<Holding> holdings,
                                  Map<Long, List<Transaction>> txnsByHolding,
                                  Map<String, QuoteDto> quotesBySymbol,
                                  Map<String, List<PriceHistory>> dailyBarsBySymbol,
                                  List<PriceHistory> niftyBarsDesc,
                                  BigDecimal totalInvested,
                                  BigDecimal currentValue) {
        if (holdings == null || holdings.isEmpty()) {
            return new Metrics(null, null, null, null, null, null, null, null);
        }

        XirrCalculator.Solution xirrSolution = XirrCalculator.solve(portfolioFlows(holdings, txnsByHolding, currentValue));
        BigDecimal solved = xirrSolution.status() == XirrCalculator.Status.OK
            ? BigDecimal.valueOf(xirrSolution.ratePercent()).setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal cagr = computePortfolioCagr(holdings, txnsByHolding, totalInvested, currentValue);
        BigDecimal absolutePct = totalInvested != null && totalInvested.signum() > 0 && currentValue != null
            ? currentValue.subtract(totalInvested).multiply(BigDecimal.valueOf(100)).divide(totalInvested, 4, RoundingMode.HALF_UP)
            : null;
        XirrCalculator.ReturnFigure headline = XirrCalculator.headline(solved, xirrSolution,
            earliestInvestment(holdings, txnsByHolding), LocalDate.now(), absolutePct);
        BigDecimal xirr = XirrCalculator.BASIS_XIRR.equals(headline.basis()) ? solved : null;

        // Day change from fetched quotes or stored latest two daily bars
        BigDecimal dayChangeSum = BigDecimal.ZERO;
        BigDecimal prevValueSum = BigDecimal.ZERO;
        boolean hasDayChange = false;
        LocalDate recentThreshold = LocalDate.now().minusDays(7);

        for (Holding h : holdings) {
            if (h.getQuantity() == null || h.getQuantity().signum() <= 0 || h.getSymbol() == null) continue;
            QuoteDto q = quotesBySymbol != null ? quotesBySymbol.get(h.getSymbol().toUpperCase()) : null;
            if (q != null && q.getChange() != null && q.getPreviousClose() != null && q.getPreviousClose().signum() > 0) {
                dayChangeSum = dayChangeSum.add(q.getChange().multiply(h.getQuantity()));
                prevValueSum = prevValueSum.add(q.getPreviousClose().multiply(h.getQuantity()));
                hasDayChange = true;
                continue;
            }
            if (h.getSymbol().toUpperCase().endsWith(".MF")) continue;
            List<PriceHistory> bars = lookupBars(dailyBarsBySymbol, h.getSymbol());
            if (bars.size() >= 2) {
                PriceHistory latest = bars.get(bars.size() - 1);
                PriceHistory prior = bars.get(bars.size() - 2);
                if (latest.getDate() != null && !latest.getDate().isBefore(recentThreshold)
                        && latest.getClose() != null && prior.getClose() != null
                        && latest.getClose().signum() > 0 && prior.getClose().signum() > 0) {
                    BigDecimal diff = latest.getClose().subtract(prior.getClose());
                    dayChangeSum = dayChangeSum.add(diff.multiply(h.getQuantity()));
                    prevValueSum = prevValueSum.add(prior.getClose().multiply(h.getQuantity()));
                    hasDayChange = true;
                }
            }
        }
        BigDecimal dayChange = hasDayChange ? dayChangeSum.setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal dayChangePct = (hasDayChange && prevValueSum.signum() > 0)
            ? dayChangeSum.divide(prevValueSum, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP)
            : null;

        // Weighted portfolio daily returns from stored equity daily bars
        Map<LocalDate, Double> weightedRet = new TreeMap<>();
        Map<LocalDate, Double> weightSum = new TreeMap<>();

        int stocksIn = 0, fundsIn = 0, stocksOut = 0, fundsOut = 0;
        for (Holding h : holdings) {
            if (h.getSymbol() == null) continue;
            BigDecimal val = h.getCurrentValue();
            if (val == null || val.signum() <= 0) continue;
            boolean fund = isFund(h);
            double w = val.doubleValue();
            List<PriceHistory> asc = lookupBars(dailyBarsBySymbol, h.getSymbol());
            if (asc.size() < 2) {
                if (fund) fundsOut++; else stocksOut++;
                continue;
            }
            if (fund) fundsIn++; else stocksIn++;

            for (int i = 1; i < asc.size(); i++) {
                double p0 = effectiveClose(asc.get(i - 1));
                double p1 = effectiveClose(asc.get(i));
                LocalDate d = asc.get(i).getDate();
                if (d == null || p0 <= 0 || p1 <= 0) continue;
                double r = (p1 - p0) / p0;
                if (!Double.isFinite(r)) continue;
                weightedRet.merge(d, w * r, Double::sum);
                weightSum.merge(d, w, Double::sum);
            }
        }

        List<LocalDate> dates = new ArrayList<>();
        List<Double> portReturns = new ArrayList<>();
        for (Map.Entry<LocalDate, Double> e : weightedRet.entrySet()) {
            double ws = weightSum.getOrDefault(e.getKey(), 0.0);
            if (ws <= 0) continue;
            dates.add(e.getKey());
            portReturns.add(e.getValue() / ws);
        }

        BigDecimal volatility = null;
        BigDecimal maxDrawdown = null;
        BigDecimal sharpeRatio = null;
        BigDecimal beta = null;

        int n = portReturns.size();
        if (n >= MIN_RETURN_OBS) {
            double sum = 0.0;
            for (double r : portReturns) sum += r;
            double mean = sum / n;

            double sq = 0.0;
            double idx = 1.0;
            double peak = 1.0;
            double worstDd = 0.0;
            for (double r : portReturns) {
                double diff = r - mean;
                sq += diff * diff;
                idx *= (1.0 + r);
                if (idx > peak) peak = idx;
                double dd = (peak - idx) / peak;
                if (dd > worstDd) worstDd = dd;
            }
            double dailyStd = Math.sqrt(sq / (n - 1));
            double annVol = dailyStd * Math.sqrt(TRADING_DAYS_PER_YEAR);
            if (Double.isFinite(annVol) && annVol > 0) {
                volatility = BigDecimal.valueOf(annVol * 100.0).setScale(2, RoundingMode.HALF_UP);
                double annRet = Math.pow(Math.max(idx, 1e-9), TRADING_DAYS_PER_YEAR / n) - 1.0;
                double sr = (annRet - RISK_FREE_RATE) / annVol;
                if (Double.isFinite(sr)) {
                    sharpeRatio = BigDecimal.valueOf(sr).setScale(2, RoundingMode.HALF_UP);
                }
            }
            if (Double.isFinite(worstDd)) {
                maxDrawdown = BigDecimal.valueOf(worstDd * 100.0).setScale(2, RoundingMode.HALF_UP);
            }

            // Beta vs benchmark (Nifty 50) over overlapping dates
            if (niftyBarsDesc != null && niftyBarsDesc.size() >= 2) {
                Map<LocalDate, Double> mktReturns = toReturnMap(niftyBarsDesc);
                List<Double> rp = new ArrayList<>();
                List<Double> rm = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    Double mr = mktReturns.get(dates.get(i));
                    if (mr != null && Double.isFinite(mr)) {
                        rp.add(portReturns.get(i));
                        rm.add(mr);
                    }
                }
                if (rp.size() >= MIN_RETURN_OBS) {
                    double mp = rp.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                    double mm = rm.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
                    double cov = 0.0, varM = 0.0;
                    for (int i = 0; i < rp.size(); i++) {
                        double dp = rp.get(i) - mp;
                        double dm = rm.get(i) - mm;
                        cov += dp * dm;
                        varM += dm * dm;
                    }
                    if (varM > 1e-12) {
                        double b = cov / varM;
                        if (Double.isFinite(b)) {
                            beta = BigDecimal.valueOf(b).setScale(2, RoundingMode.HALF_UP);
                        }
                    }
                }
            }
        }

        return new Metrics(xirr, cagr, dayChange, dayChangePct, volatility, maxDrawdown, sharpeRatio, beta,
            headline, coverage(stocksIn, stocksOut, fundsIn, fundsOut));
    }

    private static boolean isFund(Holding h) {
        return h.getAmfiSchemeCode() != null || (h.getSymbol() != null && h.getSymbol().toUpperCase(Locale.ROOT).endsWith(".MF"));
    }

    static String coverage(int stocksIn, int stocksOut, int fundsIn, int fundsOut) {
        List<String> parts = new ArrayList<>();
        if (stocksIn + stocksOut > 0) parts.add(stocksOut == 0 ? plural(stocksIn, "stock") : stocksIn + " of " + plural(stocksIn + stocksOut, "stock"));
        if (fundsIn + fundsOut > 0) parts.add(fundsOut == 0 ? plural(fundsIn, "fund") : fundsIn + " of " + plural(fundsIn + fundsOut, "fund"));
        if (parts.isEmpty()) return "No holdings with a stored price series.";
        String s = "Volatility, drawdown, Sharpe and beta cover " + String.join(" and ", parts) + " over the last year";
        int missing = stocksOut + fundsOut;
        return missing == 0 ? s + "." : s + "; " + missing + (missing == 1 ? " holding has" : " holdings have") + " no stored price or NAV history and " + (missing == 1 ? "is" : "are") + " left out.";
    }

    private static String plural(int n, String noun) { return n + " " + noun + (n == 1 ? "" : "s"); }

    private static LocalDate earliestInvestment(List<Holding> holdings, Map<Long, List<Transaction>> txnsByHolding) {
        LocalDate first = null;
        for (Holding h : holdings) {
            LocalDate d = XirrCalculator.firstInvested(h, txnsByHolding.getOrDefault(h.getId(), List.of()));
            if (d != null && (first == null || d.isBefore(first))) first = d;
        }
        return first;
    }

    private static List<XirrCalculator.CashFlow> portfolioFlows(List<Holding> holdings,
                                                               Map<Long, List<Transaction>> txnsByHolding,
                                                               BigDecimal currentValue) {
        List<XirrCalculator.CashFlow> flows = new ArrayList<>();
        for (Holding h : holdings) {
            for (Transaction t : txnsByHolding.getOrDefault(h.getId(), List.of())) {
                if (t.getTransactionDate() == null || t.getPrice() == null || t.getQuantity() == null) continue;
                if (t.getType() == Transaction.TransactionType.BONUS
                        || t.getType() == Transaction.TransactionType.SPLIT
                        || t.getType() == Transaction.TransactionType.DEMERGER) continue;
                BigDecimal amount = t.getTotalAmount();
                if (amount == null || amount.signum() <= 0) {
                    amount = t.getPrice().multiply(t.getQuantity());
                }
                if (t.getType() == Transaction.TransactionType.BUY
                        || t.getType() == Transaction.TransactionType.TRANSFER_IN) {
                    amount = amount.negate();
                }
                flows.add(new XirrCalculator.CashFlow(t.getTransactionDate(), amount));
            }
        }
        if (currentValue != null && currentValue.signum() > 0) {
            flows.add(new XirrCalculator.CashFlow(LocalDate.now(), currentValue));
        }
        return flows;
    }

    private static BigDecimal computePortfolioCagr(List<Holding> holdings,
                                                    Map<Long, List<Transaction>> txnsByHolding,
                                                    BigDecimal totalInvested,
                                                    BigDecimal currentValue) {
        if (totalInvested == null || totalInvested.signum() <= 0 || currentValue == null || currentValue.signum() <= 0) {
            return null;
        }
        LocalDate earliest = null;
        for (Holding h : holdings) {
            if (h.getBuyDate() != null && (earliest == null || h.getBuyDate().isBefore(earliest))) {
                earliest = h.getBuyDate();
            }
            for (Transaction t : txnsByHolding.getOrDefault(h.getId(), List.of())) {
                if (!t.isAcquisitionDateUnknown() && t.addsUnits() && t.getTransactionDate() != null) {
                    if (earliest == null || t.getTransactionDate().isBefore(earliest)) {
                        earliest = t.getTransactionDate();
                    }
                }
            }
        }
        if (earliest == null) return null;
        long days = ChronoUnit.DAYS.between(earliest, LocalDate.now());
        if (days < MIN_CAGR_DAYS) return null;
        double ratio = currentValue.doubleValue() / totalInvested.doubleValue();
        if (ratio <= 0 || !Double.isFinite(ratio)) return null;
        double cagr = (Math.pow(ratio, 365.0 / days) - 1.0) * 100.0;
        if (!Double.isFinite(cagr)) return null;
        return BigDecimal.valueOf(cagr).setScale(2, RoundingMode.HALF_UP);
    }

    private static List<PriceHistory> lookupBars(Map<String, List<PriceHistory>> map, String symbol) {
        if (map == null || symbol == null) return List.of();
        String u = symbol.toUpperCase(Locale.ROOT);
        List<PriceHistory> direct = map.get(u);
        if (direct != null && !direct.isEmpty()) return direct;
        String bare = u.replace(".NS", "").replace(".BO", "");
        List<PriceHistory> b = map.get(bare);
        if (b != null && !b.isEmpty()) return b;
        List<PriceHistory> ns = map.get(bare + ".NS");
        return ns != null ? ns : List.of();
    }

    private static Map<LocalDate, Double> toReturnMap(List<PriceHistory> barsDescOrAsc) {
        List<PriceHistory> asc = new ArrayList<>();
        for (PriceHistory p : barsDescOrAsc) if (p != null && p.getDate() != null) asc.add(p);
        asc.sort(Comparator.comparing(PriceHistory::getDate));
        Map<LocalDate, Double> out = new HashMap<>();
        for (int i = 1; i < asc.size(); i++) {
            double p0 = effectiveClose(asc.get(i - 1));
            double p1 = effectiveClose(asc.get(i));
            if (p0 > 0 && p1 > 0) {
                double r = (p1 - p0) / p0;
                if (Double.isFinite(r)) out.put(asc.get(i).getDate(), r);
            }
        }
        return out;
    }

    private static double effectiveClose(PriceHistory p) {
        if (p == null) return 0.0;
        if (p.getAdjClose() != null && p.getAdjClose().signum() > 0) return p.getAdjClose().doubleValue();
        return p.getClose() != null ? p.getClose().doubleValue() : 0.0;
    }
}
