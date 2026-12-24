package com.marketai.decision.service;

import com.marketai.decision.calc.DatedSeries;
import com.marketai.decision.market.MarketContext;
import com.marketai.decision.news.NewsDigest;
import com.marketai.decision.news.NewsIntelligence;
import com.marketai.market.client.NseClient;
import com.marketai.market.dto.QuoteDto;
import com.marketai.market.service.MarketDataService;
import com.marketai.news.service.CompanyNewsService;
import com.marketai.news.service.NewsSentimentAnalyzer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Collects the news and market state that go alongside a decision: NSE exchange filings
 * (primary), media headlines (secondary) and the Nifty 50 regime. Every source's success or
 * failure is recorded, so "no news" and "news could not be fetched" are never confused.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MarketIntelligenceService {

    static final java.time.ZoneId IST = java.time.ZoneId.of("Asia/Kolkata");
    static final Duration TTL = Duration.ofMinutes(30);

    private final NseClient nse;
    private final CompanyNewsService companyNews;
    private final MarketDataService marketData;

    private record Cached<T>(Instant at, T value) {
        boolean fresh() {
            return at.plus(TTL).isAfter(Instant.now());
        }
    }

    private final ConcurrentHashMap<String, Cached<NewsDigest>> companyCache = new ConcurrentHashMap<>();
    private volatile Cached<MarketContext> marketCache;
    private volatile Cached<NewsDigest> marketNewsCache;

    public NewsDigest companyNews(String symbol, String name) {
        String base = MarketDataService.canonicalSymbol(symbol).replace(".NS", "").replace(".BO", "");
        Cached<NewsDigest> hit = companyCache.get(base);
        if (hit != null && hit.fresh()) return hit.value();
        Instant now = Instant.now();
        List<NewsIntelligence.RawItem> raw = new ArrayList<>();
        List<String> ok = new ArrayList<>(), failed = new ArrayList<>();
        try {
            for (NseClient.Item i : nse.announcements(base, 25)) {
                raw.add(new NewsIntelligence.RawItem(i.title(), "NSE filing", nseUrl(i.url()), i.date(), true, i.detail()));
            }
            ok.add("NSE corporate announcements");
        } catch (Exception e) {
            log.debug("NSE announcements unavailable for {}: {}", base, e.getMessage());
            failed.add("NSE corporate announcements");
        }
        try {
            for (NseClient.Item i : nse.corporateActions(base, 5)) {
                raw.add(new NewsIntelligence.RawItem(i.title(), "NSE corporate action", "https://www.nseindia.com/companies-listing/corporate-filings-actions",
                        i.date(), true, i.detail()));
            }
            ok.add("NSE corporate actions");
        } catch (Exception e) {
            failed.add("NSE corporate actions");
        }
        CompanyNewsService.Fetch media = companyNews.forCompany(base, name);
        for (NewsSentimentAnalyzer.Headline h : media.headlines()) {
            raw.add(new NewsIntelligence.RawItem(h.title(), h.source(), h.url(), h.publishedAt(), false, null));
        }
        ok.addAll(media.sourcesOk());
        failed.addAll(media.sourcesFailed());
        Set<String> terms = new LinkedHashSet<>();
        terms.add(base);
        if (name != null) {
            terms.add(name);
            String shortName = name.replaceAll("(?i)\\b(limited|ltd\\.?|industries|corporation|corp\\.?|company|co\\.?)\\b", "").trim();
            if (shortName.length() >= 3) terms.add(shortName);
        }
        NewsIntelligence.Result r = NewsIntelligence.classify(raw, terms, LocalDateTime.now(IST), now);
        NewsDigest d = new NewsDigest(r.events(), ok, failed, r.droppedUndated(), r.droppedOld(), r.droppedUnrelated(),
                r.mergedDuplicates(), now, r.method());
        if (failed.isEmpty()) companyCache.put(base, new Cached<>(now, d));
        return d;
    }

    public NewsDigest marketNews() {
        Cached<NewsDigest> hit = marketNewsCache;
        if (hit != null && hit.fresh()) return hit.value();
        Instant now = Instant.now();
        CompanyNewsService.Fetch f = companyNews.forMarket();
        List<NewsIntelligence.RawItem> raw = f.headlines().stream()
                .map(h -> new NewsIntelligence.RawItem(h.title(), h.source(), h.url(), h.publishedAt(), false, null)).toList();
        NewsIntelligence.Result r = NewsIntelligence.classify(raw, List.of(), LocalDateTime.now(IST), now);
        NewsDigest d = new NewsDigest(r.events(), f.sourcesOk(), f.sourcesFailed(), r.droppedUndated(), r.droppedOld(),
                r.droppedUnrelated(), r.mergedDuplicates(), now, r.method());
        if (f.sourcesFailed().isEmpty()) marketNewsCache = new Cached<>(now, d);
        return d;
    }

    public MarketContext market() {
        Cached<MarketContext> hit = marketCache;
        if (hit != null && hit.fresh()) return hit.value();
        DatedSeries nifty = DatedSeries.empty();
        try {
            nifty = StockDecisionService.toSeries(marketData.getDailySeries(StockDecisionService.BENCHMARK, 200));
        } catch (Exception e) {
            log.debug("Nifty series unavailable: {}", e.getMessage());
        }
        Double vix = null;
        String vixAsOf = null;
        try {
            QuoteDto q = marketData.getQuote("INDIAVIX");
            if (q != null && q.getCurrentPrice() != null) {
                vix = q.getCurrentPrice().doubleValue();
                vixAsOf = q.getMarketTime() == null ? null : q.getMarketTime().toString();
            }
        } catch (Exception e) {
            log.debug("India VIX unavailable: {}", e.getMessage());
        }
        MarketContext m = MarketContext.compute(nifty, vix, vixAsOf);
        if (!"UNKNOWN".equals(m.regime())) marketCache = new Cached<>(Instant.now(), m);
        return m;
    }

    private static String nseUrl(String attachment) {
        if (attachment == null || attachment.isBlank() || "-".equals(attachment)) {
            return "https://www.nseindia.com/companies-listing/corporate-filings-announcements";
        }
        return attachment;
    }
}
