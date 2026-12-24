package com.marketai.card.benefits.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.detect.BenefitChangeDetector;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.extract.BenefitExtractor;
import com.marketai.card.benefits.extract.ExtractedBenefit;
import com.marketai.card.benefits.extract.ExtractionResult;
import com.marketai.card.benefits.extract.SourceDocument;
import com.marketai.card.benefits.fetch.FetchResult;
import com.marketai.card.benefits.fetch.SourceFetcher;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.repo.*;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.notification.NotificationService;
import com.marketai.notification.UserNotificationRepository;
import com.marketai.sync.service.ShutdownSignal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The refresh end to end with a fake fetcher and a fake extractor: no network, no model. Runs
 * outside a test transaction so the background thread sees what the test saved.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:benefits-refresh;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@DisplayName("Card benefits refresh service")
class CardBenefitRefreshServiceTest {

    @Autowired private CardBenefitRefreshRunRepository runs;
    @Autowired private CardBenefitSourceRepository sources;
    @Autowired private CardBenefitRepository benefits;
    @Autowired private CardBenefitVersionRepository versions;
    @Autowired private CardVariantChoiceRepository choices;
    @Autowired private CreditCardRepository cards;
    @Autowired private UserNotificationRepository notifications;

    private final Map<String, FetchResult> conditional = new ConcurrentHashMap<>();
    private final Map<String, FetchResult> full = new ConcurrentHashMap<>();
    private final AtomicInteger extractions = new AtomicInteger();
    private volatile BenefitExtractor extractorBehaviour;
    private SourceFetcher fetcher;
    private ShutdownSignal shutdown;
    private CardBenefitRefreshService service;
    private CardBenefitsProperties props;

    @BeforeEach
    void setUp() {
        clean();
        props = new CardBenefitsProperties();
        new SourceSeeder(sources, props).seed();
        shutdown = new ShutdownSignal();
        fetcher = mock(SourceFetcher.class);
        when(fetcher.fetch(any(CardBenefitSource.class), anyBoolean())).thenAnswer(inv -> {
            CardBenefitSource s = inv.getArgument(0);
            boolean ignore = inv.getArgument(1);
            Map<String, FetchResult> table = ignore ? full : conditional;
            FetchResult r = table.get(s.getUrl());
            return r != null ? r : FetchResult.of(SourceOutcome.FAILED, 404, "HTTP 404", s.getUrl());
        });
        extractorBehaviour = (product, docs) -> ExtractionResult.ok(List.of(
            benefit(product, "Domestic lounge access", BenefitCategory.LOUNGE, "2 per quarter"),
            benefit(product, "Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999 plus GST")), true, List.of());
        BenefitExtractor counting = (product, docs) -> {
            extractions.incrementAndGet();
            return extractorBehaviour.extract(product, docs);
        };
        ObjectMapper mapper = new ObjectMapper();
        service = new CardBenefitRefreshService(runs, sources, benefits, cards, new CardProductResolver(choices), fetcher, counting,
            new BenefitChangeDetector(benefits, versions, mapper, props),
            new BenefitNotifier(new NotificationService(notifications)), shutdown, props, mapper);
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        notifications.deleteAll(); versions.deleteAll(); benefits.deleteAll(); runs.deleteAll(); choices.deleteAll();
        cards.deleteAll(); sources.deleteAll();
    }

    private static ExtractedBenefit benefit(CardProduct p, String name, BenefitCategory cat, String value) {
        return new ExtractedBenefit(p.cardName(), p.variant(), name, cat, name + " description for the card", value, null, null,
            null, null, null, null, null, "https://www.indusind.bank.in/x.html", "doc", null, null,
            VerificationStatus.VERIFIED, "quote of at least twenty characters", null);
    }

    private static final String TEXT = "Official document text. ".repeat(60);

    private static FetchResult fetched(String url, String hash) {
        return new FetchResult(SourceOutcome.FETCHED, 200, TEXT, hash, "\"etag-" + hash + "\"", null, null, url);
    }

    private static FetchResult unchanged(String url) {
        return new FetchResult(SourceOutcome.UNCHANGED, 304, null, null, null, null, "not modified", url);
    }

    private void everySourceReturns(boolean freshContent, String hash) {
        for (CardBenefitSource s : sources.findAll()) {
            conditional.put(s.getUrl(), freshContent ? fetched(s.getUrl(), hash + s.getId()) : unchanged(s.getUrl()));
            full.put(s.getUrl(), fetched(s.getUrl(), hash + s.getId()));
        }
    }

    private CreditCard card(Long userId, String name, String issuer) {
        return cards.save(CreditCard.builder().userId(userId).name(name).issuer(issuer).lastFour("2166").build());
    }

