package com.marketai.card.benefits.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.detect.BenefitChangeDetector;
import com.marketai.card.benefits.detect.DetectionResult;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.extract.BenefitExtractor;
import com.marketai.card.benefits.extract.ExtractionResult;
import com.marketai.card.benefits.extract.SourceDocument;
import com.marketai.card.benefits.fetch.FetchResult;
import com.marketai.card.benefits.fetch.SourceFetcher;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.product.ProductResolution;
import com.marketai.card.benefits.repo.CardBenefitRefreshRunRepository;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.benefits.repo.CardBenefitSourceRepository;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.sync.service.ShutdownSignal;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the benefits refresh: for each card product in scope, fetch its official sources, skip what
 * has not changed, extract benefits from what has, and hand the extraction to the change detector.
 *
 * <p>One run at a time. The in-process flag stops two runs in this JVM; a RUNNING row younger than
 * {@code staleLockMinutes} stops one on another instance. The run log is written as it goes, and
 * the application's {@link ShutdownSignal} ends a run between sources rather than in the middle of
 * a write, leaving unfinished products to the next run.
 *
 * <p>A source's change validators (hash, ETag, Last-Modified) are saved only after the products
 * using it were extracted and applied, so a model failure never makes the next run think the
 * source was already handled.
 */
@Service
public class CardBenefitRefreshService {

    private static final Logger log = LoggerFactory.getLogger(CardBenefitRefreshService.class);

    /** Outcome of asking for a manual run. */
    public record Started(boolean started, Long runId, String message) {}

