package com.marketai.decision.calc;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * An ascending, de-duplicated series of positive values by date (closes or NAVs). Non-positive
 * and null values are dropped on construction, so every calculation downstream can divide safely.
 */
public final class DatedSeries {

    private final List<LocalDate> dates;
    private final List<Double> values;

    private DatedSeries(List<LocalDate> dates, List<Double> values) {
        this.dates = dates;
        this.values = values;
    }

    public static DatedSeries of(Map<LocalDate, ? extends Number> points) {
        TreeMap<LocalDate, Double> sorted = new TreeMap<>();
        if (points != null) {
            points.forEach((d, v) -> {
                if (d != null && v != null && v.doubleValue() > 0 && Double.isFinite(v.doubleValue())) {
                    sorted.put(d, v.doubleValue());
                }
            });
        }
        return new DatedSeries(List.copyOf(sorted.keySet()), List.copyOf(sorted.values()));
    }

    public static DatedSeries empty() {
        return new DatedSeries(List.of(), List.of());
    }

    public int size() { return dates.size(); }
    public boolean isEmpty() { return dates.isEmpty(); }
    public List<LocalDate> dates() { return dates; }
    public List<Double> values() { return values; }
    public LocalDate firstDate() { return isEmpty() ? null : dates.get(0); }
    public LocalDate lastDate() { return isEmpty() ? null : dates.get(dates.size() - 1); }
    public Double last() { return isEmpty() ? null : values.get(values.size() - 1); }

    /** Only points dated on or before {@code asOf} — the guard against look-ahead in any replay. */
    public DatedSeries upTo(LocalDate asOf) {
        int end = 0;
        while (end < dates.size() && !dates.get(end).isAfter(asOf)) end++;
        return new DatedSeries(dates.subList(0, end), values.subList(0, end));
    }

    /** Points dated on or after {@code from}. */
    public DatedSeries since(LocalDate from) {
        int start = 0;
        while (start < dates.size() && dates.get(start).isBefore(from)) start++;
        return new DatedSeries(dates.subList(start, dates.size()), values.subList(start, values.size()));
    }

    /**
     * The value on {@code target}, or the nearest earlier one no more than {@code maxGapDays}
     * before it (weekends and holidays have no print). Null when there is a real hole.
     */
    public Double valueOnOrBefore(LocalDate target, int maxGapDays) {
        Double found = null;
        LocalDate foundDate = null;
        for (int i = 0; i < dates.size(); i++) {
            if (dates.get(i).isAfter(target)) break;
            found = values.get(i);
            foundDate = dates.get(i);
        }
        if (foundDate == null || ChronoUnit.DAYS.between(foundDate, target) > maxGapDays) return null;
        return found;
    }

    /** Date of the newest point on or before {@code target}; null when none. */
    public LocalDate dateOnOrBefore(LocalDate target) {
        LocalDate found = null;
        for (LocalDate d : dates) {
            if (d.isAfter(target)) break;
            found = d;
        }
        return found;
    }

    /** True when the series genuinely reaches back {@code years} from its last point. */
    public boolean covers(int years) {
        return !isEmpty() && !firstDate().isAfter(lastDate().minusYears(years).plusDays(15));
    }

    /** Pairs of same-day simple returns for this series and {@code other}, on their common dates. */
    public AlignedReturns alignWith(DatedSeries other) {
        Map<LocalDate, Double> b = new TreeMap<>();
        for (int i = 0; i < other.size(); i++) b.put(other.dates.get(i), other.values.get(i));
        List<LocalDate> common = new ArrayList<>();
        List<double[]> pairs = new ArrayList<>();
        for (int i = 0; i < size(); i++) {
            Double bv = b.get(dates.get(i));
            if (bv != null) {
                common.add(dates.get(i));
                pairs.add(new double[]{values.get(i), bv});
            }
        }
        List<Double> fr = new ArrayList<>();
        List<Double> br = new ArrayList<>();
        List<LocalDate> rd = new ArrayList<>();
        for (int i = 1; i < pairs.size(); i++) {
            long gap = ChronoUnit.DAYS.between(common.get(i - 1), common.get(i));
            if (gap <= 0 || gap > SeriesMath.MAX_DAILY_GAP_DAYS) continue;
            fr.add(pairs.get(i)[0] / pairs.get(i - 1)[0] - 1);
            br.add(pairs.get(i)[1] / pairs.get(i - 1)[1] - 1);
            rd.add(common.get(i));
        }
        return new AlignedReturns(rd, fr, br);
    }

    /** Same-day returns of two series over their common dates. */
    public record AlignedReturns(List<LocalDate> dates, List<Double> a, List<Double> b) {
        public int size() { return dates.size(); }
    }
}