    private CardBenefitRefreshRun awaitFinished(Long runId) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            CardBenefitRefreshRun r = runs.findById(runId).orElseThrow();
            if (r.getStatus() != RefreshStatus.RUNNING) return r;
            Thread.sleep(25);
        }
        throw new AssertionError("run did not finish");
    }

    @Test
    void aScheduledRunFetchesExtractsStoresAndNotifiesTheHolder() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getTrigger()).isEqualTo(RefreshTrigger.SCHEDULED);
        assertThat(run.getStatus()).isEqualTo(RefreshStatus.SUCCEEDED);
        assertThat(run.getFinishedAt()).isNotNull();
        assertThat(run.getProductsProcessed()).isEqualTo(1);
        assertThat(run.getBenefitsAdded()).isEqualTo(2);
        assertThat(run.getSourcesChecked()).as("legend page plus four issuer-wide documents").isEqualTo(5);
        assertThat(run.getSourceResultsJson()).contains("FETCHED");
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2);
        assertThat(extractions).hasValue(1);

        assertThat(notifications.findTop100ByUserIdOrderByCreatedAtDesc(11L)).singleElement().satisfies(n -> {
            assertThat(n.getType()).isEqualTo(BenefitNotifier.TYPE);
            assertThat(n.getTitle()).contains("IndusInd Legend");
            assertThat(n.getBody()).contains("New benefit: Domestic lounge access (2 per quarter)");
        });
        for (CardBenefitSource s : sources.findAll()) {
            if (conditional.get(s.getUrl()).outcome() == SourceOutcome.FETCHED && s.getLastOutcome() != null) {
                assertThat(s.getContentHash()).as(s.getUrl()).isNotNull();
                assertThat(s.getEtag()).isNotNull();
                assertThat(s.isUrlVerified()).isTrue();
            }
        }
    }

    @Test
    void anUnchangedSecondRunSkipsExtractionAndKeepsTheBenefitsFresh() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        service.runScheduled();
        long versionsAfterFirst = versions.count();
        everySourceReturns(false, "h1");

        CardBenefitRefreshRun second = service.runScheduled().orElseThrow();

        assertThat(second.getStatus()).isEqualTo(RefreshStatus.SUCCEEDED);
        assertThat(extractions).as("no model call when nothing changed").hasValue(1);
        assertThat(versions.count()).isEqualTo(versionsAfterFirst);
        assertThat(second.getSourcesChanged()).isZero();
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).allSatisfy(b ->
            assertThat(b.getLastVerifiedAt()).isAfterOrEqualTo(second.getStartedAt()));
    }

    @Test
    void aChangedSourceIsReExtractedAndTheChangeNotified() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        service.runScheduled();
        everySourceReturns(true, "h2");
        extractorBehaviour = (p, d) -> ExtractionResult.ok(List.of(
            benefit(p, "Domestic lounge access", BenefitCategory.LOUNGE, "1 per quarter"),
            benefit(p, "Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999 plus GST")), true, List.of());

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getBenefitsChanged()).isEqualTo(1);
        assertThat(extractions).hasValue(2);
        assertThat(notifications.findTop100ByUserIdOrderByCreatedAtDesc(11L)).hasSize(2)
            .anySatisfy(n -> assertThat(n.getBody()).contains("2 per quarter").contains("1 per quarter"));
    }

    @Test
    void aFailedExtractionLeavesBenefitsAndSourceValidatorsAlone() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        service.runScheduled();
        everySourceReturns(true, "h2");
        extractorBehaviour = (p, d) -> ExtractionResult.failed("model did not return JSON", List.of());

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getStatus()).isIn(RefreshStatus.PARTIAL, RefreshStatus.FAILED);
        assertThat(run.getErrors()).contains("extraction failed");
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2)
            .allSatisfy(b -> assertThat(b.getMissingRuns()).isZero());
        assertThat(sources.findAll()).allSatisfy(s ->
            assertThat(Objects.toString(s.getContentHash(), "")).as("hash of the read that failed must not be remembered").doesNotEndWith("h2" + s.getId()));

        extractorBehaviour = (p, d) -> ExtractionResult.ok(List.of(benefit(p, "Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999 plus GST"),
            benefit(p, "Domestic lounge access", BenefitCategory.LOUNGE, "2 per quarter")), true, List.of());
        CardBenefitRefreshRun retry = service.runScheduled().orElseThrow();
        assertThat(retry.getSourcesChanged()).as("the failed read is retried because its hash was never saved").isPositive();
    }

    @Test
    void anUnusableSourceMakesTheRunPartialButTheOthersAreStillRead() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        String page = sources.findAll().stream().filter(s -> "INDUSIND_LEGEND".equals(s.getProductKey())).findFirst().orElseThrow().getUrl();
        conditional.put(page, FetchResult.of(SourceOutcome.UNUSABLE, 200, "page is rendered by JavaScript", page));
        full.put(page, conditional.get(page));

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getStatus()).isEqualTo(RefreshStatus.PARTIAL);
        assertThat(run.getSourcesFailed()).isEqualTo(1);
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(2);
        assertThat(sources.findByUrl(page).orElseThrow().getLastOutcome()).isEqualTo("UNUSABLE");
    }

    @Test
    void benefitsAreNotRemovedWhileASourceIsUnreadable() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        service.runScheduled();
        everySourceReturns(true, "h2");
        String page = sources.findAll().stream().filter(s -> "INDUSIND_LEGEND".equals(s.getProductKey())).findFirst().orElseThrow().getUrl();
        conditional.put(page, FetchResult.of(SourceOutcome.FAILED, 503, "HTTP 503", page));
        extractorBehaviour = (p, d) -> ExtractionResult.ok(List.of(benefit(p, "Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 9,999 plus GST")), true, List.of());

        service.runScheduled();
        service.runScheduled();
        service.runScheduled();

        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).allSatisfy(b -> assertThat(b.isActive()).isTrue());
    }

    @Test
    void anUnconfirmedVariantRefreshesEveryCandidateAndSaysConfirmInTheNotification() {
        card(12L, "IndusInd", "IndusInd Bank");
        everySourceReturns(true, "h1");

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getProductsProcessed()).isEqualTo(3);
        assertThat(benefits.findAll()).extracting(CardBenefit::getProductKey).contains("INDUSIND_LEGEND", "INDUSIND_TIGER", "INDUSIND_PINNACLE");
        assertThat(notifications.findTop100ByUserIdOrderByCreatedAtDesc(12L)).hasSize(3)
            .allSatisfy(n -> assertThat(n.getBody()).contains("Confirm which variant"));
    }

    @Test
    void manualRefreshIsScopedToTheUsersOwnCards() throws Exception {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        CreditCard other = card(99L, "HDFC Regalia Gold", "HDFC");
        everySourceReturns(true, "h1");

        CardBenefitRefreshService.Started s = service.startManual(11L, null, false);
        assertThat(s.started()).isTrue();
        CardBenefitRefreshRun run = awaitFinished(s.runId());

        assertThat(run.getTrigger()).isEqualTo(RefreshTrigger.MANUAL);
        assertThat(run.getRequestedByUserId()).isEqualTo(11L);
        assertThat(run.getScopeJson()).contains("INDUSIND_LEGEND").doesNotContain("HDFC");
        assertThat(benefits.findByProductKey("HDFC_REGALIA_GOLD")).isEmpty();

        assertThat(service.startManual(11L, other.getId(), false).started())
            .as("another user's card resolves to nothing for this user").isFalse();
    }

    @Test
    void manualRefreshForAUserWithNoCoveredCardsDoesNotStart() {
        card(11L, "Axis Magnus", "Axis");
        CardBenefitRefreshService.Started s = service.startManual(11L, null, false);
        assertThat(s.started()).isFalse();
        assertThat(runs.count()).isZero();
    }

    @Test
    void onlyOneRunAtATime() throws Exception {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        CountDownLatch inExtractor = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BenefitExtractor original = extractorBehaviour;
        extractorBehaviour = (p, d) -> {
            inExtractor.countDown();
            try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return original.extract(p, d);
        };
        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<CardBenefitRefreshRun>> first = bg.submit(() -> service.runScheduled());
            assertThat(inExtractor.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(service.isRunning()).isTrue();

            CardBenefitRefreshService.Started manual = service.startManual(11L, null, false);
            Optional<CardBenefitRefreshRun> scheduledWhileRunning = service.runScheduled();

            assertThat(manual.started()).isFalse();
            assertThat(manual.message()).contains("already running");
            assertThat(scheduledWhileRunning).as("a second scheduled tick does not run").isEmpty();
            assertThat(runs.findAll()).filteredOn(r -> r.getStatus() == RefreshStatus.RUNNING).hasSize(1);
            assertThat(runs.findAll()).filteredOn(r -> r.getStatus() == RefreshStatus.SKIPPED).hasSize(1);

            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isPresent();
            assertThat(service.isRunning()).isFalse();
            assertThat(service.startManual(11L, null, false).started()).as("lock is released").isTrue();
        } finally {
            release.countDown();
            bg.shutdownNow();
        }
    }

    @Test
    void aRecentRunningRowBlocksAndAStaleOneDoesNot() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        CardBenefitRefreshRun recent = runs.save(CardBenefitRefreshRun.builder().trigger(RefreshTrigger.SCHEDULED)
            .status(RefreshStatus.RUNNING).startedAt(Instant.now().minus(Duration.ofMinutes(5))).build());

        assertThat(service.startManual(11L, null, false).started()).isFalse();
        assertThat(service.isRunning()).isFalse();

        recent.setStartedAt(Instant.now().minus(Duration.ofHours(5)));
        runs.save(recent);
        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getStatus()).isEqualTo(RefreshStatus.SUCCEEDED);
        assertThat(runs.findById(recent.getId()).orElseThrow().getStatus()).isEqualTo(RefreshStatus.FAILED);
    }

    @Test
    void aStoppingApplicationEndsTheRunBeforeFetching() {
        card(11L, "IndusInd Legend", "IndusInd Bank");
        everySourceReturns(true, "h1");
        shutdown.markStopping();

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        verify(fetcher, never()).fetch(any(CardBenefitSource.class), anyBoolean());
        assertThat(run.getStatus()).isEqualTo(RefreshStatus.PARTIAL);
        assertThat(run.getErrors()).contains("shutting down");
        assertThat(benefits.count()).isZero();
        assertThat(service.isRunning()).isFalse();
    }

    @Test
    void anExceptionInOneProductDoesNotStopTheOthers() {
        card(12L, "IndusInd", "IndusInd Bank");
        everySourceReturns(true, "h1");
        extractorBehaviour = (p, d) -> {
            if (p.key().equals("INDUSIND_TIGER")) throw new IllegalStateException("boom");
            return ExtractionResult.ok(List.of(benefit(p, "Annual fee", BenefitCategory.FEE_AND_RENEWAL, "Rs. 1")), true, List.of());
        };

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getStatus()).isEqualTo(RefreshStatus.PARTIAL);
        assertThat(run.getErrors()).contains("INDUSIND_TIGER").contains("boom");
        assertThat(benefits.findByProductKey("INDUSIND_LEGEND")).hasSize(1);
        assertThat(benefits.findByProductKey("INDUSIND_PINNACLE")).hasSize(1);
    }

    @Test
    void theSeederAddsMissingSourcesOnlyAndNeverOverwritesAnEdit() {
        CardBenefitSource edited = sources.findAll().getFirst();
        edited.setEnabled(false);
        edited.setSeeded(false);
        sources.save(edited);
        long before = sources.count();

        int inserted = new SourceSeeder(sources, props).seed();

        assertThat(inserted).isZero();
        assertThat(sources.count()).isEqualTo(before);
        assertThat(sources.findById(edited.getId()).orElseThrow().isEnabled()).isFalse();
        assertThat(sources.findAll()).filteredOn(s -> s.getIssuer().equals("INDUSIND")).hasSize(7);
        assertThat(sources.findAll()).extracting(CardBenefitSource::getUrl).allMatch(u -> u.startsWith("https://"));
    }

    @Test
    void anUnverifiedSourceIsNeverRequestedAndTheRunLogSaysWhy() {
        card(12L, "HDFC MoneyBack+", "HDFC Bank");
        for (CardBenefitSource s : sources.findAll()) {
            if (!s.isUrlVerified()) continue;
            conditional.put(s.getUrl(), fetched(s.getUrl(), "h" + s.getId()));
            full.put(s.getUrl(), fetched(s.getUrl(), "h" + s.getId()));
        }
        long unverifiedForCard = sources.findAll().stream()
            .filter(s -> s.getIssuer().equals("HDFC") && !s.isUrlVerified()
                && (s.getProductKey() == null || s.getProductKey().equals("HDFC_MONEYBACK_PLUS"))).count();
        assertThat(unverifiedForCard).as("the fees-and-charges page is still unverified").isPositive();

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        assertThat(run.getStatus()).isEqualTo(RefreshStatus.SUCCEEDED);
        verify(fetcher, never()).fetch(argThat((CardBenefitSource s) -> !s.isUrlVerified()), anyBoolean());
        assertThat(run.getSourcesChecked()).as("product page, T&C, milestone PDF and MITC").isEqualTo(4);
        assertThat(run.getSourceResultsJson()).contains("SKIPPED").contains("skipped: unverified URL")
            .contains("moneyback-plus-credit-card/fees-and-charges");
        assertThat(benefits.findByProductKey("HDFC_MONEYBACK_PLUS")).isNotEmpty();
    }

    @Test
    void aCardWhoseSourcesAreAllUnverifiedMakesNoRequestAndTheRunIsSkipped() {
        card(13L, "Federal Bank Celesta", "Federal Bank");
        card(13L, "Federal Bank Signet", "Federal Bank");

        CardBenefitRefreshRun run = service.runScheduled().orElseThrow();

        verifyNoInteractions(fetcher);
        assertThat(run.getStatus()).isEqualTo(RefreshStatus.SKIPPED);
        assertThat(run.getErrors()).contains("FEDERAL_CELESTA").contains("FEDERAL_SIGNET");
        assertThat(run.getSourcesChecked()).isZero();
        assertThat(run.getSourceResultsJson()).contains("skipped: unverified URL");
        assertThat(extractions).hasValue(0);
    }
}
