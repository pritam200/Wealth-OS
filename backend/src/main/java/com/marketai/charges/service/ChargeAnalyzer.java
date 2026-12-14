package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeFlag;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Decides which charges are recurring and expected, and raises a flag only when there is a concrete
 * reason for it. Every flag carries that reason in words. A charge with no reason stays unflagged:
 * most fees are ordinary and are not called unusual, avoidable or disputable just for being fees.
 *
 * <ul>
 *   <li>NEW: the first time a kind of charge appears on an account, recently, after months of other records.</li>
 *   <li>INCREASED: a recurring charge costs at least 10% (and ₹5) more than its previous occurrence and
 *       has not dropped back since.</li>
 *   <li>UNUSUAL: a one-off charge in a series of three or more periods that is over 1.5 times the usual amount.</li>
 *   <li>AVOIDABLE: the kind of charge has a specific way of avoiding it.</li>
 *   <li>DISPUTE: a possible dispute: a same-day duplicate, an annual fee twice within a year, a fee on a
 *       card recorded as lifetime free, or a late fee although the bill was paid on time.</li>
 * </ul>
 */
public final class ChargeAnalyzer {

    private ChargeAnalyzer() {}

    public record CardInfo(Long id, String name, String issuer, String lastFour, BigDecimal annualFee, String benefits) {}
    public record StatementInfo(Long cardId, LocalDate statementDate, LocalDate dueDate, BigDecimal minimumDue, BigDecimal totalDue) {}
    public record PaymentInfo(Long cardId, LocalDate date, BigDecimal amount) {}

    /** What the analysis may compare a charge with. {@code historyStart} is the earliest date of any record the user has. */
    public record Context(Map<Long, CardInfo> cards, List<StatementInfo> statements, List<PaymentInfo> payments,
                          LocalDate today, LocalDate historyStart) {}

    static final int NEW_WINDOW_DAYS = 60;
    static final int NEW_MIN_HISTORY_DAYS = 90;
    static final int ANNUAL_REPEAT_DAYS = 335;

    private static final Pattern LIFETIME_FREE = Pattern.compile(
        "(?i)lifetime[\\s-]*free|life[\\s-]*time[\\s-]*free|\\bLTF\\b|(?:no|zero|nil)\\s+(?:annual|joining)\\s+fee|fee[\\s-]*free");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    public static void analyse(List<ChargeCandidate> all, Context ctx) {
        List<ChargeCandidate> counted = all.stream()
            .filter(c -> c.counts() && !c.gstLine)
            .sorted(Comparator.comparing((ChargeCandidate c) -> c.date).thenComparing(c -> c.sourceId))
            .toList();
        for (ChargeCandidate c : all) {
            c.recurring = false;
            c.expected = false;
            c.flags.clear();
        }

        Map<String, List<ChargeCandidate>> groups = counted.stream()
            .collect(Collectors.groupingBy(c -> c.accountKey() + "#" + c.category, LinkedHashMap::new, Collectors.toList()));

        markRecurring(groups.values());
        for (ChargeCandidate c : counted) c.expected = isExpected(c, ctx);

        for (List<ChargeCandidate> g : groups.values()) {
            flagIncreased(g);
            flagUnusual(g);
            flagNew(g, ctx);
            flagAnnualTwice(g);
            flagSameDayDuplicates(g);
        }
        for (ChargeCandidate c : counted) {
            flagAvoidable(c);
            flagLifetimeFree(c, ctx);
            flagLateDespitePayment(c, ctx);
        }
    }

    // ------------------------------------------------------------------ recurring and expected

    private static void markRecurring(Collection<List<ChargeCandidate>> groups) {
        for (List<ChargeCandidate> g : groups) {
            for (ChargeCandidate a : g) {
                for (ChargeCandidate b : g) {
                    if (a == b || a.date.equals(b.date)) continue;
                    if (period(a).equals(period(b))) continue;
                    long gap = Math.abs(ChronoUnit.DAYS.between(a.date, b.date));
                    long minGap = a.category.annual() ? 300 : 20;
                    if (gap >= minGap && similar(a.total(), b.total())) {
                        a.recurring = true;
                        b.recurring = true;
                    }
                }
            }
        }
    }

    private static boolean isExpected(ChargeCandidate c, Context ctx) {
        if (c.category.alwaysExpected()) return true;
        if (isPenalty(c.category)) return false;
        if (c.recurring) return true;
        CardInfo card = c.cardId == null ? null : ctx.cards().get(c.cardId);
        if (card != null && card.annualFee() != null && card.annualFee().signum() > 0
            && (c.category == ChargeCategory.CREDIT_CARD_ANNUAL_FEE || c.category == ChargeCategory.CREDIT_CARD_JOINING_FEE)) {
            return similar(c.base, card.annualFee()) || similar(c.total(), card.annualFee());
        }
        return false;
    }

