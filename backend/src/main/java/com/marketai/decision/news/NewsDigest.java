package com.marketai.decision.news;

import java.time.Instant;
import java.util.List;

/** Classified news for one company or the market, with which sources answered and what was dropped. */
public record NewsDigest(List<NewsIntelligence.MarketEvent> events, List<String> sourcesOk, List<String> sourcesFailed,
                         int droppedUndated, int droppedOld, int droppedUnrelated, int mergedDuplicates,
                         Instant retrievedAt, String method) {

    public static NewsDigest unavailable(String why) {
        return new NewsDigest(List.of(), List.of(), List.of(why), 0, 0, 0, 0, Instant.now(), NewsIntelligence.METHOD);
    }
}
