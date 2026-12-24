package com.marketai.mf.service;

import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Trailing returns, volatility and drawdown for a mutual fund, computed from the NAV history in
 * {@code mf_nav_history} — never from a factsheet figure and never extrapolated.
 *
 * <p>Design rule: a window we cannot actually cover returns null. Reporting a "5Y return"
 * derived from two years of NAVs would be a fabricated financial value, so each window is
 * gated independently on the real span of stored data.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfPerformanceService {

    /** Indian MF trading days per year, the standard annualisation factor for daily vol. */
    private static final double TRADING_DAYS_PER_YEAR = 252d;

    /** Risk-free annual rate proxy (India 91-day T-bill yield ~6.5%). */
    private static final double RISK_FREE_ANNUAL_PCT = 6.5d;

    /**
     * How far before the requested window start we'll accept the base observation. NAV is not
     * published on weekends/holidays, so the exact anniversary is usually missing and the
     * nearest earlier day is the correct base. Beyond ~2 weeks it means a real hole in the
     * data, and silently using it would quietly stretch the window (a "3Y" number actually
     * measured over 3y+2m). We return null instead.
     */
    private static final int MAX_BASE_GAP_DAYS = 15;

    /**
     * Below this, a stddev of daily returns is too noisy to publish as "annualised volatility".
     * ~6 weeks of trading days.
     */
    private static final int MIN_OBSERVATIONS_FOR_VOLATILITY = 30;

    /**
     * Consecutive observations more than a week apart are not a "daily" return; including one
     * would inflate the daily stddev. Such pairs are dropped from the volatility sample.
     */
    private static final int MAX_DAILY_GAP_DAYS = 7;

    private final MfNavHistoryRepository navHistoryRepository;

    /**
     * Performance for a scheme from stored NAV history.
     *
     * @return metrics with nulls wherever the data doesn't support the figure; never null itself
     */
    @Transactional(readOnly = true)
    public MfPerformanceMetrics getPerformance(String schemeCode) {
        if (schemeCode == null || schemeCode.trim().isEmpty()) {
            return empty(schemeCode);
        }
        String code = schemeCode.trim();
        // A fund's whole NAV history is thousands of rows; it changes once a day, when new NAVs
        // are stored (which drops the copy here), so the figures are reused until then.
        Computed c = reuse ? computed.get(code) : null;
        if (c != null && System.currentTimeMillis() - c.at() < REUSE_MS) return c.metrics();
        List<MfNavHistory> history = navHistoryRepository.findBySchemeCodeOrderByDateAsc(code);
        MfPerformanceMetrics m = computeFrom(schemeCode, history);
        if (reuse) computed.put(code, new Computed(m, System.currentTimeMillis()));
        return m;
    }

    /** New NAVs were stored for this scheme: its figures are worked out again on the next request. */
    public void forget(String schemeCode) {
        if (schemeCode != null) computed.remove(schemeCode.trim());
    }

    private record Computed(MfPerformanceMetrics metrics, long at) {}
    private static final long REUSE_MS = 6 * 60 * 60 * 1000L;
    private final java.util.concurrent.ConcurrentHashMap<String, Computed> computed = new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Value("${app.mf.reuse-performance:true}")
    private boolean reuse;

    /**
     * Pure computation over an ascending-by-date NAV series. Separated from the repository so
     * the maths is unit-testable without a database.
     */
    public MfPerformanceMetrics computeFrom(String schemeCode, List<MfNavHistory> history) {
        if (history == null || history.isEmpty()) return empty(schemeCode);

        List<MfNavHistory> asc = new ArrayList<>(history);
        asc.sort(Comparator.comparing(MfNavHistory::getDate));

        int n = asc.size();
        LocalDate first = asc.get(0).getDate();
        LocalDate last = asc.get(n - 1).getDate();
        BigDecimal endNav = asc.get(n - 1).getNav();

        MfPerformanceMetrics.DataQuality quality;
        if (!first.isAfter(last.minusYears(5))) {
            quality = MfPerformanceMetrics.DataQuality.FULL;
        } else if (!first.isAfter(last.minusYears(1))) {
            quality = MfPerformanceMetrics.DataQuality.PARTIAL;
        } else {
            quality = MfPerformanceMetrics.DataQuality.INSUFFICIENT;
        }

        BigDecimal r1 = trailingReturn(asc, endNav, last, 1, false);
        BigDecimal r3 = trailingReturn(asc, endNav, last, 3, true);
        BigDecimal r5 = trailingReturn(asc, endNav, last, 5, true);
        // Volatility and downside deviation are measured over the same trailing window as the
        // return they are divided into. Using the whole history here (as before) paired a 3Y return
        // with, say, 12 years of volatility, and made Sharpe incomparable between young and old funds.
        String riskWindow = r3 != null ? "3Y" : r1 != null ? "1Y" : null;
        List<MfNavHistory> riskSample = riskWindow == null ? asc
                : asc.subList(Math.max(0, indexOfLastOnOrBefore(asc, last.minusYears("3Y".equals(riskWindow) ? 3 : 1))), n);
        BigDecimal vol = annualisedVolatility(riskSample);
        BigDecimal downsideVol = annualisedDownsideDeviation(riskSample);
        BigDecimal basisReturn = r3 != null ? r3 : r1;
        BigDecimal maxDd3 = r3 != null ? maxDrawdown(asc.subList(Math.max(0, indexOfLastOnOrBefore(asc, last.minusYears(3))), n)) : null;

        BigDecimal sharpe = null;
        if (basisReturn != null && vol != null && vol.signum() > 0) {
            double s = (basisReturn.doubleValue() - RISK_FREE_ANNUAL_PCT) / vol.doubleValue();
            if (!Double.isNaN(s) && !Double.isInfinite(s)) {
                sharpe = BigDecimal.valueOf(s).setScale(2, RoundingMode.HALF_UP);
            }
        }
        BigDecimal sortino = null;
        if (basisReturn != null && downsideVol != null && downsideVol.signum() > 0) {
            double s = (basisReturn.doubleValue() - RISK_FREE_ANNUAL_PCT) / downsideVol.doubleValue();
            if (!Double.isNaN(s) && !Double.isInfinite(s)) {
                sortino = BigDecimal.valueOf(s).setScale(2, RoundingMode.HALF_UP);
            }
        }

        RollingStats roll1 = rollingStats(asc, 1, false);
        RollingStats roll3 = rollingStats(asc, 3, true);
        RollingStats roll5 = rollingStats(asc, 5, true);

        return MfPerformanceMetrics.builder()
                .schemeCode(schemeCode)
                .return1Y(r1)
                .return3YCagr(r3)
                .return5YCagr(r5)
                .annualisedVolatility(vol)
                .maxDrawdownPercent(maxDrawdown(asc))
                .maxDrawdown3YPercent(maxDd3)
                .sharpeRatio(sharpe)
                .sortinoRatio(sortino)
                .riskWindow(riskWindow)
                .rolling1YAvg(roll1 != null ? roll1.avg : null)
                .rolling1YMin(roll1 != null ? roll1.min : null)
                .rolling1YMax(roll1 != null ? roll1.max : null)
                .rolling3YAvg(roll3 != null ? roll3.avg : null)
                .rolling3YMin(roll3 != null ? roll3.min : null)
                .rolling3YMax(roll3 != null ? roll3.max : null)
                .rolling5YAvg(roll5 != null ? roll5.avg : null)
                .rolling5YMin(roll5 != null ? roll5.min : null)
                .rolling5YMax(roll5 != null ? roll5.max : null)
                .firstNavDate(first)
                .lastNavDate(last)
                .observationCount(n)
                .dataQuality(quality)
                .build();
    }

    /**
     * Trailing return over {@code years}, annualised (CAGR) when asked. Null unless the stored
     * history genuinely reaches back that far.
     */
    private BigDecimal trailingReturn(List<MfNavHistory> asc, BigDecimal endNav,
                                      LocalDate last, int years, boolean annualise) {
        LocalDate target = last.minusYears(years);
        LocalDate first = asc.get(0).getDate();

        // The whole point: no data older than the window start means no such return exists.
        if (first.isAfter(target)) return null;

        int idx = indexOfLastOnOrBefore(asc, target);
        if (idx < 0) return null;

        MfNavHistory base = asc.get(idx);
        if (base.getDate().isBefore(target.minusDays(MAX_BASE_GAP_DAYS))) return null;

        BigDecimal startNav = base.getNav();
        if (startNav == null || startNav.compareTo(BigDecimal.ZERO) <= 0) return null;
        if (endNav == null || endNav.compareTo(BigDecimal.ZERO) <= 0) return null;

        double ratio = endNav.doubleValue() / startNav.doubleValue();
        double pct = annualise
                ? (Math.pow(ratio, 1d / years) - 1d) * 100d
                : (ratio - 1d) * 100d;

        if (Double.isNaN(pct) || Double.isInfinite(pct)) return null;
        return BigDecimal.valueOf(pct).setScale(2, RoundingMode.HALF_UP);
    }

    /** Index of the newest observation dated on or before {@code target}; -1 if none. */
    private int indexOfLastOnOrBefore(List<MfNavHistory> asc, LocalDate target) {
        int found = -1;
        for (int i = 0; i < asc.size(); i++) {
            if (asc.get(i).getDate().isAfter(target)) break;
            found = i;
        }
        return found;
    }

    /** Sample stddev of daily NAV returns × √252, as a %. Null when the sample is too thin. */
    private BigDecimal annualisedVolatility(List<MfNavHistory> asc) {
        if (asc.size() < MIN_OBSERVATIONS_FOR_VOLATILITY) return null;

        List<Double> returns = new ArrayList<>();
        for (int i = 1; i < asc.size(); i++) {
            MfNavHistory prev = asc.get(i - 1);
            MfNavHistory cur = asc.get(i);
            if (prev.getNav() == null || cur.getNav() == null) continue;
            double p = prev.getNav().doubleValue();
            if (p <= 0) continue;
            long gap = java.time.temporal.ChronoUnit.DAYS.between(prev.getDate(), cur.getDate());
            if (gap <= 0 || gap > MAX_DAILY_GAP_DAYS) continue;
            returns.add(cur.getNav().doubleValue() / p - 1d);
        }
        if (returns.size() < 2) return null;

        double mean = 0d;
        for (double r : returns) mean += r;
        mean /= returns.size();

        double sumSq = 0d;
        for (double r : returns) sumSq += (r - mean) * (r - mean);
        double sd = Math.sqrt(sumSq / (returns.size() - 1)); // sample stddev

        double vol = sd * Math.sqrt(TRADING_DAYS_PER_YEAR) * 100d;
        if (Double.isNaN(vol) || Double.isInfinite(vol)) return null;
        return BigDecimal.valueOf(vol).setScale(2, RoundingMode.HALF_UP);
    }

    /** Annualised downside deviation of daily returns below the daily risk-free threshold, as a %. */
    private BigDecimal annualisedDownsideDeviation(List<MfNavHistory> asc) {
        if (asc.size() < MIN_OBSERVATIONS_FOR_VOLATILITY) return null;
        double dailyTarget = Math.pow(1d + RISK_FREE_ANNUAL_PCT / 100d, 1d / TRADING_DAYS_PER_YEAR) - 1d;
        List<Double> downSq = new ArrayList<>();
        int count = 0;
        for (int i = 1; i < asc.size(); i++) {
            MfNavHistory prev = asc.get(i - 1);
            MfNavHistory cur = asc.get(i);
            if (prev.getNav() == null || cur.getNav() == null) continue;
            double p = prev.getNav().doubleValue();
            if (p <= 0) continue;
            long gap = java.time.temporal.ChronoUnit.DAYS.between(prev.getDate(), cur.getDate());
            if (gap <= 0 || gap > MAX_DAILY_GAP_DAYS) continue;
            count++;
            double r = cur.getNav().doubleValue() / p - 1d;
            if (r < dailyTarget) {
                double diff = r - dailyTarget;
                downSq.add(diff * diff);
            }
        }
        if (count < 2 || downSq.isEmpty()) return null;
        double sumDown = 0d;
        for (double sq : downSq) sumDown += sq;
        double dd = Math.sqrt(sumDown / count) * Math.sqrt(TRADING_DAYS_PER_YEAR) * 100d;
        if (Double.isNaN(dd) || Double.isInfinite(dd)) return null;
        return BigDecimal.valueOf(dd).setScale(2, RoundingMode.HALF_UP);
    }

    private record RollingStats(BigDecimal avg, BigDecimal min, BigDecimal max) {}

    /** O(N) two-pointer rolling return stats across every valid window in the stored NAV series. */
    private RollingStats rollingStats(List<MfNavHistory> asc, int years, boolean annualise) {
        if (asc.size() < 2) return null;
        LocalDate firstDate = asc.get(0).getDate();
        LocalDate lastDate = asc.get(asc.size() - 1).getDate();
        if (firstDate.isAfter(lastDate.minusYears(years))) return null;

        int baseIdx = 0;
        double sum = 0d;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        int count = 0;

        for (int i = 0; i < asc.size(); i++) {
            MfNavHistory end = asc.get(i);
            if (end.getNav() == null || end.getNav().compareTo(BigDecimal.ZERO) <= 0) continue;
            LocalDate target = end.getDate().minusYears(years);
            if (firstDate.isAfter(target)) continue;

            while (baseIdx + 1 < i && !asc.get(baseIdx + 1).getDate().isAfter(target)) {
                baseIdx++;
            }
            MfNavHistory base = asc.get(baseIdx);
            if (base.getDate().isAfter(target) || base.getDate().isBefore(target.minusDays(MAX_BASE_GAP_DAYS))) {
                continue;
            }
            if (base.getNav() == null || base.getNav().compareTo(BigDecimal.ZERO) <= 0) continue;

            double ratio = end.getNav().doubleValue() / base.getNav().doubleValue();
            double pct = annualise ? (Math.pow(ratio, 1d / years) - 1d) * 100d : (ratio - 1d) * 100d;
            if (Double.isNaN(pct) || Double.isInfinite(pct)) continue;

            sum += pct;
            if (pct < min) min = pct;
            if (pct > max) max = pct;
            count++;
        }
        if (count == 0) return null;
        return new RollingStats(
            BigDecimal.valueOf(sum / count).setScale(2, RoundingMode.HALF_UP),
            BigDecimal.valueOf(min).setScale(2, RoundingMode.HALF_UP),
            BigDecimal.valueOf(max).setScale(2, RoundingMode.HALF_UP));
    }

    /** Largest peak-to-trough decline over the whole stored series, as a positive %. */
    private BigDecimal maxDrawdown(List<MfNavHistory> asc) {
        if (asc.size() < 2) return null;

        double peak = -1d;
        double worst = 0d;
        for (MfNavHistory h : asc) {
            if (h.getNav() == null) continue;
            double nav = h.getNav().doubleValue();
            if (nav <= 0) continue;
            if (nav > peak) {
                peak = nav;
            } else if (peak > 0) {
                double dd = (peak - nav) / peak;
                if (dd > worst) worst = dd;
            }
        }
        if (peak <= 0) return null;
        return BigDecimal.valueOf(worst * 100d).setScale(2, RoundingMode.HALF_UP);
    }

    private MfPerformanceMetrics empty(String schemeCode) {
        return MfPerformanceMetrics.builder()
                .schemeCode(schemeCode)
                .observationCount(0)
                .dataQuality(MfPerformanceMetrics.DataQuality.INSUFFICIENT)
                .build();
    }
}
