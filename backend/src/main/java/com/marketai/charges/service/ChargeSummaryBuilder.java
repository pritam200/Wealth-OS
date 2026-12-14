package com.marketai.charges.service;

import com.marketai.charges.api.ChargeDtos.*;
import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeFlag;
import com.marketai.charges.domain.ChargeStatus;
import com.marketai.charges.domain.DetectedCharge;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Totals and lists for the charges dashboard, built from stored charges only. Charges the user
 * rejected, and weak matches not yet confirmed, are kept out of every total; the weak ones are
 * reported on their own so the user can see what is waiting for a decision.
 */
public final class ChargeSummaryBuilder {

    private ChargeSummaryBuilder() {}

    private static final Set<ChargeFlag> ATTENTION = EnumSet.of(ChargeFlag.NEW, ChargeFlag.INCREASED, ChargeFlag.UNUSUAL, ChargeFlag.DISPUTE);

    public static Summary build(List<DetectedCharge> all, int year, LocalDate today) {
        List<DetectedCharge> counted = all.stream().filter(c -> c.getStatus().counts()).toList();
        List<DetectedCharge> inYear = counted.stream().filter(c -> c.getChargeDate().getYear() == year).toList();
        List<DetectedCharge> possible = all.stream()
            .filter(c -> c.getStatus() == ChargeStatus.POSSIBLE && c.getChargeDate().getYear() == year).toList();

        YearMonth now = YearMonth.from(today);
        List<DetectedCharge> thisMonth = counted.stream().filter(c -> YearMonth.from(c.getChargeDate()).equals(now)).toList();

        List<DetectedCharge> flagged = inYear.stream().filter(c -> hasAny(c, ATTENTION)).toList();
        List<DetectedCharge> avoidable = inYear.stream().filter(c -> flagsOf(c).contains(ChargeFlag.AVOIDABLE)).toList();

        List<Integer> years = counted.stream().map(c -> c.getChargeDate().getYear()).distinct().sorted(Comparator.reverseOrder()).toList();
        List<YearBucket> yearly = counted.stream().collect(Collectors.groupingBy(c -> c.getChargeDate().getYear())).entrySet().stream()
            .sorted(Map.Entry.<Integer, List<DetectedCharge>>comparingByKey())
            .map(e -> new YearBucket(e.getKey(), sum(e.getValue()), e.getValue().size())).toList();

        return new Summary(year, today,
            bucket(now.toString(), now.toString(), thisMonth),
            bucket(String.valueOf(year), String.valueOf(year), inYear),
            flagged.size(), sum(flagged), avoidable.size(), sum(avoidable), possible.size(), sum(possible),
            buckets(inYear, c -> blankTo(ChargeCandidate.instKey(c.getInstitution()), "unknown"), c -> blankTo(c.getInstitution(), "Unknown bank")),
            buckets(inYear, c -> c.getCategory().name(), c -> c.getCategory().label()),
            buckets(inYear, ChargeSummaryBuilder::accountKey, c -> blankTo(c.getAccountLabel(), "Unknown account")),
            months(inYear, year),
            yearly,
            annualFees(counted, today),
            comparison(inYear),
            alerts(counted, today),
            years.isEmpty() ? List.of(year) : years);
    }

    // ------------------------------------------------------------------ buckets

    private static Bucket bucket(String key, String label, Collection<DetectedCharge> rows) {
        BigDecimal base = BigDecimal.ZERO, gst = BigDecimal.ZERO;
        for (DetectedCharge c : rows) {
            base = base.add(c.getBaseAmount());
            gst = gst.add(c.getGstAmount());
        }
        return new Bucket(key, label, base.add(gst), base, gst, rows.size());
    }

    private static List<Bucket> buckets(List<DetectedCharge> rows,
                                        java.util.function.Function<DetectedCharge, String> key,
                                        java.util.function.Function<DetectedCharge, String> label) {
        Map<String, List<DetectedCharge>> grouped = new LinkedHashMap<>();
        Map<String, String> labels = new HashMap<>();
        for (DetectedCharge c : rows) {
            String k = key.apply(c);
            grouped.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
            labels.putIfAbsent(k, label.apply(c));
        }
        return grouped.entrySet().stream()
            .map(e -> bucket(e.getKey(), labels.get(e.getKey()), e.getValue()))
            .sorted(Comparator.comparing(Bucket::total).reversed().thenComparing(Bucket::label))
            .toList();
    }

