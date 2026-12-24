package com.marketai.decision.news;

import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.decision.model.Confidence;
import com.marketai.decision.model.Recommendation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NewsIntelligenceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);
    private static final List<String> TERMS = List.of("ACME", "Acme Industries");

    private static NewsIntelligence.RawItem media(String title, String pub, int daysAgo) {
        return new NewsIntelligence.RawItem(title, pub, "https://news.example/" + pub, NOW.minusDays(daysAgo), false, null);
    }

    private static NewsIntelligence.RawItem filing(String title, int daysAgo) {
        return new NewsIntelligence.RawItem(title, "NSE filing", "https://www.nseindia.com/a.pdf", NOW.minusDays(daysAgo), true, null);
    }

    private static List<NewsIntelligence.MarketEvent> run(NewsIntelligence.RawItem... items) {
        return NewsIntelligence.classify(List.of(items), TERMS, NOW, Instant.now()).events();
    }

    @Test
    @DisplayName("Official filings are VERIFIED; auditor resignation is HIGH and negative")
    void officialAuditor() {
        var e = run(filing("Resignation of Statutory Auditor", 2)).get(0);
        assertThat(e.verification()).isEqualTo("VERIFIED");
        assertThat(e.category()).isEqualTo("AUDITOR_RESIGNATION");
        assertThat(e.materiality()).isEqualTo("HIGH");
        assertThat(e.sentiment()).isEqualTo("NEGATIVE");
        assertThat(e.current()).isTrue();
    }

    @Test
    @DisplayName("A brokerage downgrade is an analyst view, not a credit-rating downgrade")
    void brokerageDowngradeIsOpinion() {
        var e = run(media("Acme Industries downgraded by brokerage, target price cut to 900", "Mint", 1)).get(0);
        assertThat(e.category()).isNotEqualTo("CREDIT_RATING");
        assertThat(e.materiality()).isEqualTo("LOW");
        var credit = run(media("CRISIL downgrades Acme Industries' long-term rating", "BS", 1)).get(0);
        assertThat(credit.category()).isEqualTo("CREDIT_RATING");
        assertThat(credit.materiality()).isEqualTo("HIGH");
    }

    @Test
    @DisplayName("Syndicated copies merge into one event; two publishers make it CORROBORATED")
    void dedupe() {
        var out = NewsIntelligence.classify(List.of(
                media("Acme Industries Q2 net profit rises 24% on strong demand - Mint", "Mint", 2),
                media("Acme Industries Q2 net profit rises 24% on strong demand", "Economic Times", 2),
                media("Acme Industries wins order worth Rs 500 crore", "BS", 3)), TERMS, NOW, Instant.now());
        assertThat(out.events()).hasSize(2);
        assertThat(out.mergedDuplicates()).isEqualTo(1);
        var results = out.events().stream().filter(x -> x.category().equals("RESULTS")).findFirst().orElseThrow();
        assertThat(results.verification()).isEqualTo("CORROBORATED");
        assertThat(results.alsoReportedBy()).containsExactly("Economic Times");
    }

    @Test
    @DisplayName("Undated media, very old items and unrelated headlines are dropped; 40-day-old news is not current")
    void freshnessAndRelevance() {
        var out = NewsIntelligence.classify(List.of(
                new NewsIntelligence.RawItem("Acme Industries expands plant", "X", null, null, false, null),
                media("Acme Industries old story", "Y", 400),
                media("Nifty closes higher", "Z", 1),
                media("Acme Industries bags order", "W", 40)), TERMS, NOW, Instant.now());
        assertThat(out.droppedUndated()).isEqualTo(1);
        assertThat(out.droppedOld()).isEqualTo(1);
        assertThat(out.droppedUnrelated()).isEqualTo(1);
        assertThat(out.events()).hasSize(1);
        assertThat(out.events().get(0).current()).isFalse();
    }

    @Test
    @DisplayName("Overlay blocks only on current, HIGH, negative and verified/corroborated news")
    void overlayRules() {
        assertThat(NewsIntelligence.overlay(run(filing("Resignation of Statutory Auditor", 2))).capBuy()).isTrue();
        assertThat(NewsIntelligence.overlay(run(media("Acme Industries fraud alleged", "Blog", 1))).capBuy()).isFalse();
        assertThat(NewsIntelligence.overlay(run(filing("Resignation of Statutory Auditor", 60))).capBuy()).isFalse();
        var positive = NewsIntelligence.overlay(run(filing("Acme Industries bags order worth Rs 900 crore", 1)));
        assertThat(positive.capBuy()).isFalse();
        assertThat(positive.positives()).hasSize(1);
        assertThat(NewsIntelligence.overlay(run(filing("Trading Window closure", 1))).risks()).isEmpty();
    }

    @Test
    @DisplayName("News never creates a buy or a sell and never raises a label")
    void policyNeverCreatesBuyOrSell() {
        var block = NewsIntelligence.overlay(run(filing("Resignation of Statutory Auditor", 2)));
        var good = NewsIntelligence.overlay(run(filing("Acme Industries bags order worth Rs 900 crore", 1)));
        for (Recommendation r : Recommendation.values()) {
            var o = new DecisionPolicy.Outcome(r, Confidence.MEDIUM, 0.1, 0.8, "s", null, List.of(), List.of(), List.of());
            var afterBlock = DecisionPolicy.applyNews(o, true, block);
            var afterGood = DecisionPolicy.applyNews(o, true, good);
            assertThat(afterGood.recommendation()).isEqualTo(r);
            if (r.isBuy()) assertThat(afterBlock.recommendation()).isEqualTo(Recommendation.HOLD);
            else assertThat(afterBlock.recommendation()).isEqualTo(r);
        }
    }
}
