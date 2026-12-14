package com.marketai.portfolio.util;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Real XIRR (extended internal rate of return) from actual dated cash flows — Newton-Raphson
 * on the standard XIRR equation, solving for the annualized rate r such that
 * sum(cashflow_i / (1+r)^(days_i/365)) = 0. Replaces treating a holding's "xirr" as a plain
 * stored number (manually entered or imported, never verified against what the transaction
 * ledger actually implies).
 */
public final class XirrCalculator {

    private XirrCalculator() {}

    public static class CashFlow {
        public final LocalDate date;
        public final BigDecimal amount; // negative = money out (BUY), positive = money in (SELL/current value)
        public CashFlow(LocalDate date, BigDecimal amount) {
            this.date = date;
            this.amount = amount;
        }
    }

    private static final int MAX_ITERATIONS = 100;
    private static final double PRECISION = 1e-7;
    private static final double INITIAL_GUESS = 0.1; // 10%

    /**
     * Returns the annualized rate as a percentage (e.g. 14.5 for 14.5%/year), or null if it
     * can't be solved — fewer than 2 cash flows, all flows the same sign (no real investment
     * return to compute), or Newton's method fails to converge within tolerance.
     */
    public static Double computeXirrPercent(List<CashFlow> flows) {
        if (flows == null || flows.size() < 2) return null;

        boolean hasPositive = false, hasNegative = false;
        for (CashFlow f : flows) {
            if (f.amount.signum() > 0) hasPositive = true;
            if (f.amount.signum() < 0) hasNegative = true;
        }
        if (!hasPositive || !hasNegative) return null;

        LocalDate anchor = flows.get(0).date;
        for (CashFlow f : flows) if (f.date.isBefore(anchor)) anchor = f.date;
        final LocalDate anchorDate = anchor;

        double rate = INITIAL_GUESS;
        for (int i = 0; i < MAX_ITERATIONS; i++) {
            double f = 0, fPrime = 0;
            for (CashFlow cf : flows) {
                double years = ChronoUnit.DAYS.between(anchorDate, cf.date) / 365.0;
                double amount = cf.amount.doubleValue();
                double denom = Math.pow(1 + rate, years);
                if (denom == 0 || Double.isNaN(denom) || Double.isInfinite(denom)) return null;
                f += amount / denom;
                fPrime += -amount * years / Math.pow(1 + rate, years + 1);
            }
            if (Math.abs(fPrime) < 1e-12) return null; // flat derivative — can't step further
            double newRate = rate - f / fPrime;
            if (newRate <= -0.999999) newRate = -0.999999; // rate can't go below -100%
            if (Math.abs(newRate - rate) < PRECISION) {
                rate = newRate;
                break;
            }
            rate = newRate;
            if (i == MAX_ITERATIONS - 1) return null; // never converged
        }

        if (Double.isNaN(rate) || Double.isInfinite(rate)) return null;
        return rate * 100.0;
    }

    /**
     * The one XIRR for a holding: its BUY/SELL cash flows plus its current value as a final
     * "as-if-sold-today" flow. Falls back to the stored {@link com.marketai.portfolio.entity.Holding#getXirr()}
     * (a statement figure) only when the ledger cannot produce an answer — no transactions, or
     * flows that do not converge.
     */
    public static java.math.BigDecimal holdingXirr(com.marketai.portfolio.entity.Holding h,
                                                   java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        if (txns == null || txns.isEmpty()) return h.getXirr();
        // Opening-balance or placeholder-date transactions cannot anchor a real cash-flow XIRR.
        if (txns.stream().anyMatch(com.marketai.portfolio.entity.Transaction::isAcquisitionDateUnknown)) {
            return h.getXirr();
        }
        java.util.List<CashFlow> flows = new java.util.ArrayList<>();
        for (com.marketai.portfolio.entity.Transaction t : txns) {
            if (t.getTransactionDate() == null || t.getPrice() == null || t.getQuantity() == null) continue;
            // Bonus shares, splits and demergers move no external cash.
            if (t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.BONUS
                    || t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.SPLIT
                    || t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.DEMERGER) continue;
            // Include non-STT charges (brokerage / stamp duty) via Transaction.getTotalAmount().
            java.math.BigDecimal amount = t.getTotalAmount();
            if (amount == null || amount.signum() <= 0) {
                amount = t.getPrice().multiply(t.getQuantity());
            }
            if (t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.BUY
                    || t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.TRANSFER_IN) {
                amount = amount.negate();
            }
            flows.add(new CashFlow(t.getTransactionDate(), amount));
        }
        // The ledger must explain the units actually held. A partial ledger (some SIP instalments
        // missing, a switch-in without its purchase) yields a cash-flow set whose XIRR is meaningless
        // — often negative for a fund that is in profit — so fall back to the statement figure.
        if (!ledgerExplainsUnits(h, txns)) return h.getXirr();
        java.math.BigDecimal currentValue = h.getCurrentValue();
        if (currentValue != null && currentValue.signum() > 0) {
            flows.add(new CashFlow(java.time.LocalDate.now(), currentValue));
        }
        Double pct = computeXirrPercent(flows);
        return pct != null ? java.math.BigDecimal.valueOf(pct).setScale(2, java.math.RoundingMode.HALF_UP) : h.getXirr();
    }

    /** Units the transactions add up to: buys and bonuses in, splits rescaled in date order, sells out. */
    public static java.math.BigDecimal ledgerUnits(java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        if (txns == null || txns.isEmpty()) return java.math.BigDecimal.ZERO;
        java.util.List<com.marketai.portfolio.entity.Transaction> ordered = new java.util.ArrayList<>(txns);
        ordered.sort(java.util.Comparator.comparing(
            com.marketai.portfolio.entity.Transaction::getTransactionDate,
            java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
            .thenComparing(t -> t.getId() != null ? t.getId() : Long.MAX_VALUE));
        java.math.BigDecimal net = java.math.BigDecimal.ZERO;
        for (com.marketai.portfolio.entity.Transaction t : ordered) {
            if (t.getType() == null) continue;
            if (t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.SPLIT) {
                java.math.BigDecimal m = t.splitMultiplier();
                if (m != null) net = net.multiply(m);
                continue;
            }
            if (t.getQuantity() == null) continue;
            switch (t.getType()) {
                case BUY, BONUS, TRANSFER_IN -> net = net.add(t.getQuantity());
                case SELL, TRANSFER_OUT -> net = net.subtract(t.getQuantity());
                default -> { }
            }
        }
        return net;
    }

    /**
     * True when the ledger accounts for the units held (within 2%). Split ratios are applied in
     * date order; only a legacy split row missing its ratio falls back to trusting the holding.
     */
    public static boolean ledgerExplainsUnits(com.marketai.portfolio.entity.Holding h,
                                              java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        java.math.BigDecimal held = h.getQuantity();
        if (held == null || held.signum() <= 0) return true;
        boolean hasUnusableSplit = txns.stream().anyMatch(t ->
            t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.SPLIT
                && t.splitMultiplier() == null);
        if (hasUnusableSplit) return true;
        return ledgerUnits(txns).subtract(held).abs().compareTo(held.multiply(new java.math.BigDecimal("0.02"))) <= 0;
    }
}
