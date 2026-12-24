package com.marketai.mf.service;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.mf.dto.MfPerformanceMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Where a fund stands among its SEBI-category peers, from NAV history we hold.
 *
 * <p>Peers are the open-ended, growth-option schemes in the same AMFI category and the same
 * plan (direct vs regular — their expense ratios differ, so mixing them would skew ranks).
 * Peer NAV histories are fetched in the background the first time a category is asked for;
 * until enough have landed the comparison says so instead of ranking against a handful.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfPeerComparisonService {

    /** Fewer ranked peers than this and a percentile means little. */
    static final int MIN_PEERS = 8;
    /** Upper bound on peers fetched per category — keeps the first load bounded. */
    private static final int MAX_PEERS = 80;
    private static final long SNAPSHOT_TTL_HOURS = 12;
    private static final long NAV_STALE_DAYS = 10;

    private final AmfiNavService amfiNavService;
    private final MfNavHistoryService navHistoryService;
    private final MfPerformanceService performanceService;

    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();
    private final Set<String> loading = ConcurrentHashMap.newKeySet();

    private record Snapshot(Instant at, List<PeerMetrics> peers, int universe) {}
    public record PeerMetrics(String schemeCode, String name, MfPerformanceMetrics m) {}

    /** One trailing window: the fund's figure, the peer median, and its rank (1 = best). */
    public record WindowRank(String window, BigDecimal fund, BigDecimal categoryMedian, int rank, int ranked) {
        /** 0 = best, 100 = worst. */
        public int percentileFromTop() { return ranked <= 1 ? 0 : (int) Math.round((rank - 1) * 100.0 / (ranked - 1)); }
        public String quartileLabel() {
            int p = percentileFromTop();
            return p <= 25 ? "top quartile" : p <= 50 ? "second quartile" : p <= 75 ? "third quartile" : "bottom quartile";
        }
    }

    public record Comparison(String schemeCode, String schemeName, String category, String plan,
                             int peersInCategory, int peersWithHistory, boolean peerDataLoading,
                             MfPerformanceMetrics fund, List<WindowRank> ranks, List<PeerMetrics> leaders) {
        public Optional<WindowRank> rank(String window) { return ranks.stream().filter(r -> r.window.equals(window)).findFirst(); }
    }

    /** Empty when the scheme is not in the AMFI list (unlinked, or the list has not loaded yet). */
    public Optional<Comparison> compare(String schemeCode) {
        if (schemeCode == null || schemeCode.isBlank()) return Optional.empty();
        AmfiNavResult self = amfiNavService.findByCode(schemeCode.trim());
        if (self == null || self.getCategory() == null) return Optional.empty();

        boolean direct = isDirect(self.getSchemeName());
        List<AmfiNavResult> universe = amfiNavService.all().stream()
                .filter(r -> self.getCategory().equals(r.getCategory()))
                .filter(r -> r.getSchemeType() == null || "Open Ended".equals(r.getSchemeType()))
                .filter(r -> isGrowth(r.getSchemeName()) && isDirect(r.getSchemeName()) == direct)
                .filter(r -> !r.getSchemeCode().equals(self.getSchemeCode()))
                .limit(MAX_PEERS)
                .toList();

        String key = self.getCategory() + "|" + direct;
        Snapshot snap = snapshots.get(key);
        // Building a snapshot reads the full NAV history of up to 80 peers. On the request path
        // that held the badge's request (and its connection) for minutes, once per category,
        // so it is built in the background; until then the comparison says peers are loading.
        if (snap == null || snap.at().isBefore(Instant.now().minus(SNAPSHOT_TTL_HOURS, ChronoUnit.HOURS))) {
            loadInBackground(key, universe);
            snap = snapshots.getOrDefault(key, snap != null ? snap : new Snapshot(Instant.now(), List.of(), universe.size()));
        }

        var lastNav = navHistoryService.latestNavDate(self.getSchemeCode());
        if (lastNav.isEmpty()) {
            // Nothing to judge the fund on without it: the first time, wait for the download.
            navHistoryService.fetchAndStoreHistory(self.getSchemeCode());
        } else if (lastNav.get().isBefore(LocalDate.now().minusDays(3))) {
            // Only missing the latest days: this answer uses the history on hand, the next one the
            // newer NAVs, so the download stays off the request path.
            String code = self.getSchemeCode();
            if (fetching.add(code)) background.execute(() -> {
                try { navHistoryService.fetchAndStoreHistory(code); }
                catch (Exception e) { log.debug("NAV history fetch failed for {}: {}", code, e.getMessage()); }
                finally { fetching.remove(code); }
            });
        }
        MfPerformanceMetrics fund = performanceService.getPerformance(self.getSchemeCode());

        List<WindowRank> ranks = new ArrayList<>();
        rankWindow("1Y", fund, snap.peers(), MfPerformanceMetrics::getReturn1Y).ifPresent(ranks::add);
        rankWindow("3Y", fund, snap.peers(), MfPerformanceMetrics::getReturn3YCagr).ifPresent(ranks::add);
        rankWindow("5Y", fund, snap.peers(), MfPerformanceMetrics::getReturn5YCagr).ifPresent(ranks::add);

        // Leaders by 3Y CAGR (1Y when the category is too young for 3Y) — candidates for a switch.
        Function<MfPerformanceMetrics, BigDecimal> leadBy = snap.peers().stream()
                .filter(p -> p.m().getReturn3YCagr() != null).count() >= MIN_PEERS
                ? MfPerformanceMetrics::getReturn3YCagr : MfPerformanceMetrics::getReturn1Y;
        List<PeerMetrics> leaders = snap.peers().stream()
                .filter(p -> leadBy.apply(p.m()) != null)
                .sorted(Comparator.comparing((PeerMetrics p) -> leadBy.apply(p.m())).reversed())
                .limit(3).toList();

        return Optional.of(new Comparison(self.getSchemeCode(), self.getSchemeName(), self.getCategory(),
                direct ? "Direct" : "Regular", universe.size(), snap.peers().size(),
                loading.contains(key) || snap.peers().size() < universe.size(), fund, ranks, leaders));
    }

    /**
     * Metrics of the category peers already loaded for this scheme (same category, plan and
     * growth option; the scheme itself excluded). Empty until {@link #compare} has loaded them.
     */
    public List<PeerMetrics> peersOf(String schemeCode) {
        if (schemeCode == null) return List.of();
        AmfiNavResult self = amfiNavService.findByCode(schemeCode.trim());
        if (self == null || self.getCategory() == null) return List.of();
        Snapshot snap = snapshots.get(self.getCategory() + "|" + isDirect(self.getSchemeName()));
        if (snap == null) return List.of();
        return snap.peers().stream().filter(p -> !p.schemeCode().equals(self.getSchemeCode())).toList();
    }

    /** The strongest funds in a category, or none yet while its histories load. */
    public record CategoryLeaders(String category, List<PeerMetrics> leaders, boolean loading) {}

    /**
     * Direct growth plans in an AMFI category ranked by 3-year return (1-year when too few have
     * three years), optionally only those whose name contains {@code nameHas}. Reads only what
     * is already stored; a category not loaded yet starts loading and comes back empty.
     */
    public CategoryLeaders leaders(String category, String nameHas, int n) {
        String has = nameHas == null ? null : nameHas.toLowerCase(Locale.ENGLISH);
        List<AmfiNavResult> universe = amfiNavService.all().stream()
                .filter(r -> category.equals(r.getCategory()))
                .filter(r -> r.getSchemeType() == null || "Open Ended".equals(r.getSchemeType()))
                .filter(r -> isGrowth(r.getSchemeName()) && isDirect(r.getSchemeName()))
                .filter(r -> has == null || r.getSchemeName().toLowerCase(Locale.ENGLISH).contains(has))
                .limit(MAX_PEERS)
                .toList();
        if (universe.isEmpty()) return new CategoryLeaders(category, List.of(), false);
        String key = category + "|true" + (has == null ? "" : "|" + has);
        Snapshot snap = snapshots.get(key);
        if (snap == null || snap.at().isBefore(Instant.now().minus(SNAPSHOT_TTL_HOURS, ChronoUnit.HOURS))) {
            loadInBackground(key, universe);
        }
        if (snap == null) return new CategoryLeaders(category, List.of(), true);
        Function<MfPerformanceMetrics, BigDecimal> by = snap.peers().stream()
                .filter(p -> p.m().getReturn3YCagr() != null).count() >= Math.min(MIN_PEERS, Math.max(3, snap.peers().size() / 2))
                ? MfPerformanceMetrics::getReturn3YCagr : MfPerformanceMetrics::getReturn1Y;
        List<PeerMetrics> top = snap.peers().stream()
                .filter(p -> by.apply(p.m()) != null)
                .sorted(Comparator.comparing((PeerMetrics p) -> by.apply(p.m())).reversed())
                .limit(n).toList();
        return new CategoryLeaders(category, top, loading.contains(key));
    }

    /** Every Direct Growth scheme of one AMFI category with its metrics, as stored. */
    public record CategorySnapshot(String category, List<PeerMetrics> peers, int universe, boolean loading, Instant builtAt) {}

    /**
     * All Direct Growth, open-ended schemes of an AMFI category with metrics from stored NAV
     * history. Starts a background load when the snapshot is missing or old; until then it
     * returns what is on hand (possibly nothing) with {@code loading} set.
     */
    public CategorySnapshot category(String category) {
        List<AmfiNavResult> universe = amfiNavService.all().stream()
                .filter(r -> category.equals(r.getCategory()))
                .filter(r -> r.getSchemeType() == null || "Open Ended".equals(r.getSchemeType()))
                .filter(r -> isGrowth(r.getSchemeName()) && isDirect(r.getSchemeName()))
                .limit(MAX_PEERS)
                .toList();
        String key = category + "|true";
        Snapshot snap = snapshots.get(key);
        if (!universe.isEmpty() && (snap == null || snap.at().isBefore(Instant.now().minus(SNAPSHOT_TTL_HOURS, ChronoUnit.HOURS)))) {
            loadInBackground(key, universe);
        }
        return new CategorySnapshot(category, snap == null ? List.of() : snap.peers(), universe.size(),
                loading.contains(key), snap == null ? null : snap.at());
    }

    /** Distinct AMFI category names in the current scheme list. */
    public List<String> categories() {
        return amfiNavService.all().stream().map(AmfiNavResult::getCategory).filter(Objects::nonNull).distinct().sorted().toList();
    }

    private Optional<WindowRank> rankWindow(String window, MfPerformanceMetrics fund, List<PeerMetrics> peers,
                                            Function<MfPerformanceMetrics, BigDecimal> metric) {
        BigDecimal mine = metric.apply(fund);
        if (mine == null) return Optional.empty();
        List<BigDecimal> values = new ArrayList<>(peers.stream().map(p -> metric.apply(p.m())).filter(Objects::nonNull).toList());
        if (values.size() < MIN_PEERS) return Optional.empty();
        long better = values.stream().filter(v -> v.compareTo(mine) > 0).count();
        values.add(mine);
        values.sort(Comparator.naturalOrder());
        BigDecimal median = values.get(values.size() / 2);
        return Optional.of(new WindowRank(window, mine, median, (int) better + 1, values.size()));
    }

    /** Metrics for peers whose history is already stored — no network on the request path. */
    private Snapshot buildSnapshot(List<AmfiNavResult> universe) {
        List<PeerMetrics> out = new ArrayList<>();
        for (AmfiNavResult r : universe) {
            MfPerformanceMetrics m = performanceService.getPerformance(r.getSchemeCode());
            if (m.getObservationCount() > 0) out.add(new PeerMetrics(r.getSchemeCode(), r.getSchemeName(), m));
        }
        return new Snapshot(Instant.now(), out, universe.size());
    }

    /**
     * One category loads at a time. A thread per category let a page of fund badges start
     * several at once, each downloading dozens of histories and holding a database connection.
     */
    private final java.util.Set<String> fetching = java.util.concurrent.ConcurrentHashMap.newKeySet();

    java.util.concurrent.Executor background = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mf-peer-load");
        t.setDaemon(true);
        return t;
    });

    private void loadInBackground(String key, List<AmfiNavResult> universe) {
        if (!loading.add(key)) return;
        background.execute(() -> {
            try {
                for (AmfiNavResult r : universe) {
                    var last = navHistoryService.latestNavDate(r.getSchemeCode());
                    if (last.isEmpty() || last.get().isBefore(LocalDate.now().minusDays(NAV_STALE_DAYS))) {
                        navHistoryService.fetchAndStoreHistory(r.getSchemeCode());
                    }
                }
                snapshots.put(key, buildSnapshot(universe));
                log.info("MF peer histories loaded for {} ({} schemes)", key, universe.size());
            } catch (Exception e) {
                log.warn("MF peer history load failed for {}: {}", key, e.getMessage());
            } finally {
                loading.remove(key);
            }
        });
    }

    public static boolean isDirect(String name) {
        return name != null && name.toLowerCase(Locale.ENGLISH).contains("direct");
    }

    public static boolean isGrowth(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ENGLISH);
        return n.contains("growth") && !n.contains("idcw") && !n.contains("dividend") && !n.contains("bonus");
    }
}
