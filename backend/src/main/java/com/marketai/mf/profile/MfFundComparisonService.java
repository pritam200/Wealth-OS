package com.marketai.mf.profile;

import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.MfPerformanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Measures a fund against its benchmark index: trailing returns for both over the same windows,
 * the difference between them, and the expense ratio the fund charges. The benchmark's return is
 * taken from its stored daily closes, which is a price index: dividends in the index are not
 * included, so the comparison is slightly unkind to the index.
 */
@Service
@RequiredArgsConstructor
public class MfFundComparisonService {

    static final String DEFAULT_BENCHMARK_SYMBOL = "^NSEI";
    static final String DEFAULT_BENCHMARK_NAME = "Nifty 50 (price index)";
    static final String OVERLAP_UNAVAILABLE =
        "UNAVAILABLE: the fund's holdings disclosure is not ingested, so overlap with the benchmark is not computed.";
    private static final int LOOKBACK_YEARS = 6;
    private static final int STALE_BENCHMARK_DAYS = 10;

    private final MfPerformanceService performanceService;
    private final MfSchemeProfileRepository profileRepo;
    private final PriceHistoryRepository priceHistoryRepo;

    @Transactional(readOnly = true)
    public FundComparison compare(String schemeCode) {
        String code = normalise(schemeCode);
        MfPerformanceMetrics fund = performanceService.getPerformance(code);
        MfSchemeProfile profile = profileRepo.findBySchemeCode(code).orElse(null);

        String symbol = profile != null && hasText(profile.getBenchmarkSymbol()) ? profile.getBenchmarkSymbol() : DEFAULT_BENCHMARK_SYMBOL;
        String name = profile != null && hasText(profile.getBenchmarkName()) ? profile.getBenchmarkName()
            : symbol.equals(DEFAULT_BENCHMARK_SYMBOL) ? DEFAULT_BENCHMARK_NAME : symbol;

        List<String> notes = new ArrayList<>();
        LocalDate today = LocalDate.now();
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        for (PriceHistory bar : priceHistoryRepo.findDailyBySymbolsAndDateBetween(
                Set.of(symbol), today.minusYears(LOOKBACK_YEARS), today)) {
            if (bar.getDate() != null && bar.getClose() != null && bar.getClose().signum() > 0) {
                closes.put(bar.getDate(), bar.getClose());
            }
        }
        List<MfNavHistory> series = closes.entrySet().stream()
            .map(e -> MfNavHistory.builder().schemeCode(symbol).date(e.getKey()).nav(e.getValue()).build())
            .toList();
        MfPerformanceMetrics bench = performanceService.computeFrom(symbol, series);
        LocalDate benchLast = closes.isEmpty() ? null : closes.lastKey();

        boolean benchAvailable = !closes.isEmpty();
        if (!benchAvailable) {
            notes.add("No daily price history is stored for " + symbol + ", so benchmark returns are unavailable.");
        } else if (fund.getLastNavDate() != null && benchLast != null
                && ChronoUnit.DAYS.between(benchLast, fund.getLastNavDate()) > STALE_BENCHMARK_DAYS) {
            notes.add("The benchmark's last close (" + benchLast + ") is more than " + STALE_BENCHMARK_DAYS
                + " days older than the fund's last NAV, so the windows are not aligned.");
        }

        BigDecimal er = profile != null ? profile.getExpenseRatioPercent() : null;
        if (er == null) notes.add("Expense ratio not recorded. Enter it from the fund's factsheet.");

        return FundComparison.builder()
            .schemeCode(code)
            .benchmarkSymbol(symbol)
            .benchmarkName(name)
            .benchmarkAvailable(benchAvailable)
            .benchmarkLastDate(benchLast)
            .benchmarkObservations(closes.size())
            .fund1Y(fund.getReturn1Y())
            .benchmark1Y(benchAvailable ? bench.getReturn1Y() : null)
            .excess1Y(excess(fund.getReturn1Y(), benchAvailable ? bench.getReturn1Y() : null))
            .fund3YCagr(fund.getReturn3YCagr())
            .benchmark3YCagr(benchAvailable ? bench.getReturn3YCagr() : null)
            .excess3YCagr(excess(fund.getReturn3YCagr(), benchAvailable ? bench.getReturn3YCagr() : null))
            .fund5YCagr(fund.getReturn5YCagr())
            .benchmark5YCagr(benchAvailable ? bench.getReturn5YCagr() : null)
            .excess5YCagr(excess(fund.getReturn5YCagr(), benchAvailable ? bench.getReturn5YCagr() : null))
            .expenseRatioPercent(er)
            .expenseRatioStatus(er != null ? "RECORDED" : "NOT_RECORDED")
            .expenseRatioSource(profile != null ? profile.getExpenseRatioSource() : null)
            .expenseRatioAsOf(profile != null ? profile.getExpenseRatioAsOf() : null)
            .constituentOverlapPercent(null)
            .constituentOverlapStatus(OVERLAP_UNAVAILABLE)
            .notes(notes)
            .build();
    }

    @Transactional
    public FundComparison saveProfile(String schemeCode, SchemeProfileUpdate update) {
        String code = normalise(schemeCode);
        MfSchemeProfile profile = profileRepo.findBySchemeCode(code)
            .orElseGet(() -> MfSchemeProfile.builder().schemeCode(code).build());
        if (update.expenseRatioPercent() != null) {
            profile.setExpenseRatioPercent(update.expenseRatioPercent().setScale(3, RoundingMode.HALF_UP));
            profile.setExpenseRatioSource(hasText(update.expenseRatioSource()) ? update.expenseRatioSource().trim() : null);
            profile.setExpenseRatioAsOf(update.expenseRatioAsOf() != null ? update.expenseRatioAsOf() : LocalDate.now());
        }
        if (update.benchmarkSymbol() != null) {
            profile.setBenchmarkSymbol(update.benchmarkSymbol().trim().toUpperCase(Locale.ROOT));
            profile.setBenchmarkName(hasText(update.benchmarkName()) ? update.benchmarkName().trim() : null);
        }
        profile.setUpdatedAt(LocalDateTime.now());
        profileRepo.save(profile);
        return compare(code);
    }

    private static String normalise(String schemeCode) {
        if (!hasText(schemeCode)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A scheme code is required.");
        return schemeCode.trim();
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static BigDecimal excess(BigDecimal fund, BigDecimal benchmark) {
        return fund == null || benchmark == null ? null : fund.subtract(benchmark).setScale(2, RoundingMode.HALF_UP);
    }
}
