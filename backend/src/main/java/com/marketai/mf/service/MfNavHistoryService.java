package com.marketai.mf.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.repository.MfNavHistoryRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Historical NAV ingestion from MFAPI.in — a free, key-less mirror of AMFI's per-scheme NAV
 * archive, typically covering the whole life of the scheme.
 *
 * <p>AMFI's own NAVAll.txt only carries *today's* NAV, so trailing returns and volatility were
 * previously not computable from anything we stored. This fills that gap.
 *
 * <p>Uses the same {@code WebClient.Builder} injection as {@code AmfiNavService} and
 * {@code YahooFinanceClient} rather than introducing another HTTP stack.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfNavHistoryService {

    private static final String HISTORY_URL = "https://api.mfapi.in/mf/{schemeCode}";
    private static final DateTimeFormatter MFAPI_DATE =
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH);

    private final WebClient.Builder webClientBuilder;
    private final MfNavHistoryRepository navHistoryRepository;
    private final HoldingRepository holdingRepository;

    /**
     * Fetch the full NAV history for a scheme and store only the dates we don't already have.
     * Idempotent — running twice inserts nothing the second time.
     *
     * <p>The HTTP call to MFAPI runs outside any database transaction so slow upstream I/O never
     * pins a pool connection; only the deduplicated batch insert opens a short transaction.
     *
     * @return number of new rows stored; 0 if the scheme is unknown, the call failed, or we
     *         were already up to date. Never throws: a dead upstream must not break a caller
     *         (notably the nightly refresh loop).
     */
    public int fetchAndStoreHistory(String schemeCode) {
        if (schemeCode == null || schemeCode.trim().isEmpty()) return 0;
        String code = schemeCode.trim();

        List<NavPoint> points = fetchHistory(code);
        if (points.isEmpty()) return 0;

        java.util.function.Supplier<Integer> persist = () -> {
            Set<LocalDate> existing = new HashSet<>(navHistoryRepository.findDatesBySchemeCode(code));
            List<MfNavHistory> toInsert = new ArrayList<>();
            for (NavPoint p : points) {
                if (existing.contains(p.date)) continue;
                existing.add(p.date); // MFAPI has been observed to repeat a date; don't insert it twice
                toInsert.add(MfNavHistory.builder()
                        .schemeCode(code)
                        .date(p.date)
                        .nav(p.nav)
                        .build());
            }

            if (toInsert.isEmpty()) {
                log.debug("MF NAV history for {} already up to date ({} rows)", code, points.size());
                return 0;
            }
            store(toInsert);
            log.info("MF NAV history {}: stored {} new of {} points returned", code, toInsert.size(), points.size());
            return toInsert.size();
        };

        if (txTemplate == null) return persist.get();
        Integer res = txTemplate.execute(status -> persist.get());
        return res != null ? res : 0;
    }

    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    private org.springframework.transaction.support.TransactionTemplate txTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionManager(org.springframework.transaction.PlatformTransactionManager tm) {
        this.txTemplate = tm != null ? new org.springframework.transaction.support.TransactionTemplate(tm) : null;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPerformance(MfPerformanceService performance) {
        this.performance = performance;
    }

    private MfPerformanceService performance;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A first fetch is thousands of NAVs. Saved through JPA (identity ids) each was its own
     * round trip to the remote database, minutes per scheme; one batched insert sends them
     * together.
     */
    private void store(List<MfNavHistory> rows) {
        try {
            insert(rows);
        } finally {
            // After the insert, so a figure worked out meanwhile is not kept from the old history.
            if (performance != null) rows.stream().map(MfNavHistory::getSchemeCode).distinct().forEach(performance::forget);
        }
    }

    private void insert(List<MfNavHistory> rows) {
        if (jdbc == null) {
            navHistoryRepository.saveAll(rows);
            return;
        }
        jdbc.batchUpdate("insert into mf_nav_history (date, nav, scheme_code) values (?, ?, ?)", rows, 500, (ps, r) -> {
            ps.setObject(1, r.getDate());
            ps.setBigDecimal(2, r.getNav());
            ps.setString(3, r.getSchemeCode());
        });
    }

    /** Date of the most recently stored NAV for a scheme, if any. */
    public Optional<LocalDate> latestNavDate(String schemeCode) {
        if (schemeCode == null || schemeCode.trim().isEmpty()) return Optional.empty();
        return navHistoryRepository.findTopBySchemeCodeOrderByDateDesc(schemeCode.trim())
                .map(MfNavHistory::getDate);
    }

    /**
     * The NAV that applies to a request made on {@code date}: the NAV published for that day, or for
     * the next business day when none was (a weekend or holiday). Empty when the scheme's history
     * does not reach that far yet — never an older NAV, which would price the request wrongly.
     * History is fetched once when nothing is stored for the scheme.
     */
    public Optional<MfNavHistory> navApplicableOn(String schemeCode, LocalDate date, int maxDaysAfter) {
        if (schemeCode == null || schemeCode.trim().isEmpty() || date == null) return Optional.empty();
        String code = schemeCode.trim();
        Optional<MfNavHistory> hit = navHistoryRepository.findFirstBySchemeCodeAndDateGreaterThanEqualOrderByDateAsc(code, date);
        if (hit.isEmpty() && navHistoryRepository.countBySchemeCode(code) == 0) {
            fetchAndStoreHistory(code);
            hit = navHistoryRepository.findFirstBySchemeCodeAndDateGreaterThanEqualOrderByDateAsc(code, date);
        }
        return hit.filter(h -> !h.getDate().isAfter(date.plusDays(Math.max(0, maxDaysAfter))));
    }

    /**
     * As {@link #navApplicableOn}, reading only what is already stored — no fetch, no write. For a
     * dry run, which must not change anything.
     */
    public Optional<MfNavHistory> storedNavApplicableOn(String schemeCode, LocalDate date, int maxDaysAfter) {
        if (schemeCode == null || schemeCode.trim().isEmpty() || date == null) return Optional.empty();
        return navHistoryRepository.findFirstBySchemeCodeAndDateGreaterThanEqualOrderByDateAsc(schemeCode.trim(), date)
            .filter(h -> !h.getDate().isAfter(date.plusDays(Math.max(0, maxDaysAfter))));
    }

    /** Stored NAVs for a scheme between two dates inclusive, oldest first; no fetch. */
    public List<com.marketai.mf.entity.MfNavHistory> storedSeries(String schemeCode, LocalDate from, LocalDate to) {
        if (schemeCode == null || schemeCode.isBlank() || from == null || to == null) return List.of();
        return navHistoryRepository.findBySchemeCodeAndDateBetweenOrderByDateAsc(schemeCode.trim(), from, to);
    }

    /** Most recently stored NAV for a scheme, if any history has been fetched for it. */
    public Optional<BigDecimal> latestNav(String schemeCode) {
        if (schemeCode == null || schemeCode.trim().isEmpty()) return Optional.empty();
        return navHistoryRepository.findTopBySchemeCodeOrderByDateDesc(schemeCode.trim())
                .map(MfNavHistory::getNav);
    }

    /**
     * Writes the latest stored NAV back onto every holding linked to this scheme code, across
     * all users. This is the missing step that made MF "current value" freeze at the
     * import-time cost basis forever: NAV history was being fetched and stored nightly, but
     * nothing ever applied it back to {@code Holding.currentPrice}.
     *
     * @return number of holdings actually updated (a holding already at the latest NAV is left
     *         alone rather than rewritten).
     */
    @Transactional
    public int syncHoldingValuations(String schemeCode) {
        if (schemeCode == null || schemeCode.trim().isEmpty()) return 0;
        Optional<MfNavHistory> latest = navHistoryRepository.findTopBySchemeCodeOrderByDateDesc(schemeCode.trim());
        if (latest.isEmpty() || latest.get().getNav() == null || latest.get().getNav().signum() <= 0) return 0;
        BigDecimal nav = latest.get().getNav();
        java.time.LocalDate navDate = latest.get().getDate();

        List<Holding> holdings = holdingRepository.findByAmfiSchemeCode(schemeCode.trim());
        int updated = 0;
        for (Holding h : holdings) {
            if (h.getCurrentPrice() != null && nav.compareTo(h.getCurrentPrice()) == 0
                    && navDate != null && navDate.equals(h.getPriceAsOf())) continue;
            h.applyPrice(nav, navDate);
            h.setUpdatedAt(LocalDateTime.now());
            holdingRepository.save(h);
            updated++;
        }
        return updated;
    }

    /**
     * Raw fetch + parse, with no persistence. Returns an empty list on any network or parse
     * failure — an empty history is reported honestly as "no data", never padded.
     */
    List<NavPoint> fetchHistory(String schemeCode) {
        List<NavPoint> out = new ArrayList<>();
        try {
            JsonNode root = webClientBuilder.build().get()
                    .uri(HISTORY_URL, schemeCode)
                    .header("User-Agent", "Mozilla/5.0")
                    .header("Accept", "application/json")
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(java.time.Duration.ofSeconds(30));

            if (root == null) {
                log.warn("MFAPI returned no body for scheme {}", schemeCode);
                return out;
            }
            JsonNode data = root.at("/data");
            if (!data.isArray() || data.size() == 0) {
                log.warn("MFAPI returned no NAV history for scheme {}", schemeCode);
                return out;
            }

            int skipped = 0;
            for (JsonNode point : data) {
                String dateText = point.at("/date").asText(null);
                String navText = point.at("/nav").asText(null);
                if (dateText == null || navText == null) { skipped++; continue; }
                try {
                    BigDecimal nav = new BigDecimal(navText.trim());
                    // MFAPI emits "0" / "0.00000" for days a scheme wasn't yet priced. A zero
                    // NAV is not a real observation and would wreck any return calculation.
                    if (nav.compareTo(BigDecimal.ZERO) <= 0) { skipped++; continue; }
                    out.add(new NavPoint(LocalDate.parse(dateText.trim(), MFAPI_DATE), nav));
                } catch (Exception malformed) {
                    skipped++;
                }
            }
            if (skipped > 0) {
                log.debug("MFAPI scheme {}: skipped {} unusable NAV points", schemeCode, skipped);
            }
        } catch (Exception e) {
            log.warn("MF NAV history fetch failed for scheme {}: {}", schemeCode, e.getMessage());
            return new ArrayList<>();
        }
        return out;
    }

    static class NavPoint {
        final LocalDate date;
        final BigDecimal nav;
        NavPoint(LocalDate date, BigDecimal nav) { this.date = date; this.nav = nav; }
    }
}
