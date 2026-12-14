package com.marketai.card.benefits.service;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitSource;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.product.SourceSeed;
import com.marketai.card.benefits.repo.CardBenefitSourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;

/**
 * Registers the built-in official sources. Inserts what is missing (matched by URL) and leaves an
 * existing row alone, so an edit made through the API, or a source the user disabled, stays. Two
 * exceptions, both limited to rows the seeder itself created and nobody edited: a row whose URL has
 * since been verified is marked verified, and a row holding a URL that earlier versions only guessed
 * is retired. A seeding failure is logged, never fatal: the app does not depend on this to start.
 */
@Component
public class SourceSeeder {

    private static final Logger log = LoggerFactory.getLogger(SourceSeeder.class);

    private final CardBenefitSourceRepository sources;
    private final CardBenefitsProperties props;

    public SourceSeeder(CardBenefitSourceRepository sources, CardBenefitsProperties props) {
        this.sources = sources; this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!props.isSeedSources()) return;
        try {
            retireGuessedSources();
            int n = seed();
            if (n > 0) log.info("Registered {} official card-benefit sources", n);
        } catch (Exception e) {
            log.warn("Could not seed card-benefit sources: {}", e.getMessage());
        }
    }

    /** @return how many sources were inserted */
    public int seed() {
        int inserted = 0;
        for (SourceSeed s : CardProductRegistry.SOURCE_SEEDS) {
            Optional<CardBenefitSource> existing = sources.findByUrl(s.url());
            if (existing.isPresent()) {
                CardBenefitSource row = existing.get();
                if (row.isSeeded() && s.verified() && !row.isUrlVerified()) {
                    row.setUrlVerified(true);
                    row.setLabel(s.label());
                    row.setUpdatedAt(Instant.now());
                    sources.save(row);
                }
                continue;
            }
            Instant now = Instant.now();
            sources.save(CardBenefitSource.builder()
                .issuer(s.issuer()).productKey(s.productKey()).documentKind(s.kind()).label(s.label())
                .url(s.url()).sourceType(s.format()).allowedDomain(s.domain())
                .enabled(true).urlVerified(s.verified()).seeded(true).createdAt(now).updatedAt(now).build());
            inserted++;
        }
        return inserted;
    }

    /**
     * Removes guessed addresses an earlier version registered. A row never fetched is deleted; one
     * with a fetch history is disabled instead so its record stays. Rows the user edited
     * ({@code seeded = false}) or already verified are never touched.
     *
     * @return how many rows were retired
     */
    public int retireGuessedSources() {
        int retired = 0;
        for (String url : CardProductRegistry.RETIRED_GUESSED_URLS) {
            Optional<CardBenefitSource> existing = sources.findByUrl(url);
            if (existing.isEmpty()) continue;
            CardBenefitSource row = existing.get();
            if (!row.isSeeded() || row.isUrlVerified()) continue;
            if (row.getLastFetchedAt() == null) {
                sources.delete(row);
            } else {
                row.setEnabled(false);
                row.setUpdatedAt(Instant.now());
                sources.save(row);
            }
            retired++;
        }
        if (retired > 0) log.info("Retired {} guessed card-benefit source URLs", retired);
        return retired;
    }
}
