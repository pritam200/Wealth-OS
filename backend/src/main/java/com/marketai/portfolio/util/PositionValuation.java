package com.marketai.portfolio.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;

/**
 * Values positions on past dates from their ledger and stored prices, and measures return over a
 * period the way performance reports do.
 *
 * <p>Units on a date are today's units less everything that moved after it. A position is left out
 * of a period, and named, when it needs a price that is not stored within {@link #MAX_PRICE_AGE_DAYS}
 * of a boundary, when a split, bonus or demerger falls inside the period (stored prices may or may not
 * be adjusted for it), or when an acquisition with an unknown date could fall inside it. Dividends are
 * not flows into the positions, so these are price returns.
 */
public final class PositionValuation {

    private PositionValuation() {}

    public static final int MAX_PRICE_AGE_DAYS = 10;

    /**
     * @param units signed change in units (+ bought or transferred in)
     * @param cash money put into the position (+) or taken out (−); null when not recorded
     * @param dateUnknown the date is a placeholder (opening balance)
     */
    public record Move(LocalDate date, BigDecimal units, BigDecimal cash, boolean dateUnknown) {}

    /** @param prices price or NAV by date */
    public record Position(String label, BigDecimal unitsNow, List<Move> moves, List<LocalDate> corporateActions,
                           NavigableMap<LocalDate, BigDecimal> prices) {}

    public record Flow(LocalDate date, BigDecimal amount) {}

    /**
     * @param netFlow money put in less money taken out during the period
     * @param marketMovement closing − opening − netFlow
     */
    public record PeriodResult(LocalDate from, LocalDate to, BigDecimal opening, BigDecimal closing,
                               BigDecimal netFlow, List<Flow> flows, BigDecimal marketMovement,
                               int valued, List<String> excluded) {}

    /**
     * @param cumulativePercent chained return over the whole window
     * @param annualisedPercent null under a year
     * @param periodsUsed sub-periods with something to value
     */
    public record TimeWeighted(LocalDate from, LocalDate to, BigDecimal cumulativePercent, BigDecimal annualisedPercent,
                               int periodsUsed, int periodsSkipped, List<String> excluded) {}

    public static BigDecimal unitsAt(Position p, LocalDate d) {
        BigDecimal u = p.unitsNow() == null ? BigDecimal.ZERO : p.unitsNow();
        for (Move m : p.moves()) {
            if (m.date() != null && m.date().isAfter(d) && m.units() != null) u = u.subtract(m.units());
        }
        return u;
    }

    public static BigDecimal priceAt(Position p, LocalDate d) {
        Map.Entry<LocalDate, BigDecimal> e = p.prices().floorEntry(d);
        if (e == null || ChronoUnit.DAYS.between(e.getKey(), d) > MAX_PRICE_AGE_DAYS) return null;
        return e.getValue();
    }

    public static PeriodResult period(List<Position> positions, LocalDate from, LocalDate to) {
        BigDecimal opening = BigDecimal.ZERO, closing = BigDecimal.ZERO, net = BigDecimal.ZERO;
        List<Flow> flows = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        int valued = 0;
        for (Position p : positions) {
            String why = exclusion(p, from, to);
            if (why != null) {
                if (!why.isEmpty()) excluded.add(p.label() + ": " + why);
                continue;
            }
            BigDecimal ua = unitsAt(p, from), ub = unitsAt(p, to);
            BigDecimal pa = ua.signum() == 0 ? BigDecimal.ZERO : priceAt(p, from);
            BigDecimal pb = ub.signum() == 0 ? BigDecimal.ZERO : priceAt(p, to);
            List<Flow> own = new ArrayList<>();
            boolean cashUnknown = false;
            for (Move m : p.moves()) {
                if (m.date() == null || !m.date().isAfter(from) || m.date().isAfter(to)) continue;
                BigDecimal cash = m.cash();
                if (cash == null) {
                    BigDecimal px = priceAt(p, m.date());
                    if (px == null || m.units() == null) { cashUnknown = true; break; }
                    cash = m.units().multiply(px);
                }
                own.add(new Flow(m.date(), cash));
            }
            if (pa == null || pb == null || cashUnknown) {
                excluded.add(p.label() + ": " + (cashUnknown ? "a transfer in the period has no recorded value or stored price"
                        : "no stored price within " + MAX_PRICE_AGE_DAYS + " days of " + (pa == null ? from : to)));
                continue;
            }
            opening = opening.add(ua.multiply(pa));
            closing = closing.add(ub.multiply(pb));
            for (Flow f : own) net = net.add(f.amount());
            flows.addAll(own);
            valued++;
        }
        BigDecimal movement = closing.subtract(opening).subtract(net);
        return new PeriodResult(from, to, scale(opening), scale(closing), scale(net), flows, scale(movement), valued, excluded);
    }

