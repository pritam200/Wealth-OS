package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Attaches each GST line to the charge it was levied on, so the charge shows its GST and its total
 * separately instead of two unrelated rows. A GST line belongs to a charge when it is on the same
 * date (or the next day) in the same account and is about 18% of that charge. A single GST line
 * that covers several charges of the day is split between them; CGST and SGST lines of 9% each
 * land on one charge. A GST line that fits nothing stays as its own "GST on charges" row.
 */
public final class GstPairing {

    private GstPairing() {}

    public static final BigDecimal RATE = new BigDecimal("0.18");
    private static final BigDecimal HALF_RATE = new BigDecimal("0.09");

    public static void pair(List<ChargeCandidate> all) {
        List<ChargeCandidate> bases = new ArrayList<>();
        List<ChargeCandidate> gstLines = new ArrayList<>();
        for (ChargeCandidate c : all) {
            c.base = c.gstLine ? BigDecimal.ZERO : c.amount;
            c.gst = c.gstLine ? c.amount : BigDecimal.ZERO;
            if (c.gstLine) gstLines.add(c);
            else if (c.category != ChargeCategory.BROKERAGE_STATUTORY) bases.add(c);
        }
        gstLines.sort(Comparator.comparing((ChargeCandidate c) -> c.date).thenComparing(c -> c.sourceId));

        for (ChargeCandidate g : gstLines) {
            if (g.mergedIntoBase) continue;
            List<ChargeCandidate> near = bases.stream()
                .filter(b -> compatible(g, b) && daysApart(g, b) <= 1 && b.gst.signum() == 0)
                .sorted(Comparator.comparingLong((ChargeCandidate b) -> daysApart(g, b)).thenComparing(b -> b.sourceId))
                .toList();

            ChargeCandidate single = bestSingle(g, near, RATE);
            if (single != null) {
                attach(g, single, g.amount);
                continue;
            }
            List<ChargeCandidate> group = bestGroup(g, near);
            if (group != null) {
                splitAcross(g, group);
                continue;
            }
            ChargeCandidate half = bestSingle(g, bases.stream()
                .filter(b -> compatible(g, b) && daysApart(g, b) <= 1 && (b.gst.signum() == 0 || isHalf(b)))
                .sorted(Comparator.comparingLong((ChargeCandidate b) -> daysApart(g, b)).thenComparing(b -> b.sourceId))
                .toList(), HALF_RATE);
            if (half != null) attach(g, half, g.amount);
        }
    }

    private static void attach(ChargeCandidate gstLine, ChargeCandidate base, BigDecimal share) {
        base.gst = base.gst.add(share);
        base.addGstSource(gstLine.sourceKey());
        gstLine.mergedIntoBase = true;
    }

    private static boolean isHalf(ChargeCandidate b) {
        return close(b.gst, b.base.multiply(HALF_RATE));
    }

    private static ChargeCandidate bestSingle(ChargeCandidate g, List<ChargeCandidate> near, BigDecimal rate) {
        ChargeCandidate best = null;
        BigDecimal bestGap = null;
        for (ChargeCandidate b : near) {
            BigDecimal gap = g.amount.subtract(b.base.multiply(rate)).abs();
            if (!close(g.amount, b.base.multiply(rate))) continue;
            if (bestGap == null || gap.compareTo(bestGap) < 0) { best = b; bestGap = gap; }
        }
        return best;
    }

    /** One GST line covering two or three of the day's charges: its amount is 18% of their sum. */
    private static List<ChargeCandidate> bestGroup(ChargeCandidate g, List<ChargeCandidate> near) {
        List<ChargeCandidate> sameDay = near.stream().filter(b -> daysApart(g, b) == 0).toList();
        if (sameDay.size() < 2) return null;
        BigDecimal all = sameDay.stream().map(b -> b.base).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (close(g.amount, all.multiply(RATE))) return sameDay;
        for (int i = 0; i < sameDay.size(); i++) {
            for (int j = i + 1; j < sameDay.size(); j++) {
                BigDecimal sum = sameDay.get(i).base.add(sameDay.get(j).base);
                if (close(g.amount, sum.multiply(RATE))) return List.of(sameDay.get(i), sameDay.get(j));
            }
        }
        return null;
    }

    private static void splitAcross(ChargeCandidate g, List<ChargeCandidate> group) {
        BigDecimal sum = group.stream().map(b -> b.base).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal given = BigDecimal.ZERO;
        for (int i = 0; i < group.size(); i++) {
            ChargeCandidate b = group.get(i);
            BigDecimal share = i == group.size() - 1
                ? g.amount.subtract(given)
                : g.amount.multiply(b.base).divide(sum, 2, RoundingMode.HALF_UP);
            given = given.add(share);
            b.gst = b.gst.add(share);
            b.addGstSource(g.sourceKey());
        }
        g.mergedIntoBase = true;
    }

    /** Within ₹0.51 or 2% of the expected GST, whichever is larger: banks round GST in different places. */
    static boolean close(BigDecimal actual, BigDecimal expected) {
        BigDecimal tol = expected.abs().multiply(new BigDecimal("0.02")).max(new BigDecimal("0.51"));
        return actual.subtract(expected).abs().compareTo(tol) <= 0;
    }

    private static long daysApart(ChargeCandidate a, ChargeCandidate b) {
        return Math.abs(ChronoUnit.DAYS.between(a.date, b.date));
    }

    /** Same account when both name one; a charge whose bank is unknown may pair with any account's charge. */
    static boolean compatible(ChargeCandidate a, ChargeCandidate b) {
        boolean aKnown = a.institution != null && !a.institution.isBlank();
        boolean bKnown = b.institution != null && !b.institution.isBlank();
        if (aKnown && bKnown && !ChargeCandidate.instKey(a.institution).equals(ChargeCandidate.instKey(b.institution))) return false;
        boolean aMask = a.accountMask != null && !a.accountMask.isBlank();
        boolean bMask = b.accountMask != null && !b.accountMask.isBlank();
        return !(aMask && bMask && !a.accountMask.equals(b.accountMask));
    }
}
