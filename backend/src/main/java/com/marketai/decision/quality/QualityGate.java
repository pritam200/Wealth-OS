package com.marketai.decision.quality;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.QualityCheck;
import com.marketai.decision.scoring.StockFundamentals;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Automated checks run before any recommendation is shown. A failed critical check blocks the
 * decision (the engine returns INSUFFICIENT DATA); a failed non-critical one lowers the data grade.
 */
public final class QualityGate {

    /** Business days a price may lag before it is stale. */
    public static final int MAX_SESSIONS_BEHIND = 3;
    /** Days after quarter end by which the next quarter's results are normally filed (SEBI LODR: 45, +buffer). */
    public static final int MAX_QUARTER_AGE_DAYS = 150;
    public static final int MAX_NAV_AGE_BUSINESS_DAYS = 5;
    /** Below this, growth and momentum over a long horizon measure one market phase (VR's 3-year rule). */
    public static final double MIN_YEARS_FOR_LONG_VIEW = 3.0;

    private QualityGate() {}

    public record StockData(Double quotePrice, String seriesStatus, int sessionsBehind, DatedSeries closes,
                            LocalDate today, StockFundamentals fundamentals, Horizon horizon) {}

    public record FundData(boolean linkedToAmfi, boolean growthOption, DatedSeries nav, LocalDate today,
                           Double amfiNav, LocalDate amfiNavDate, int peersWithHistory, boolean indexFund) {}

    public static List<QualityCheck> stock(StockData d) {
        List<QualityCheck> out = new ArrayList<>();
        DatedSeries s = d.closes();
        boolean hasPrice = s != null && !s.isEmpty();
        out.add(hasPrice ? QualityCheck.pass("Price history present", true, s.size() + " validated daily bars")
                : QualityCheck.fail("Price history present", true, "No validated daily prices are stored for this symbol."));
        if (!hasPrice) return out;

        boolean fresh = !"STALE_DATA".equals(d.seriesStatus()) && d.sessionsBehind() <= MAX_SESSIONS_BEHIND;
        out.add(fresh ? QualityCheck.pass("Price is current", true, "Last close " + s.lastDate())
                : QualityCheck.fail("Price is current", true, "Last close " + s.lastDate() + " is " + d.sessionsBehind() + " sessions behind."));
        out.add("INSUFFICIENT_DATA".equals(d.seriesStatus())
                ? QualityCheck.fail("Price series validated", true, "The stored series failed validation (gaps or bad prints).")
                : QualityCheck.pass("Price series validated", true, "Status " + d.seriesStatus()));
        out.add(s.lastDate().isAfter(d.today())
                ? QualityCheck.fail("No look-ahead", true, "The series contains a bar dated after today.")
                : QualityCheck.pass("No look-ahead", true, "Every bar is dated on or before " + d.today()));

        if (d.quotePrice() != null && d.quotePrice() > 0) {
            double diff = Math.abs(d.quotePrice() / s.last() - 1);
            // The two prices come from the same provider (Yahoo quote vs stored daily close), so this is a
            // consistency check, not independent verification; intraday moves up to a 20% circuit are real.
            out.add(diff <= 0.20
                    ? QualityCheck.pass("Quote consistent with last close", false, String.format(Locale.ROOT, "%.1f%% apart (same provider — not an independent check)", diff * 100))
                    : QualityCheck.fail("Quote consistent with last close", true, String.format(Locale.ROOT, "Live quote and last close differ by %.0f%% — beyond any exchange circuit; one is wrong.", diff * 100)));
        }
        out.add(QualityCheck.fail("Independent price source", false,
                "Only Yahoo Finance is connected; NSE/BSE bhavcopy cross-checking is not available."));

        if (d.horizon() != null && d.horizon().isLongTerm()) {
            double years = ChronoUnit.DAYS.between(s.firstDate(), s.lastDate()) / 365.25;
            out.add(years >= MIN_YEARS_FOR_LONG_VIEW
                    ? QualityCheck.pass("History long enough for the horizon", false, String.format(Locale.ROOT, "%.1f years of prices", years))
                    : QualityCheck.fail("History long enough for the horizon", false, String.format(Locale.ROOT,
                            "Only %.1f years of prices for a %s view — trend and drawdown measures over a short record describe one market phase.",
                            years, d.horizon().label())));
        }

        StockFundamentals f = d.fundamentals();
        if (f != null && f.pb() != null && f.pb() < 0) {
            out.add(QualityCheck.fail("Positive book value", true,
                    "Price-to-book is negative (net worth below zero): valuation ratios invert, so the stock would read as cheap because its equity is negative."));
        }
        boolean needsFundamentals = d.horizon() != Horizon.SHORT;
        if (f == null || (f.roe() == null && f.eps() == null && f.revenueGrowth() == null)) {
            out.add(QualityCheck.fail("Fundamentals present", needsFundamentals, "No reported fundamentals are available."));
        } else {
            out.add(QualityCheck.pass("Fundamentals present", needsFundamentals, "Source: " + f.source()));
            if (f.mostRecentQuarter() != null) {
                long age = ChronoUnit.DAYS.between(f.mostRecentQuarter(), d.today());
                boolean ok = age <= MAX_QUARTER_AGE_DAYS;
                boolean veryOld = age > 400;
                out.add(ok ? QualityCheck.pass("Fundamentals current", false, "Latest quarter " + f.mostRecentQuarter())
                        : QualityCheck.fail("Fundamentals current", needsFundamentals && veryOld,
                                "Latest reported quarter " + f.mostRecentQuarter() + " is " + age + " days old" + (veryOld ? " — over a year out of date." : " — a newer result is probably filed.")));
            } else {
                out.add(QualityCheck.fail("Fundamentals current", false, "The provider gave no reporting period for the fundamentals."));
            }
            if (!f.anomalies().isEmpty()) {
                out.add(QualityCheck.fail("Fundamentals plausible", false, String.join(" ", f.anomalies())));
            } else {
                out.add(QualityCheck.pass("Fundamentals plausible", false, "All values within plausible ranges"));
            }
        }
        return out;
    }

