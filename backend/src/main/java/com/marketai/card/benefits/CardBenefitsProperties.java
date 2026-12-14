package com.marketai.card.benefits;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code cards.benefits.*}. Defaults are the production defaults, so a plain {@code new} is a
 * usable configuration in tests.
 *
 * <pre>
 * cards.benefits.enabled=true                      # master switch for the scheduled refresh
 * cards.benefits.refresh.cron=0 0 3 * * SUN        # weekly, Sunday 03:00. Daily: 0 0 3 * * *
 * cards.benefits.refresh.zone=Asia/Kolkata
 * cards.benefits.allowed-domains=...               # fetches outside these (and subdomains) are refused
 * </pre>
 */
@Component
@ConfigurationProperties(prefix = "cards.benefits")
@Getter @Setter
public class CardBenefitsProperties {

    /** Whether the scheduled refresh runs. Manual refresh works either way. */
    private boolean enabled = true;

    /** Insert the built-in official sources at startup when they are missing. */
    private boolean seedSources = true;

    private List<String> allowedDomains = new ArrayList<>(List.of(
        "hdfc.bank.in", "hdfcbank.com", "indusind.bank.in", "idfcfirst.bank.in", "idfcfirstbank.com",
        "federalbank.co.in", "icici.bank.in", "icicibank.com"));

    private final Refresh refresh = new Refresh();
    private final Fetch fetch = new Fetch();
    private final Llm llm = new Llm();

    @Getter @Setter
    public static class Refresh {
        /** Spring cron. Weekly by default; {@code 0 0 3 * * *} for daily; {@code -} turns the timer off. */
        private String cron = "0 0 3 * * SUN";
        private String zone = "Asia/Kolkata";
        /** A run marked RUNNING for longer than this is treated as dead and no longer blocks a new one. */
        private int staleLockMinutes = 120;
        /** Consecutive complete runs a benefit must be absent from before it is marked removed. */
        private int removalMissThreshold = 2;
    }

    @Getter @Setter
    public static class Fetch {
        private int connectTimeoutSeconds = 10;
        private int readTimeoutSeconds = 30;
        private int maxBytes = 12 * 1024 * 1024;
        private int maxRedirects = 3;
        /** Minimum gap between two requests to the same host. */
        private long minIntervalMillis = 2000;
        /** Less readable text than this and a page is treated as script-rendered or scanned. */
        private int minHtmlChars = 600;
        private int minPdfChars = 300;
        private String userAgent = "WealthOS-CardBenefitsRefresh/1.0 (personal finance app; reads official bank pages weekly)";
    }

    @Getter @Setter
    public static class Llm {
        /** Largest slice of source text sent to the model in one call. */
        private int chunkChars = 28000;
        /** Safety cap on calls per product per run. */
        private int maxChunksPerProduct = 8;
    }
}