    private static List<Bucket> months(List<DetectedCharge> rows, int year) {
        List<Bucket> out = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            YearMonth ym = YearMonth.of(year, m);
            out.add(bucket(ym.toString(), ym.getMonth().getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH),
                rows.stream().filter(c -> YearMonth.from(c.getChargeDate()).equals(ym)).toList()));
        }
        return out;
    }

    private static BigDecimal sum(Collection<DetectedCharge> rows) {
        return rows.stream().map(DetectedCharge::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // ------------------------------------------------------------------ annual fees and renewals

    static List<AnnualFee> annualFees(List<DetectedCharge> counted, LocalDate today) {
        Map<String, List<DetectedCharge>> groups = counted.stream()
            .filter(c -> c.getCategory().annual())
            .collect(Collectors.groupingBy(c -> accountKey(c) + "#" + c.getCategory(), LinkedHashMap::new, Collectors.toList()));
        List<AnnualFee> out = new ArrayList<>();
        for (List<DetectedCharge> g : groups.values()) {
            g.sort(Comparator.comparing(DetectedCharge::getChargeDate));
            DetectedCharge last = g.get(g.size() - 1);
            boolean consistent = false;
            for (int i = 0; i < g.size() && !consistent; i++) {
                for (int j = i + 1; j < g.size(); j++) {
                    int a = g.get(i).getChargeDate().getMonthValue(), b = g.get(j).getChargeDate().getMonthValue();
                    int diff = Math.abs(a - b);
                    long days = java.time.temporal.ChronoUnit.DAYS.between(g.get(i).getChargeDate(), g.get(j).getChargeDate());
                    if ((diff <= 1 || diff >= 11) && days >= 300) { consistent = true; break; }
                }
            }
            LocalDate next = last.getChargeDate().plusYears(1);
            boolean rolled = false;
            while (next.isBefore(today)) { next = next.plusYears(1); rolled = true; }
            boolean estimated = !consistent || rolled;
            String note = consistent
                ? (rolled ? "Charged in the same month each year; the exact day is an estimate."
                    : "Charged in the same month each year; this is its anniversary.")
                : "Estimated as one year after the last charge; only one yearly charge has been seen.";
            out.add(new AnnualFee(last.getInstitution(), blankTo(last.getAccountLabel(), "Unknown account"),
                last.getCategory().name(), last.getCategory().label(), last.getChargeDate(), last.getTotalAmount(),
                next, estimated, note));
        }
        out.sort(Comparator.comparing(AnnualFee::nextRenewal));
        return out;
    }

    // ------------------------------------------------------------------ comparison across accounts

    static List<Comparison> comparison(List<DetectedCharge> inYear) {
        Map<ChargeCategory, List<DetectedCharge>> byCategory = inYear.stream()
            .filter(c -> c.getCategory() != ChargeCategory.BROKERAGE_STATUTORY && c.getCategory() != ChargeCategory.GST_ON_CHARGES)
            .collect(Collectors.groupingBy(DetectedCharge::getCategory, () -> new EnumMap<>(ChargeCategory.class), Collectors.toList()));
        List<Comparison> out = new ArrayList<>();
        for (Map.Entry<ChargeCategory, List<DetectedCharge>> e : byCategory.entrySet()) {
            List<Bucket> accounts = buckets(e.getValue(), ChargeSummaryBuilder::accountKey,
                c -> blankTo(c.getAccountLabel(), "Unknown account"));
            if (accounts.size() < 2) continue;
            Bucket top = accounts.get(0), low = accounts.get(accounts.size() - 1);
            String note = top.label() + " paid " + ChargeAnalyzer.inr(top.total()) + " in " + e.getKey().label().toLowerCase(Locale.ENGLISH)
                + ", against " + ChargeAnalyzer.inr(low.total()) + " on " + low.label() + ".";
            out.add(new Comparison(e.getKey().name(), e.getKey().label(), accounts, note));
        }
        out.sort(Comparator.comparing((Comparison c) -> c.accounts().get(0).total()).reversed());
        return out;
    }

    // ------------------------------------------------------------------ alerts

    static List<Alert> alerts(List<DetectedCharge> counted, LocalDate today) {
        LocalDate since = today.minusMonths(12);
        List<Alert> out = new ArrayList<>();
        for (DetectedCharge c : counted) {
            if (c.getChargeDate().isBefore(since) || c.getChargeDate().isAfter(today)) continue;
            Map<ChargeFlag, String> reasons = ChargeAnalyzer.parseReasons(c.getFlagReasons());
            for (ChargeFlag f : ATTENTION) {
                String reason = reasons.get(f);
                if (reason == null) continue;
                out.add(new Alert(c.getId(), f.name(), reason, c.getInstitution(), blankTo(c.getAccountLabel(), "Unknown account"),
                    c.getCategory().name(), c.getCategory().label(), c.getChargeDate(), c.getTotalAmount(), c.getStatementId()));
            }
        }
        out.sort(Comparator.comparing(Alert::date).reversed().thenComparing(Alert::flag));
        return out.size() > 50 ? new ArrayList<>(out.subList(0, 50)) : out;
    }

    // ------------------------------------------------------------------ helpers

    static Set<ChargeFlag> flagsOf(DetectedCharge c) {
        Set<ChargeFlag> out = EnumSet.noneOf(ChargeFlag.class);
        if (c.getFlags() == null || c.getFlags().isBlank()) return out;
        for (String f : c.getFlags().split(",")) {
            try { out.add(ChargeFlag.valueOf(f.trim())); } catch (IllegalArgumentException ignored) { /* stale */ }
        }
        return out;
    }

    private static boolean hasAny(DetectedCharge c, Set<ChargeFlag> wanted) {
        for (ChargeFlag f : flagsOf(c)) if (wanted.contains(f)) return true;
        return false;
    }

    static String accountKey(DetectedCharge c) {
        return ChargeCandidate.instKey(c.getInstitution()) + "|" + (c.getAccountMask() == null ? "" : c.getAccountMask());
    }

    private static String blankTo(String v, String fallback) { return v == null || v.isBlank() ? fallback : v; }
}