    /** Null to include; "" to skip silently (nothing held and nothing moved); otherwise the reason. */
    private static String exclusion(Position p, LocalDate from, LocalDate to) {
        boolean active = unitsAt(p, from).signum() != 0 || unitsAt(p, to).signum() != 0
                || p.moves().stream().anyMatch(m -> m.date() != null && m.date().isAfter(from) && !m.date().isAfter(to));
        if (!active) return "";
        for (LocalDate ca : p.corporateActions()) {
            if (ca != null && ca.isAfter(from) && !ca.isAfter(to)) return "split, bonus or demerger on " + ca + " inside the period";
        }
        for (Move m : p.moves()) {
            if (m.dateUnknown() && (m.date() == null || m.date().isAfter(from))) return "an acquisition date is unknown";
        }
        return null;
    }

    /**
     * Time-weighted return: Modified Dietz on each calendar-month sub-period, chained. It measures the
     * investments apart from the timing and size of deposits, which XIRR (money-weighted) mixes in.
     */
    public static TimeWeighted timeWeighted(List<Position> positions, LocalDate from, LocalDate to) {
        double growth = 1.0;
        int used = 0, skipped = 0;
        java.util.LinkedHashSet<String> excluded = new java.util.LinkedHashSet<>();
        LocalDate a = from;
        while (a.isBefore(to)) {
            LocalDate b = a.plusMonths(1).withDayOfMonth(1);
            if (b.isAfter(to)) b = to;
            PeriodResult r = period(positions, a, b);
            excluded.addAll(r.excluded());
            Double rate = modifiedDietz(r, a, b);
            if (rate == null) skipped++;
            else { growth *= 1 + rate; used++; }
            a = b;
        }
        if (used == 0) return new TimeWeighted(from, to, null, null, 0, skipped, List.copyOf(excluded));
        long days = ChronoUnit.DAYS.between(from, to);
        BigDecimal cumulative = BigDecimal.valueOf((growth - 1) * 100).setScale(2, RoundingMode.HALF_UP);
        BigDecimal annual = days >= XirrCalculator.MIN_ANNUALISED_DAYS
                ? BigDecimal.valueOf((Math.pow(growth, 365.0 / days) - 1) * 100).setScale(2, RoundingMode.HALF_UP) : null;
        return new TimeWeighted(from, to, cumulative, annual, used, skipped, List.copyOf(excluded));
    }

    /** (B − A − F) / (A + Σ wᵢFᵢ), wᵢ the share of the period flow i was invested; null with no capital. */
    static Double modifiedDietz(PeriodResult r, LocalDate from, LocalDate to) {
        long total = ChronoUnit.DAYS.between(from, to);
        if (total <= 0) return null;
        double weighted = 0;
        for (Flow f : r.flows()) {
            long held = Math.max(0, Math.min(ChronoUnit.DAYS.between(f.date(), to), total));
            weighted += f.amount().doubleValue() * held / total;
        }
        double denominator = r.opening().doubleValue() + weighted;
        if (denominator <= 0) return null;
        return (r.closing().doubleValue() - r.opening().doubleValue() - r.netFlow().doubleValue()) / denominator;
    }

    private static BigDecimal scale(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }
}
