package com.marketai.ai.service;

import com.marketai.ai.dto.AiRequest;
import com.marketai.ai.dto.AiResponse;
import com.marketai.ai.llm.LlmCompletion;
import com.marketai.ai.llm.LlmService;
import com.marketai.ai.repository.AiHistoryRepository;
import com.marketai.auth.entity.User;
import com.marketai.market.dto.MarketOverviewDto;
import com.marketai.market.service.MarketDataService;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.research.model.Evidence;
import com.marketai.research.model.Fact;
import com.marketai.research.service.NumberGuard;
import com.marketai.research.service.ResearchOrchestrator;
import com.marketai.technical.service.TechnicalIndicatorService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AiServiceGroundingP4Test {

    @Test
    @DisplayName("NumberGuard rejects numbers from WEB and UNVERIFIED evidence snippets")
    void numberGuardBlocksWebAndUnverifiedEvidence() {
        List<Fact> facts = List.of(Fact.of("MARKET", "DATA", "Close", 1250.0, "₹", "2026-10-10", "Yahoo"));
        List<Evidence> evidence = List.of(
            new Evidence("E1", "WEB", "RELIABLE", "blog", "Target ₹9,999 in 2027", LocalDateTime.now(), null, LocalDateTime.now(), "LOW", "Target 9999"),
            new Evidence("E2", "NEWS", "UNVERIFIED", "x.com", "Rumor ₹8,888", LocalDateTime.now(), null, LocalDateTime.now(), "LOW", null)
        );
        NumberGuard guard = new NumberGuard(facts, evidence);
        String cleaned = guard.clean("Close is ₹1,250.00; rumor target ₹9,999 and ₹8,888.");
        assertThat(cleaned).contains("₹1,250.00").doesNotContain("9,999").doesNotContain("8,888").contains(NumberGuard.MARKER);
    }

    @Test
    @DisplayName("chat, getMarketSummary, and reviewPortfolio guard figures via NumberGuard and populate provenance")
    void allAiEndpointsGuardedWithProvenance() {
        LlmService llm = mock(LlmService.class);
        MarketDataService market = mock(MarketDataService.class);
        PortfolioService portfolio = mock(PortfolioService.class);
        AiService svc = new AiService(llm, mock(AiHistoryRepository.class), market,
            mock(TechnicalIndicatorService.class), portfolio, mock(ResearchOrchestrator.class));

        MarketOverviewDto overview = MarketOverviewDto.builder()
            .lastUpdated(LocalDateTime.of(2026, 10, 10, 15, 30))
            .nifty50(MarketOverviewDto.IndexQuote.builder()
                .name("Nifty 50").value(new BigDecimal("24500.0")).changePercent(new BigDecimal("0.85")).build())
            .build();
        when(market.getMarketOverview()).thenReturn(overview);

        User user = User.builder().id(10L).email("ai@test.com").name("AI").build();
        Portfolio p = Portfolio.builder().id(5L).name("Core").user(user).build();
        when(portfolio.getUserPortfolios(10L)).thenReturn(List.of(p));
        PortfolioSummaryDto ps = PortfolioSummaryDto.builder()
            .portfolioId(5L).name("Core")
            .totalInvested(new BigDecimal("100000"))
            .currentValue(new BigDecimal("124000"))
            .totalPnl(new BigDecimal("24000"))
            .totalPnlPercent(new BigDecimal("24.0"))
            .xirr(new BigDecimal("18.5"))
            .holdings(List.of())
            .build();
        when(portfolio.getPortfolioSummary(5L, 10L)).thenReturn(ps);

        when(llm.complete(any(), any(), anyString())).thenReturn(LlmCompletion.builder()
            .text("Nifty 50 is at 24500 (+0.85%). Portfolio is ₹124,000 (up 24.0%, XIRR 18.5%). Hallucinated FII inflow ₹99,432 crore.").build());

        AiResponse marketRes = svc.getMarketSummary(user);
        assertThat(marketRes.getSummary()).contains("24500").doesNotContain("99,432").contains(NumberGuard.MARKER);
        assertThat(marketRes.getDataTimestamp()).isEqualTo(LocalDateTime.of(2026, 10, 10, 15, 30));
        assertThat(marketRes.getMethodology()).contains("NumberGuard");
        assertThat(marketRes.getLimitations()).anyMatch(s -> s.contains("NumberGuard replaced"));

        AiResponse reviewRes = svc.reviewPortfolio(5L, user);
        assertThat(reviewRes.getSummary()).contains("₹124,000").contains("18.5%").doesNotContain("99,432").contains(NumberGuard.MARKER);
        assertThat(reviewRes.getMethodology()).contains("NumberGuard");

        AiRequest chatReq = new AiRequest();
        chatReq.setPrompt("How am I doing vs Nifty?");
        AiResponse chatRes = svc.chat(chatReq, user);
        assertThat(chatRes.getSummary()).contains("24500").contains("₹124,000").doesNotContain("99,432").contains(NumberGuard.MARKER);
        assertThat(chatRes.getDataTimestamp()).isNotNull();
        assertThat(chatRes.getAssumptions()).isNotEmpty();
    }
}