    private final CardBenefitRefreshRunRepository runs;
    private final CardBenefitSourceRepository sources;
    private final CardBenefitRepository benefits;
    private final CreditCardRepository cards;
    private final CardProductResolver resolver;
    private final SourceFetcher fetcher;
    private final BenefitExtractor extractor;
    private final BenefitChangeDetector detector;
    private final BenefitNotifier notifier;
    private final ShutdownSignal shutdown;
    private final CardBenefitsProperties props;
    private final ObjectMapper mapper;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "card-benefits-refresh");
        t.setDaemon(true);
        return t;
    });

    public CardBenefitRefreshService(CardBenefitRefreshRunRepository runs, CardBenefitSourceRepository sources,
                                     CardBenefitRepository benefits, CreditCardRepository cards,
                                     CardProductResolver resolver, SourceFetcher fetcher, BenefitExtractor extractor,
                                     BenefitChangeDetector detector, BenefitNotifier notifier, ShutdownSignal shutdown,
                                     CardBenefitsProperties props, ObjectMapper mapper) {
        this.runs = runs; this.sources = sources; this.benefits = benefits; this.cards = cards;
        this.resolver = resolver; this.fetcher = fetcher; this.extractor = extractor; this.detector = detector;
        this.notifier = notifier; this.shutdown = shutdown; this.props = props; this.mapper = mapper;
    }

    @PreDestroy
    void stop() {
        shutdown.markStopping();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    public boolean isRunning() { return running.get(); }

    // ── entry points ──

    /** Refresh the products behind one user's cards (or one card), in the background. */
    public Started startManual(Long userId, Long cardId, boolean force) {
        List<CreditCard> mine = cards.findByUserIdOrderByCreatedAtDesc(userId);
        if (cardId != null) mine = mine.stream().filter(c -> cardId.equals(c.getId())).toList();
        Set<String> keys = new TreeSet<>();
        for (CreditCard c : mine) keys.addAll(resolver.resolve(c).productKeys());
        if (keys.isEmpty()) {
            return new Started(false, null, "None of your cards is from an issuer whose benefits can be refreshed yet.");
        }
        return begin(RefreshTrigger.MANUAL, userId, keys, force, true);
    }

    /** The timer's entry: every product behind any user's card, run on the calling thread. */
    public Optional<CardBenefitRefreshRun> runScheduled() {
        Set<String> keys = new TreeSet<>();
        for (CreditCard c : cards.findAll()) keys.addAll(resolver.resolve(c).productKeys());
        if (keys.isEmpty()) {
            log.info("Card benefits refresh: no cards from a covered issuer, nothing to do");
            return Optional.empty();
        }
        Started s = begin(RefreshTrigger.SCHEDULED, null, keys, false, false);
        if (!s.started()) {
            runs.save(CardBenefitRefreshRun.builder().trigger(RefreshTrigger.SCHEDULED).status(RefreshStatus.SKIPPED)
                .startedAt(Instant.now()).finishedAt(Instant.now()).errors(s.message()).build());
            return Optional.empty();
        }
        return runs.findById(s.runId());
    }

    private Started begin(RefreshTrigger trigger, Long userId, Set<String> keys, boolean force, boolean async) {
        if (!running.compareAndSet(false, true)) {
            return new Started(false, null, "A benefits refresh is already running.");
        }
        CardBenefitRefreshRun run;
        try {
            Instant cutoff = Instant.now().minus(Duration.ofMinutes(props.getRefresh().getStaleLockMinutes()));
            if (runs.findFirstByStatusAndStartedAtAfter(RefreshStatus.RUNNING, cutoff).isPresent()) {
                running.set(false);
                return new Started(false, null, "A benefits refresh is already running.");
            }
            for (CardBenefitRefreshRun stale : runs.findByStatus(RefreshStatus.RUNNING)) {
                stale.setStatus(RefreshStatus.FAILED);
                stale.setFinishedAt(Instant.now());
                stale.setErrors("Abandoned: the process that started this run stopped without finishing it.");
                runs.save(stale);
            }
            run = runs.save(CardBenefitRefreshRun.builder().trigger(trigger).status(RefreshStatus.RUNNING)
                .requestedByUserId(userId).scopeJson(json(keys)).startedAt(Instant.now()).build());
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        Long runId = run.getId();
        if (async) {
            try {
                executor.submit(() -> execute(runId, keys, force));
            } catch (RuntimeException e) {
                finish(runId, RefreshStatus.FAILED, "Could not start: " + e.getMessage());
                running.set(false);
                throw e;
            }
            return new Started(true, runId, "Refresh started.");
        }
        execute(runId, keys, force);
        return new Started(true, runId, "Refresh finished.");
    }

    // ── the run ──

    private final class RunState {
        final CardBenefitRefreshRun run;
        final boolean force;
        final List<Map<String, Object>> sourceResults = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final Map<Long, CardBenefitSource> sourceById = new HashMap<>();
        final Map<Long, FetchResult> conditional = new HashMap<>();
        final Map<Long, FetchResult> full = new HashMap<>();
        final Set<Long> poisoned = new HashSet<>();
        final Set<Long> completed = new HashSet<>();
        final Map<String, List<BenefitNotifier.Holder>> audience = new HashMap<>();
        final Set<Long> skippedSources = new HashSet<>();
        final Set<String> productsSkipped = new TreeSet<>();
        boolean interrupted;
        int productsFailed;

        RunState(CardBenefitRefreshRun run, boolean force) { this.run = run; this.force = force; }
    }

    private void execute(Long runId, Set<String> keys, boolean force) {
        RunState st = null;
        boolean fatal = false;
        try {
            CardBenefitRefreshRun run = runs.findById(runId).orElseThrow();
            st = new RunState(run, force);
            buildAudience(st);
            for (String key : keys) {
                if (shutdown.isStopping()) { st.interrupted = true; break; }
                Optional<CardProduct> product = CardProductRegistry.byKey(key);
                if (product.isEmpty()) continue;
                try {
                    processProduct(st, product.get());
                } catch (RuntimeException e) {
                    if (shutdown.isShutdownFailure(e)) { st.interrupted = true; break; }
                    st.productsFailed++;
                    st.errors.add(key + ": " + describe(e));
                    log.warn("Card benefits refresh failed for {}", key, e);
                }
            }
            commitValidators(st);
        } catch (RuntimeException e) {
            fatal = true;
            if (st != null) st.errors.add("run aborted: " + describe(e));
            log.error("Card benefits refresh run {} aborted", runId, e);
        } finally {
            try {
                finalizeRun(runId, st, fatal);
            } catch (RuntimeException e) {
                log.error("Could not finalise card benefits run {}", runId, e);
            } finally {
                running.set(false);
            }
        }
    }

    private void buildAudience(RunState st) {
        for (CreditCard c : cards.findAll()) {
            ProductResolution r = resolver.resolve(c);
            for (CardProduct p : r.candidates()) {
                st.audience.computeIfAbsent(p.key(), k -> new ArrayList<>()).add(new BenefitNotifier.Holder(c.getUserId(), r.confirmed()));
            }
        }
    }

    private void processProduct(RunState st, CardProduct product) {
        List<CardBenefitSource> enabled = sources.findByIssuerIgnoreCaseAndEnabledTrue(product.issuer()).stream()
            .filter(s -> s.getProductKey() == null || s.getProductKey().equals(product.key())).toList();
        List<CardBenefitSource> srcs = new ArrayList<>();
        for (CardBenefitSource s : enabled) {
            if (s.isUrlVerified()) srcs.add(s); else recordSkipped(st, s);
        }
        if (enabled.isEmpty()) {
            st.productsFailed++;
            st.errors.add(product.key() + ": no enabled official source is registered");
            return;
        }
        // Issuer-wide documents (MITC, notices) cover every card of the bank, so on their own they say
        // nothing reliable about this one: a product needs a verified page or document of its own.
        if (srcs.stream().noneMatch(s -> product.key().equals(s.getProductKey()))) {
            st.productsSkipped.add(product.key());
            return;
        }

        for (CardBenefitSource s : srcs) {
            if (shutdown.isStopping()) { st.interrupted = true; return; }
            conditionalFetch(st, s);
        }
        boolean anyChanged = srcs.stream().anyMatch(s -> st.conditional.get(s.getId()).outcome() == SourceOutcome.FETCHED);
        boolean hasBenefits = benefits.existsByProductKeyAndRemovedAtIsNull(product.key());
        boolean needExtraction = st.force || anyChanged || !hasBenefits;
        boolean sourceProblem = srcs.stream().anyMatch(s -> isProblem(st.conditional.get(s.getId()).outcome()));

        if (!needExtraction) {
            if (!sourceProblem) touchVerified(product);
            st.run.setProductsProcessed(st.run.getProductsProcessed() + 1);
            return;
        }

        List<SourceDocument> docs = new ArrayList<>();
        int unreadable = 0;
        for (CardBenefitSource s : srcs) {
            FetchResult r = st.conditional.get(s.getId());
            if (r.outcome() == SourceOutcome.UNCHANGED) {
                if (shutdown.isStopping()) { st.interrupted = true; return; }
                r = st.full.computeIfAbsent(s.getId(), id -> fetcher.fetch(s, true));
            }
            if (r.outcome() == SourceOutcome.FETCHED && r.text() != null) {
                docs.add(new SourceDocument(s.getId(), s.getUrl(), s.getLabel() != null ? s.getLabel() : s.getUrl(), s.getDocumentKind(), r.text()));
            } else {
                unreadable++;
            }
        }
        if (docs.isEmpty()) {
            st.productsFailed++;
            st.errors.add(product.key() + ": none of its official sources could be read");
            return;
        }

        ExtractionResult ex = extractor.extract(product, docs);
        if (!ex.ok()) {
            srcs.forEach(s -> st.poisoned.add(s.getId()));
            st.productsFailed++;
            st.errors.add(product.key() + ": extraction failed — " + ex.error());
            return;
        }
        boolean coverage = unreadable == 0 && ex.complete() && docs.size() == srcs.size();
        DetectionResult det = detector.apply(product, ex.benefits(), coverage, st.run.getId(), Instant.now());
        srcs.forEach(src -> st.completed.add(src.getId()));
        st.run.setBenefitsAdded(st.run.getBenefitsAdded() + det.added);
        st.run.setBenefitsChanged(st.run.getBenefitsChanged() + det.changed);
        st.run.setBenefitsRemoved(st.run.getBenefitsRemoved() + det.removed);
        st.run.setBenefitsDiscontinued(st.run.getBenefitsDiscontinued() + det.discontinued);
        st.run.setProductsProcessed(st.run.getProductsProcessed() + 1);
        det.warnings.forEach(w -> st.errors.add(product.key() + ": " + w));
        ex.warnings().stream().limit(10).forEach(w -> st.errors.add(product.key() + ": " + w));
        runs.save(st.run);

        try {
            notifier.notifyChanges(product, det.materialEvents(), st.audience.getOrDefault(product.key(), List.of()), st.run.getId());
        } catch (RuntimeException e) {
            st.errors.add(product.key() + ": changes saved but notifying users failed — " + describe(e));
        }
    }

    /** A source whose URL was never confirmed official: noted in the run log, never requested. */
    private void recordSkipped(RunState st, CardBenefitSource s) {
        if (!st.skippedSources.add(s.getId())) return;
        log.info("Card benefits refresh: source {} ({}) {}", s.getId(), s.getUrl(), SourceFetcher.UNVERIFIED_URL);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sourceId", s.getId());
        row.put("url", s.getUrl());
        row.put("outcome", "SKIPPED");
        row.put("httpStatus", null);
        row.put("message", SourceFetcher.UNVERIFIED_URL);
        st.sourceResults.add(row);
    }

    private void conditionalFetch(RunState st, CardBenefitSource s) {
        if (st.conditional.containsKey(s.getId())) return;
        st.sourceById.put(s.getId(), s);
        FetchResult r = fetcher.fetch(s, false);
        st.conditional.put(s.getId(), r);

        st.run.setSourcesChecked(st.run.getSourcesChecked() + 1);
        if (r.outcome() == SourceOutcome.FETCHED) st.run.setSourcesChanged(st.run.getSourcesChanged() + 1);
        if (isProblem(r.outcome())) st.run.setSourcesFailed(st.run.getSourcesFailed() + 1);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sourceId", s.getId());
        row.put("url", s.getUrl());
        row.put("outcome", r.outcome().name());
        row.put("httpStatus", r.httpStatus());
        row.put("message", r.message());
        st.sourceResults.add(row);

        Instant now = Instant.now();
        s.setLastFetchedAt(now);
        s.setHttpStatus(r.httpStatus());
        s.setLastOutcome(r.outcome().name());
        s.setLastError(isProblem(r.outcome()) ? cap(r.message(), 500) : null);
        s.setConsecutiveFailures(isProblem(r.outcome()) ? s.getConsecutiveFailures() + 1 : 0);
        if (r.outcome() == SourceOutcome.FETCHED) s.setLastChangedAt(now);
        s.setUpdatedAt(now);
        sources.save(s);
    }

    /** Saves each fetched source's hash and validators — unless a product that used it did not finish. */
    private void commitValidators(RunState st) {
        for (var e : st.conditional.entrySet()) {
            FetchResult r = e.getValue();
            if (r.outcome() != SourceOutcome.FETCHED || st.poisoned.contains(e.getKey())) continue;
            // A fetched source whose products never reached extraction (failed or interrupted run)
            // keeps its old hash, so the next run reads it again.
            if (!st.completed.contains(e.getKey())) continue;
            CardBenefitSource s = st.sourceById.get(e.getKey());
            s.setContentHash(r.contentHash());
            s.setEtag(r.etag());
            s.setLastModifiedHeader(r.lastModified());
            sources.save(s);
        }
    }

    private void touchVerified(CardProduct product) {
        Instant now = Instant.now();
        for (CardBenefit b : benefits.findByProductKey(product.key())) {
            if (!b.isActive() || b.getVerificationStatus() == VerificationStatus.UNVERIFIED) continue;
            b.setLastVerifiedAt(now);
            benefits.save(b);
        }
    }

    private void finalizeRun(Long runId, RunState st, boolean fatal) {
        CardBenefitRefreshRun run = st != null ? st.run : runs.findById(runId).orElse(null);
        if (run == null) return;
        run.setFinishedAt(Instant.now());
        if (st != null) {
            run.setSourceResultsJson(json(st.sourceResults));
            if (st.interrupted) st.errors.add("stopped early because the application is shutting down; unfinished products are left for the next run");
            run.setErrors(st.errors.isEmpty() ? null : cap(String.join("\n", st.errors), 8000));
        }
        boolean problems = st != null && (!st.errors.isEmpty() || run.getSourcesFailed() > 0 || st.productsFailed > 0);
        boolean onlySkipped = st != null && !fatal && st.productsFailed == 0 && run.getProductsProcessed() == 0
            && !st.productsSkipped.isEmpty();
        if (onlySkipped) {
            run.setStatus(RefreshStatus.SKIPPED);
            String note = "No verified source URL for: " + String.join(", ", st.productsSkipped);
            run.setErrors(run.getErrors() == null ? note : cap(note + "\n" + run.getErrors(), 8000));
        } else if (fatal || (st != null && st.productsFailed > 0 && run.getProductsProcessed() == 0)) {
            run.setStatus(RefreshStatus.FAILED);
        } else {
            run.setStatus(problems ? RefreshStatus.PARTIAL : RefreshStatus.SUCCEEDED);
        }
        runs.save(run);
        log.info("Card benefits refresh {} {}: {} sources checked ({} changed, {} failed), {} products, +{} ~{} -{} x{}",
            runId, run.getStatus(), run.getSourcesChecked(), run.getSourcesChanged(), run.getSourcesFailed(),
            run.getProductsProcessed(), run.getBenefitsAdded(), run.getBenefitsChanged(), run.getBenefitsRemoved(),
            run.getBenefitsDiscontinued());
    }

    private void finish(Long runId, RefreshStatus status, String error) {
        runs.findById(runId).ifPresent(r -> {
            r.setStatus(status);
            r.setFinishedAt(Instant.now());
            r.setErrors(error);
            runs.save(r);
        });
    }

    private static boolean isProblem(SourceOutcome o) {
        return o == SourceOutcome.FAILED || o == SourceOutcome.BLOCKED || o == SourceOutcome.UNUSABLE;
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String describe(Exception e) {
        return e.getMessage() != null ? cap(e.getMessage(), 300) : e.getClass().getSimpleName();
    }

    private static String cap(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
