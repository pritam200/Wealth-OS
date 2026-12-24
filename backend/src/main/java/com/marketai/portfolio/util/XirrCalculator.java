package com.marketai.portfolio.util;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Real XIRR (extended internal rate of return) from actual dated cash flows: the annualised rate
 * r with sum(cashflow_i / (1+r)^(days_i/365)) = 0.
 *
 * <p>Solved by scanning r on a grid (uniform in log(1+r), from −99.99% to +1,000% a year) for sign
 * changes of the NPV and running Brent's method inside each bracket. Newton's method from a 10%
 * guess, which spreadsheets use, can diverge or land on one of several roots; a bracket cannot
 * diverge, and when the flows admit more than one rate the result says so instead of picking one.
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

    public enum Status { OK, MULTIPLE_RATES, NO_SOLUTION, INSUFFICIENT_FLOWS }

    /**
     * @param ratePercent the rate when exactly one exists, else null
     * @param roots every rate found, in percent, ascending (two or more for MULTIPLE_RATES)
     */
    public record Solution(Status status, Double ratePercent, List<Double> roots) {
        static Solution of(Status s) { return new Solution(s, null, List.of()); }
    }

    private static final double MIN_RATE = -0.9999;
    private static final double MAX_RATE = 10.0;
    private static final int GRID = 600;
    private static final double TOLERANCE = 1e-9;
    private static final int MAX_ITERATIONS = 200;

    /**
     * The annualised rate as a percentage (e.g. 14.5 for 14.5%/year), or null when there is no
     * single answer: fewer than two flows, all flows the same sign, no rate in range, or several
     * rates (see {@link #solve}).
     */
    public static Double computeXirrPercent(List<CashFlow> flows) {
        Solution s = solve(flows);
        return s.status() == Status.OK ? s.ratePercent() : null;
    }

    public static Solution solve(List<CashFlow> flows) {
        if (flows == null || flows.size() < 2) return Solution.of(Status.INSUFFICIENT_FLOWS);
        boolean hasPositive = false, hasNegative = false;
        for (CashFlow f : flows) {
            if (f.amount.signum() > 0) hasPositive = true;
            if (f.amount.signum() < 0) hasNegative = true;
        }
        if (!hasPositive || !hasNegative) return Solution.of(Status.INSUFFICIENT_FLOWS);

        LocalDate anchor = flows.get(0).date;
        for (CashFlow f : flows) if (f.date.isBefore(anchor)) anchor = f.date;
        int n = flows.size();
        double[] years = new double[n];
        double[] amounts = new double[n];
        for (int i = 0; i < n; i++) {
            years[i] = ChronoUnit.DAYS.between(anchor, flows.get(i).date) / 365.0;
            amounts[i] = flows.get(i).amount.doubleValue();
        }
        java.util.function.DoubleUnaryOperator npv = r -> {
            double sum = 0;
            for (int i = 0; i < n; i++) sum += amounts[i] / Math.pow(1 + r, years[i]);
            return sum;
        };

        List<Double> roots = new java.util.ArrayList<>();
        double lo = Math.log(1 + MIN_RATE), hi = Math.log(1 + MAX_RATE);
        double prevR = MIN_RATE, prevF = npv.applyAsDouble(prevR);
        for (int k = 1; k <= GRID; k++) {
            double r = Math.exp(lo + (hi - lo) * k / GRID) - 1;
            double f = npv.applyAsDouble(r);
            if (!Double.isFinite(f) || !Double.isFinite(prevF)) { prevR = r; prevF = f; continue; }
            if (f == 0) {
                roots.add(r);
            } else if (prevF != 0 && Math.signum(f) != Math.signum(prevF)) {
                Double root = brent(npv, prevR, r, prevF, f);
                if (root != null) roots.add(root);
            }
            prevR = r;
            prevF = f;
        }
        if (roots.isEmpty()) return Solution.of(Status.NO_SOLUTION);
        List<Double> pct = roots.stream().map(r -> r * 100.0).toList();
        if (roots.size() > 1) return new Solution(Status.MULTIPLE_RATES, null, pct);
        return new Solution(Status.OK, pct.get(0), pct);
    }

    /** Brent's method on [a, b] where f(a) and f(b) have opposite signs. */
    private static Double brent(java.util.function.DoubleUnaryOperator f, double a, double b, double fa, double fb) {
        if (Math.abs(fa) < Math.abs(fb)) { double t = a; a = b; b = t; t = fa; fa = fb; fb = t; }
        double c = a, fc = fa, d = b - a;
        boolean bisected = true;
        for (int i = 0; i < MAX_ITERATIONS; i++) {
            if (fb == 0 || Math.abs(b - a) < TOLERANCE) return b;
            double s;
            if (fa != fc && fb != fc) {
                s = a * fb * fc / ((fa - fb) * (fa - fc)) + b * fa * fc / ((fb - fa) * (fb - fc))
                        + c * fa * fb / ((fc - fa) * (fc - fb));
            } else {
                s = b - fb * (b - a) / (fb - fa);
            }
            double lower = (3 * a + b) / 4;
            boolean outside = !((s > Math.min(lower, b)) && (s < Math.max(lower, b)));
            if (outside
                    || (bisected && Math.abs(s - b) >= Math.abs(b - c) / 2)
                    || (!bisected && Math.abs(s - b) >= Math.abs(c - d) / 2)
                    || (bisected && Math.abs(b - c) < TOLERANCE)
                    || (!bisected && Math.abs(c - d) < TOLERANCE)) {
                s = (a + b) / 2;
                bisected = true;
            } else {
                bisected = false;
            }
            double fs = f.applyAsDouble(s);
            d = c;
            c = b;
            fc = fb;
            if (fa * fs < 0) { b = s; fb = fs; } else { a = s; fa = fs; }
            if (Math.abs(fa) < Math.abs(fb)) { double t = a; a = b; b = t; t = fa; fa = fb; fb = t; }
        }
        return Math.abs(fb) < 1e-6 * Math.max(1, Math.abs(fa)) ? b : null;
    }

    /** Below this many days an annualised rate is not shown: 8% in a month would print as 150% a year. */
    public static final int MIN_ANNUALISED_DAYS = 365;

    public static final String BASIS_XIRR = "XIRR";
    public static final String BASIS_ABSOLUTE = "ABSOLUTE";
    public static final String BASIS_MULTIPLE_RATES = "MULTIPLE_RATES";
    public static final String BASIS_UNAVAILABLE = "UNAVAILABLE";

    /**
     * The return to headline for a position or portfolio. Under {@link #MIN_ANNUALISED_DAYS} it is the
     * simple (absolute) return; from a year on it is XIRR. Both are labelled by {@code basis}.
     *
     * @param valuePercent null when unavailable or when several rates fit the flows
     * @param spanDays days since the first investment; null when the start date is unknown
     */
    public record ReturnFigure(String basis, BigDecimal valuePercent, Long spanDays, String note) {}

    /**
     * @param xirrPercent the solved or statement XIRR, may be null
     * @param solution the solver's result when the ledger was used, else null
     * @param firstInvested earliest real acquisition date, null when unknown
     * @param absolutePercent (current value − invested) ÷ invested, in percent, may be null
     */
    public static ReturnFigure headline(BigDecimal xirrPercent, Solution solution, LocalDate firstInvested,
                                        LocalDate today, BigDecimal absolutePercent) {
        Long span = firstInvested == null ? null : ChronoUnit.DAYS.between(firstInvested, today);
        if (span != null && span < MIN_ANNUALISED_DAYS) {
            if (absolutePercent == null) return new ReturnFigure(BASIS_UNAVAILABLE, null, span, "Held under a year and the cost is unknown, so no return is shown.");
            return new ReturnFigure(BASIS_ABSOLUTE, absolutePercent.setScale(2, java.math.RoundingMode.HALF_UP), span,
                    "Held " + span + " days: simple return, not annualised (annualising under a year exaggerates it).");
        }
        if (solution != null && solution.status() == Status.MULTIPLE_RATES) {
            return new ReturnFigure(BASIS_MULTIPLE_RATES, null, span, "The cash flows fit more than one annual rate ("
                    + solution.roots().stream().map(r -> String.format(java.util.Locale.ROOT, "%.1f%%", r)).collect(java.util.stream.Collectors.joining(", "))
                    + "), so none is shown.");
        }
        if (xirrPercent == null) return new ReturnFigure(BASIS_UNAVAILABLE, null, span, "No annual rate could be solved from the recorded cash flows.");
        return new ReturnFigure(BASIS_XIRR, xirrPercent, span, span == null
                ? "Annualised (XIRR); the first purchase date is unknown."
                : "Annualised (XIRR) over " + span + " days.");
    }

    /** The earliest real acquisition in the ledger, else the holding's buy date; null when neither is known. */
    public static LocalDate firstInvested(com.marketai.portfolio.entity.Holding h,
                                          java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        LocalDate first = null;
        if (txns != null) {
            for (com.marketai.portfolio.entity.Transaction t : txns) {
                if (t.isAcquisitionDateUnknown() || !t.addsUnits() || t.getTransactionDate() == null) continue;
                if (first == null || t.getTransactionDate().isBefore(first)) first = t.getTransactionDate();
            }
        }
        if (first == null && h.getBuyDate() != null) first = h.getBuyDate();
        return first;
    }

    /** {@link #headline} for one holding, with its ledger XIRR and P&amp;L. */
    public static ReturnFigure holdingReturn(com.marketai.portfolio.entity.Holding h,
                                             java.util.List<com.marketai.portfolio.entity.Transaction> txns,
                                             LocalDate today) {
        BigDecimal invested = h.getInvestedValue();
        BigDecimal current = h.getCurrentValue();
        BigDecimal abs = invested != null && invested.signum() > 0 && current != null
                ? current.subtract(invested).multiply(BigDecimal.valueOf(100)).divide(invested, 4, java.math.RoundingMode.HALF_UP)
                : null;
        return headline(holdingXirr(h, txns), lastSolution(h, txns), firstInvested(h, txns), today, abs);
    }

    private static Solution lastSolution(com.marketai.portfolio.entity.Holding h,
                                         java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        java.util.List<CashFlow> flows = ledgerFlows(h, txns);
        return flows == null ? null : solve(flows);
    }

    /**
     * The one XIRR for a holding: its BUY/SELL cash flows plus its current value as a final
     * "as-if-sold-today" flow. Falls back to the stored {@link com.marketai.portfolio.entity.Holding#getXirr()}
     * (a statement figure) only when the ledger cannot produce an answer — no transactions, or
     * flows that do not converge. Callers that show the figure should go through {@link #holdingReturn},
     * which replaces it with the simple return under a year.
     */
    public static java.math.BigDecimal holdingXirr(com.marketai.portfolio.entity.Holding h,
                                                   java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        java.util.List<CashFlow> flows = ledgerFlows(h, txns);
        if (flows == null) return h.getXirr();
        Double pct = computeXirrPercent(flows);
        return pct != null ? java.math.BigDecimal.valueOf(pct).setScale(2, java.math.RoundingMode.HALF_UP) : h.getXirr();
    }

    /** The holding's external cash flows plus today's value, or null when the ledger cannot be trusted. */
    private static java.util.List<CashFlow> ledgerFlows(com.marketai.portfolio.entity.Holding h,
                                                        java.util.List<com.marketai.portfolio.entity.Transaction> txns) {
        if (txns == null || txns.isEmpty()) return null;
        // Opening-balance or placeholder-date transactions cannot anchor a real cash-flow XIRR.
        if (txns.stream().anyMatch(com.marketai.portfolio.entity.Transaction::isAcquisitionDateUnknown)) {
            return null;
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
        if (!ledgerExplainsUnits(h, txns)) return null;
        java.math.BigDecimal currentValue = h.getCurrentValue();
        if (currentValue != null && currentValue.signum() > 0) {
            flows.add(new CashFlow(java.time.LocalDate.now(), currentValue));
        }
        return flows;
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