    /** Charges that exist because something went wrong; they are never part of the normal cost of an account. */
    static boolean isPenalty(ChargeCategory category) {
        return switch (category) {
            case INTEREST_CHARGES, LATE_PAYMENT_FEE, CHEQUE_RETURN, NACH_ECS_RETURN, MIN_BALANCE_PENALTY -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ flags

    private static void flagIncreased(List<ChargeCandidate> g) {
        if (g.isEmpty() || g.get(0).category.variable()) return;
        for (ChargeCandidate cur : g) {
            ChargeCandidate prev = null;
            long minGap = cur.category.annual() ? 300 : 20;
            for (ChargeCandidate p : g) {
                if (!p.date.isBefore(cur.date) || period(p).equals(period(cur))) continue;
                if (ChronoUnit.DAYS.between(p.date, cur.date) < minGap) continue;
                if (prev == null || p.date.isAfter(prev.date)) prev = p;
            }
            if (prev == null) continue;
            ChargeCandidate next = null;
            for (ChargeCandidate n : g) {
                if (!n.date.isAfter(cur.date) || period(n).equals(period(cur))) continue;
                if (next == null || n.date.isBefore(next.date)) next = n;
            }
            if (next != null && similar(next.total(), prev.total())) continue; // a one-off spike: UNUSUAL, not a new price
            BigDecimal rise = cur.total().subtract(prev.total());
            if (rise.compareTo(new BigDecimal("5")) >= 0
                && cur.total().compareTo(prev.total().multiply(new BigDecimal("1.10"))) >= 0) {
                int pct = rise.multiply(BigDecimal.valueOf(100)).divide(prev.total(), 0, java.math.RoundingMode.HALF_UP).intValue();
                cur.flags.putIfAbsent(ChargeFlag.INCREASED, "Rose from " + inr(prev.total()) + " on " + DAY.format(prev.date)
                    + " to " + inr(cur.total()) + " (+" + pct + "%).");
            }
        }
    }

    private static void flagUnusual(List<ChargeCandidate> g) {
        if (g.isEmpty() || g.get(0).category.variable()) return;
        long periods = g.stream().map(ChargeAnalyzer::period).distinct().count();
        if (periods < 3) return;
        for (ChargeCandidate cur : g) {
            if (cur.flags.containsKey(ChargeFlag.INCREASED)) continue;
            List<BigDecimal> others = g.stream().filter(o -> o != cur).map(ChargeCandidate::total).sorted().toList();
            if (others.size() < 2) continue;
            BigDecimal median = others.get(others.size() / 2);
            if (median.signum() > 0 && cur.total().compareTo(median.multiply(new BigDecimal("1.5"))) > 0) {
                cur.flags.putIfAbsent(ChargeFlag.UNUSUAL, inr(cur.total()) + " is well above the usual " + inr(median)
                    + " for this charge on this account.");
            }
        }
    }

    private static void flagNew(List<ChargeCandidate> g, Context ctx) {
        if (g.size() != 1) return;
        ChargeCandidate c = g.get(0);
        if (c.expected || c.category.alwaysExpected() || ctx.today() == null || ctx.historyStart() == null) return;
        long age = ChronoUnit.DAYS.between(c.date, ctx.today());
        if (age < 0 || age > NEW_WINDOW_DAYS) return;
        long history = ChronoUnit.DAYS.between(ctx.historyStart(), c.date);
        if (history < NEW_MIN_HISTORY_DAYS) return;
        c.flags.putIfAbsent(ChargeFlag.NEW, "First " + c.category.label().toLowerCase(Locale.ENGLISH) + " seen on this account; "
            + "your records go back " + (history / 30) + " months and none had it before.");
    }

    private static void flagAnnualTwice(List<ChargeCandidate> g) {
        if (g.isEmpty() || !(g.get(0).category.annual() || g.get(0).category == ChargeCategory.CREDIT_CARD_JOINING_FEE)) return;
        for (int i = 1; i < g.size(); i++) {
            ChargeCandidate prev = g.get(i - 1);
            ChargeCandidate cur = g.get(i);
            long days = ChronoUnit.DAYS.between(prev.date, cur.date);
            if (days > 0 && days < ANNUAL_REPEAT_DAYS) {
                cur.flags.putIfAbsent(ChargeFlag.DISPUTE, cur.category.label() + " was charged on " + DAY.format(prev.date)
                    + " and again on " + DAY.format(cur.date) + " (" + days + " days apart); it is normally charged once a year.");
            }
        }
    }

    private static void flagSameDayDuplicates(List<ChargeCandidate> g) {
        if (g.isEmpty() || !g.get(0).category.oncePerPeriod()) return;
        Map<String, List<ChargeCandidate>> byDayAmount = g.stream().collect(Collectors.groupingBy(
            c -> c.date + "#" + c.total().setScale(2, java.math.RoundingMode.HALF_UP), LinkedHashMap::new, Collectors.toList()));
        for (List<ChargeCandidate> same : byDayAmount.values()) {
            if (same.size() < 2) continue;
            ChargeCandidate first = same.get(0);
            for (int i = 1; i < same.size(); i++) {
                same.get(i).flags.putIfAbsent(ChargeFlag.DISPUTE, "The same " + inr(first.total()) + " "
                    + first.category.label().toLowerCase(Locale.ENGLISH) + " appears " + same.size() + " times on "
                    + DAY.format(first.date) + "; this charge is normally taken once.");
            }
        }
    }

    private static void flagAvoidable(ChargeCandidate c) {
        String tip = c.category.avoidableTip();
        if (tip != null) c.flags.putIfAbsent(ChargeFlag.AVOIDABLE, tip);
    }

    private static void flagLifetimeFree(ChargeCandidate c, Context ctx) {
        if (c.cardId == null) return;
        if (c.category != ChargeCategory.CREDIT_CARD_ANNUAL_FEE && c.category != ChargeCategory.CREDIT_CARD_JOINING_FEE) return;
        CardInfo card = ctx.cards().get(c.cardId);
        if (card == null) return;
        boolean zeroFee = card.annualFee() == null || card.annualFee().signum() == 0;
        String text = (card.name() == null ? "" : card.name()) + " " + (card.benefits() == null ? "" : card.benefits());
        if (zeroFee && LIFETIME_FREE.matcher(text).find()) {
            c.flags.putIfAbsent(ChargeFlag.DISPUTE, "This card is recorded as lifetime free (" + card.name()
                + ") but a " + c.category.label().toLowerCase(Locale.ENGLISH) + " of " + inr(c.total()) + " was charged.");
        }
    }

    private static void flagLateDespitePayment(ChargeCandidate c, Context ctx) {
        if (c.category != ChargeCategory.LATE_PAYMENT_FEE || c.cardId == null) return;
        StatementInfo due = null;
        for (StatementInfo s : ctx.statements()) {
            if (!c.cardId.equals(s.cardId()) || s.dueDate() == null || !s.dueDate().isBefore(c.date)) continue;
            if (ChronoUnit.DAYS.between(s.dueDate(), c.date) > 60) continue;
            if (due == null || s.dueDate().isAfter(due.dueDate())) due = s;
        }
        if (due == null || due.minimumDue() == null || due.minimumDue().signum() <= 0) return;
        for (PaymentInfo p : ctx.payments()) {
            if (!c.cardId.equals(p.cardId()) || p.date() == null || p.date().isAfter(due.dueDate())) continue;
            if (due.statementDate() != null && p.date().isBefore(due.statementDate())) continue;
            if (p.amount() != null && p.amount().compareTo(due.minimumDue()) >= 0) {
                c.flags.putIfAbsent(ChargeFlag.DISPUTE, "A payment of " + inr(p.amount()) + " on " + DAY.format(p.date())
                    + " covers the minimum due of " + inr(due.minimumDue()) + " that was due on " + DAY.format(due.dueDate())
                    + ", yet a late fee was charged on " + DAY.format(c.date) + ".");
                return;
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    static String period(ChargeCandidate c) { return c.date.getYear() + "-" + c.date.getMonthValue(); }

    /** Within ₹5 or 10% of each other. */
    static boolean similar(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) return false;
        BigDecimal diff = a.subtract(b).abs();
        BigDecimal tol = a.max(b).multiply(new BigDecimal("0.10")).max(new BigDecimal("5"));
        return diff.compareTo(tol) <= 0;
    }

    static String inr(BigDecimal v) {
        return "₹" + new DecimalFormat("#,##0.##").format(v);
    }

    /** Reads the stored reasons ("FLAG: reason" per line) back into a map. */
    public static Map<ChargeFlag, String> parseReasons(String stored) {
        Map<ChargeFlag, String> out = new EnumMap<>(ChargeFlag.class);
        if (stored == null || stored.isBlank()) return out;
        for (String line : stored.split("\n")) {
            int i = line.indexOf(": ");
            if (i < 0) continue;
            try { out.put(ChargeFlag.valueOf(line.substring(0, i)), line.substring(i + 2)); }
            catch (IllegalArgumentException ignored) { /* a stale flag name is skipped */ }
        }
        return out;
    }

    public static String writeReasons(Map<ChargeFlag, String> flags) {
        return flags.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue().replace('\n', ' '))
            .collect(Collectors.joining("\n"));
    }
}
