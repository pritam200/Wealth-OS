package com.marketai.decision.discover;

import com.marketai.auth.entity.User;
import com.marketai.decision.market.MarketContext;
import com.marketai.decision.news.NewsDigest;
import com.marketai.decision.service.MarketIntelligenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Discover Investments: stock and fund screens, personal additions, and market intelligence. */
@RestController
@RequestMapping("/api/discover")
@RequiredArgsConstructor
public class DiscoverController {

    private final DiscoverService discover;
    private final MarketIntelligenceService intelligence;

    @GetMapping("/stocks")
    public ResponseEntity<DiscoverService.StockDiscovery> stocks(@AuthenticationPrincipal User user,
                                                                 @RequestParam(required = false) String horizon) {
        return ResponseEntity.ok(discover.stocks(user == null ? null : user.getId(), horizon));
    }

    @GetMapping("/funds")
    public ResponseEntity<DiscoverService.FundDiscovery> funds(@AuthenticationPrincipal User user,
                                                               @RequestParam(required = false) String bucket,
                                                               @RequestParam(required = false) String horizon) {
        return ResponseEntity.ok(discover.funds(user == null ? null : user.getId(), bucket, horizon));
    }

    public record MarketIntel(MarketContext market, NewsDigest news) {}

    @GetMapping("/market")
    public ResponseEntity<MarketIntel> market() {
        return ResponseEntity.ok(new MarketIntel(intelligence.market(), intelligence.marketNews()));
    }
}
