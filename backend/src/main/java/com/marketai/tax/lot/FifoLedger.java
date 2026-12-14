package com.marketai.tax.lot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Replays a holding's buys and sells first-in-first-out — the statutory default for units —
 * and reports both what each sale realised, split short-term / long-term by the lot it
 * consumed, and which lots are still open.
 *
 * <p>This is the one FIFO replay. Realised gains for tax and the open lots a what-if sale is
 * priced against both come from here, so the two can never disagree about which units were
 * sold. Weighted-average cost stays what the portfolio shows as "what this position cost";
 * tax needs the lots.
 */
public final class FifoLedger {

    /**
     * One buy or sell, in the order it happened — or a split, when {@code splitMultiplier} is
     * set (units and price are then ignored). A bonus allotment is a buy at nil cost.
     *
     * <p>{@code fmv20180131} is the fair-market value per unit on 31 Jan 2018 for grandfathering
     * (s.55). Only meaningful on buys dated on or before that day; ignored otherwise.
     */
    public record Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit,
                        BigDecimal splitMultiplier, BigDecimal fmv20180131, boolean acquisitionDateUnknown,
                        boolean nonTaxableTransferOut, BigDecimal costMultiplier, String fromLotId) {
        public Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit,
                     BigDecimal splitMultiplier, BigDecimal fmv20180131, boolean acquisitionDateUnknown,
                     boolean nonTaxableTransferOut, BigDecimal costMultiplier) {
            this(id, date, buy, units, pricePerUnit, splitMultiplier, fmv20180131, acquisitionDateUnknown,
                nonTaxableTransferOut, costMultiplier, null);
        }

        public Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit) {
            this(id, date, buy, units, pricePerUnit, null, null, false, false, null);
        }

        public Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit,
                     BigDecimal splitMultiplier) {
            this(id, date, buy, units, pricePerUnit, splitMultiplier, null, false, false, null);
        }

        public Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit,
                     BigDecimal splitMultiplier, BigDecimal fmv20180131) {
            this(id, date, buy, units, pricePerUnit, splitMultiplier, fmv20180131, false, false, null);
        }

        public Trade(String id, LocalDate date, boolean buy, BigDecimal units, BigDecimal pricePerUnit,
                     BigDecimal splitMultiplier, BigDecimal fmv20180131, boolean acquisitionDateUnknown) {
            this(id, date, buy, units, pricePerUnit, splitMultiplier, fmv20180131, acquisitionDateUnknown, false, null);
        }

        public static Trade split(String id, LocalDate date, BigDecimal multiplier) {
            return new Trade(id, date, false, null, null, multiplier, null, false, false, null);
        }

        public static Trade costScale(String id, LocalDate date, BigDecimal costMultiplier) {
            return new Trade(id, date, false, null, null, null, null, false, false, costMultiplier);
        }

        public static Trade buy(String id, LocalDate date, BigDecimal units, BigDecimal pricePerUnit,
                                BigDecimal fmv20180131) {
            return new Trade(id, date, true, units, pricePerUnit, null, fmv20180131, false, false, null);
        }

        /** The one mapping from a ledger row, so every replay reads the ledger the same way. */
        public static Trade of(com.marketai.portfolio.entity.Transaction t) {
            return of(t, null);
        }

        /** Same as {@link #of(com.marketai.portfolio.entity.Transaction)} with an optional FMV for grandfathering. */
        public static Trade of(com.marketai.portfolio.entity.Transaction t, BigDecimal fmv20180131) {
            String id = "TXN-" + t.getId();
            BigDecimal m = t.splitMultiplier();
            if (m != null) return split(id, t.getTransactionDate(), m);
            BigDecimal cm = t.costMultiplier();
            if (cm != null) return costScale(id, t.getTransactionDate(), cm);
            if (t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.SPLIT
                    || t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.DEMERGER) {
                return new Trade(id, t.getTransactionDate(), false, null, null, null, null, false, false, null);
            }
            BigDecimal fmv = t.addsUnits() ? fmv20180131 : null;
            boolean xferOut = t.getType() == com.marketai.portfolio.entity.Transaction.TransactionType.TRANSFER_OUT;
            return new Trade(id, t.getTransactionDate(), t.addsUnits(), t.getQuantity(), netPrice(t),
                null, fmv, t.isAcquisitionDateUnknown(), xferOut, null, t.addsUnits() ? null : lotNamedIn(t.getNotes()));
        }

        private static final java.util.regex.Pattern FROM_LOT = java.util.regex.Pattern.compile("\\[from-lot:(TXN-\\d+)]");

        /** The lot a sale was explicitly made from, written as {@code [from-lot:TXN-n]} in its notes. */
        static String lotNamedIn(String notes) {
            if (notes == null) return null;
            java.util.regex.Matcher m = FROM_LOT.matcher(notes);
            return m.find() ? m.group(1) : null;
        }

        /** This sale, drawn from the named lot first. */
        public Trade fromLot(String lotId) {
            return new Trade(id, date, buy, units, pricePerUnit, splitMultiplier, fmv20180131,
                acquisitionDateUnknown, nonTaxableTransferOut, costMultiplier, lotId);
        }
    }

    /**
     * Price per unit net of the trade's charges: brokerage and the like are part of what a
     * purchase cost and come off what a sale fetched (s.48). STT is not, and is kept out of
     * {@code charges} by the importer.
     */
    static BigDecimal netPrice(com.marketai.portfolio.entity.Transaction t) {
        BigDecimal p = t.getPrice();
        BigDecimal c = t.getCharges();
        BigDecimal q = t.getQuantity();
        if (p == null || c == null || c.signum() <= 0 || q == null || q.signum() <= 0) return p;
        BigDecimal perUnit = c.divide(q, 10, RoundingMode.HALF_UP);
        return t.addsUnits() ? p.add(perUnit) : p.subtract(perUnit).max(BigDecimal.ZERO);
    }

    /** The part of one sale that consumed one lot. */
    public record Disposal(String saleId, LocalDate soldOn, String lotId, LocalDate acquiredOn,
                           BigDecimal units, BigDecimal proceeds, BigDecimal cost, boolean longTerm,
                           boolean acquisitionDateUnknown) {
        public Disposal(String saleId, LocalDate soldOn, String lotId, LocalDate acquiredOn,
                        BigDecimal units, BigDecimal proceeds, BigDecimal cost, boolean longTerm) {
            this(saleId, soldOn, lotId, acquiredOn, units, proceeds, cost, longTerm, false);
        }
        public BigDecimal gain() { return proceeds.subtract(cost); }
    }

    /**
     * @param unmatchedUnits units sold with no earlier purchase to match — a missing buy in the
     *                       history. Their gain is not computed (it would be pure guesswork);
     *                       callers must say so rather than report a clean figure.
     */
    public record Result(List<Disposal> disposals, List<TaxLot> openLots, BigDecimal unmatchedUnits) {

        public BigDecimal shortTermGain(LocalDate from, LocalDate to) { return gain(from, to, false); }

        public BigDecimal longTermGain(LocalDate from, LocalDate to) { return gain(from, to, true); }

        private BigDecimal gain(LocalDate from, LocalDate to, boolean longTerm) {
            return disposals.stream()
                .filter(d -> d.longTerm() == longTerm)
                .filter(d -> (from == null || !d.soldOn().isBefore(from)) && (to == null || !d.soldOn().isAfter(to)))
                .map(Disposal::gain)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        }
    }

    private FifoLedger() {}

    /** @param trades in date order; rows missing a date, quantity or price are skipped */
    public static Result replay(List<Trade> trades) {
        List<TaxLot> lots = new ArrayList<>();
        List<BigDecimal> remaining = new ArrayList<>();
        List<Disposal> disposals = new ArrayList<>();
        BigDecimal unmatched = BigDecimal.ZERO;

        for (Trade t : trades) {
            if (t.splitMultiplier() != null) {
                // Every lot open on the record date is rescaled: more shares, same total cost,
                // same purchase date — the holding period runs from the original purchase.
                BigDecimal m = t.splitMultiplier();
                for (int i = 0; i < lots.size(); i++) {
                    if (remaining.get(i).signum() <= 0) continue;
                    TaxLot l = lots.get(i);
                    BigDecimal units = remaining.get(i).multiply(m);
                    lots.set(i, new TaxLot(l.lotId(), l.acquiredOn(), units,
                        l.costPerUnit().divide(m, 10, RoundingMode.HALF_UP), l.fmv20180131() == null ? null
                            : l.fmv20180131().divide(m, 10, RoundingMode.HALF_UP), l.acquisitionDateUnknown()));
                    remaining.set(i, units);
                }
                continue;
            }
            if (t.costMultiplier() != null) {
                // Demerger cost-basis apportionment: unit counts and purchase dates stay intact;
                // each open lot's cost per unit is scaled by the retained-cost fraction.
                BigDecimal cm = t.costMultiplier();
                for (int i = 0; i < lots.size(); i++) {
                    if (remaining.get(i).signum() <= 0) continue;
                    TaxLot l = lots.get(i);
                    lots.set(i, new TaxLot(l.lotId(), l.acquiredOn(), remaining.get(i),
                        l.costPerUnit().multiply(cm), l.fmv20180131() == null ? null
                            : l.fmv20180131().multiply(cm), l.acquisitionDateUnknown()));
                }
                continue;
            }
            if (t.date() == null || t.units() == null || t.pricePerUnit() == null || t.units().signum() <= 0) continue;
            if (t.buy()) {
                BigDecimal fmv = t.acquisitionDateUnknown() ? null : t.fmv20180131();
                if (fmv != null && (t.date() == null || !t.date().isBefore(CapitalGainsRates.GRANDFATHER_DATE.plusDays(1)))) {
                    fmv = null; // grandfathering only applies to lots held on 31 Jan 2018
                }
                lots.add(new TaxLot(t.id(), t.acquisitionDateUnknown() ? null : t.date(),
                    t.units(), t.pricePerUnit(), fmv, t.acquisitionDateUnknown()));
                remaining.add(t.units());
                continue;
            }
            BigDecimal toSell = t.units();
            List<Integer> order = new ArrayList<>();
            if (t.fromLotId() != null) {
                for (int i = 0; i < lots.size(); i++) if (t.fromLotId().equals(lots.get(i).lotId())) order.add(i);
            }
            for (int i = 0; i < lots.size(); i++) if (!order.contains(i)) order.add(i);
            for (int i : order) {
                if (toSell.signum() <= 0) break;
                BigDecimal avail = remaining.get(i);
                if (avail.signum() <= 0) continue;
                BigDecimal take = avail.min(toSell);
                remaining.set(i, avail.subtract(take));
                toSell = toSell.subtract(take);
                if (!t.nonTaxableTransferOut()) {
                    TaxLot lot = lots.get(i);
                    BigDecimal salePx = t.pricePerUnit();
                    BigDecimal cost = lot.effectiveCostPerUnit(salePx).multiply(take);
                    disposals.add(new Disposal(t.id(), t.date(), lot.lotId(),
                        lot.acquisitionDateUnknown() ? null : lot.acquiredOn(), take,
                        salePx.multiply(take), cost, lot.isLongTermAsOf(t.date()), lot.acquisitionDateUnknown()));
                }
            }
            if (!t.nonTaxableTransferOut() && toSell.signum() > 0) unmatched = unmatched.add(toSell);
        }

        List<TaxLot> open = new ArrayList<>();
        for (int i = 0; i < lots.size(); i++) {
            if (remaining.get(i).signum() > 0) {
                TaxLot l = lots.get(i);
                open.add(new TaxLot(l.lotId(), l.acquiredOn(), remaining.get(i),
                    l.costPerUnit(), l.fmv20180131(), l.acquisitionDateUnknown()));
            }
        }
        return new Result(disposals, open, unmatched);
    }
}