    public static List<QualityCheck> fund(FundData d) {
        List<QualityCheck> out = new ArrayList<>();
        out.add(d.linkedToAmfi() ? QualityCheck.pass("Linked to an AMFI scheme", true, "Scheme code resolved")
                : QualityCheck.fail("Linked to an AMFI scheme", true, "This holding is not matched to an AMFI scheme, so its NAV record cannot be read."));
        if (!d.linkedToAmfi()) return out;
        out.add(d.growthOption() ? QualityCheck.pass("Growth option", true, "NAV includes all returns")
                : QualityCheck.fail("Growth option", true, "IDCW/dividend NAVs drop on each payout, so returns from them understate the fund. Analyse the Growth option."));

        DatedSeries nav = d.nav();
        boolean has = nav != null && nav.size() >= 250;
        out.add(has ? QualityCheck.pass("NAV history present", true, nav.size() + " NAVs from " + nav.firstDate())
                : QualityCheck.fail("NAV history present", true, "Under a year of NAV history is stored."));
        if (!has) return out;

        long behind = businessDaysBetween(nav.lastDate(), d.today());
        out.add(behind <= MAX_NAV_AGE_BUSINESS_DAYS
                ? QualityCheck.pass("NAV is current", true, "Latest NAV " + nav.lastDate())
                : QualityCheck.fail("NAV is current", true, "Latest stored NAV " + nav.lastDate() + " is " + behind + " business days old."));
        out.add(nav.lastDate().isAfter(d.today())
                ? QualityCheck.fail("No look-ahead", true, "A NAV is dated after today.")
                : QualityCheck.pass("No look-ahead", true, "Every NAV is dated on or before " + d.today()));

        if (d.amfiNav() != null && d.amfiNavDate() != null) {
            Double hist = nav.valueOnOrBefore(d.amfiNavDate(), 0);
            if (hist == null) {
                out.add(QualityCheck.fail("NAV cross-check (AMFI vs history)", false,
                        "AMFI's NAV for " + d.amfiNavDate() + " is not in the stored history yet, so the two could not be compared."));
            } else {
                double diff = Math.abs(hist / d.amfiNav() - 1);
                out.add(diff <= 0.005
                        ? QualityCheck.pass("NAV cross-check (AMFI vs history)", false, String.format(Locale.ROOT, "AMFI NAVAll and mfapi.in history agree for %s (%.2f%% apart)", d.amfiNavDate(), diff * 100))
                        : QualityCheck.fail("NAV cross-check (AMFI vs history)", true, String.format(Locale.ROOT, "AMFI NAVAll (%.4f) and stored history (%.4f) disagree for %s.", d.amfiNav(), hist, d.amfiNavDate())));
            }
        } else {
            out.add(QualityCheck.fail("NAV cross-check (AMFI vs history)", false, "AMFI's current NAV was not available to compare."));
        }

        int jumps = 0;
        List<Double> v = nav.values();
        for (int i = Math.max(1, v.size() - 756); i < v.size(); i++) if (Math.abs(v.get(i) / v.get(i - 1) - 1) > 0.15) jumps++;
        out.add(jumps == 0 ? QualityCheck.pass("No anomalous NAV moves", false, "No daily move over 15% in 3 years")
                : QualityCheck.fail("No anomalous NAV moves", false, jumps + " daily NAV move(s) over 15% in 3 years — possible bad prints or a scheme merger."));

        if (!d.indexFund()) {
            out.add(d.peersWithHistory() >= 8
                    ? QualityCheck.pass("Category peers available", false, d.peersWithHistory() + " peers with NAV history")
                    : QualityCheck.fail("Category peers available", false, "Only " + d.peersWithHistory() + " category peers have NAV history loaded — ranks are not computed yet."));
        }
        return out;
    }

    /**
     * VERIFIED needs every check to pass, including at least one independent cross-check;
     * INSUFFICIENT when any critical check fails.
     */
    public static DataGrade grade(List<QualityCheck> checks) {
        if (checks.stream().anyMatch(QualityCheck::blocking)) return DataGrade.INSUFFICIENT;
        boolean allPass = checks.stream().allMatch(QualityCheck::passed);
        boolean crossChecked = checks.stream().anyMatch(c -> c.passed() && c.name().toLowerCase(Locale.ROOT).contains("cross-check"));
        return allPass && crossChecked ? DataGrade.VERIFIED : DataGrade.PARTIALLY_VERIFIED;
    }

    static long businessDaysBetween(LocalDate from, LocalDate to) {
        long n = 0;
        for (LocalDate d = from.plusDays(1); !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek().getValue() < 6) n++;
        }
        return n;
    }
}
