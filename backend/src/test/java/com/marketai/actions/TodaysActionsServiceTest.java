package com.marketai.actions;

import com.marketai.actions.dto.TodaysActionsResponse;
import com.marketai.actions.service.TodaysActionsService;
import com.marketai.decision.model.Confidence;
import com.marketai.decision.model.DataGrade;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.model.Recommendation;
import com.marketai.decision.service.FundDecisionService;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.subscription.service.SubscriptionDetectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TodaysActionsServiceTest {

    private static final Long USER = 1L;

    private PortfolioContextService ctxService;
    private StockDecisionService stocks;
    private FundDecisionService funds;
    private com.marketai.ledger.repository.CashAccountRepository cashRepo;
    private TodaysActionsService service;

    @BeforeEach
    void setup() {
        ctxService = mock(PortfolioContextService.class);
        stocks = mock(StockDecisionService.class);
        funds = mock(FundDecisionService.class);
        cashRepo = mock(com.marketai.ledger.repository.CashAccountRepository.class);
        var redemptionService = mock(com.marketai.redemption.service.RedemptionService.class);
        var subscriptions = mock(SubscriptionDetectionService.class);
        // No cash accounts by default — sizing must then suggest no rupee amount at all.
        when(cashRepo.sumBalanceByUser(anyLong())).thenReturn(BigDecimal.ZERO);
        when(cashRepo.findByUser_IdAndActiveTrueOrderByNameAsc(anyLong())).thenReturn(Collections.<com.marketai.ledger.entity.CashAccount>emptyList());
        when(redemptionService.totalAwaitingRedeployment(anyLong())).thenReturn(BigDecimal.ZERO);
        when(subscriptions.detectSubscriptions(anyLong())).thenReturn(Collections.emptyList());
        service = new TodaysActionsService(ctxService, stocks, funds, cashRepo, redemptionService, subscriptions);

        when(ctxService.build(USER)).thenReturn(context(0, 0));
        when(ctxService.getAllHoldings(USER)).thenReturn(Collections.<Holding>emptyList());
    }

    private static PortfolioContext context(double stocks, double mf) {
        return PortfolioContext.builder()
            .stocksValue(BigDecimal.valueOf(stocks)).mfValue(BigDecimal.valueOf(mf))
            .totalAssets(BigDecimal.valueOf(stocks + mf)).netWorth(BigDecimal.valueOf(stocks + mf))
            .concentrationFlags(new ArrayList<>()).dataGaps(new ArrayList<>())
            .build();
    }

    private static Holding stock(String symbol, double qty, double avg, double price) {
        return Holding.builder()
            .id(1L).symbol(symbol).name(symbol.replace(".NS", ""))
            .quantity(BigDecimal.valueOf(qty)).averageCost(BigDecimal.valueOf(avg))
            .currentPrice(BigDecimal.valueOf(price))
            .build();
    }

    private static InvestmentDecision decision(Recommendation rec, String summary) {
        return InvestmentDecision.builder()
            .instrumentType("STOCK").symbol("X").recommendation(rec).recommendationLabel(rec.label())
            .confidence(Confidence.MEDIUM).horizon(Horizon.LONG).dataQuality(DataGrade.PARTIALLY_VERIFIED)
            .summary(summary).keyReasons(List.of(summary)).risks(List.of("A risk."))
            .holdJustification(rec == Recommendation.HOLD ? "Business quality intact; valuation full." : null)
            .actionPlan(InvestmentDecision.ActionPlan.builder().positionSizing("Trim about a third.").taxAndCost("LTCG at 12.5%.").build())
            .priceDate("2026-12-21")
            .build();
    }

    @Test
    @DisplayName("BUY routes to Buy with headroom bounded by the policy's 10%-of-assets stock limit")
    void buyBoundedByPolicyLimit() {
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(stock("RELIANCE.NS", 10, 1000, 1200)));
        when(ctxService.build(USER)).thenReturn(context(48000, 52000));
        when(stocks.decide(eq(USER), eq("RELIANCE.NS"), isNull())).thenReturn(decision(Recommendation.BUY, "Strong fundamentals."));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getBuy()).hasSize(1);
        TodaysActionsResponse.BuyAction b = resp.getBuy().get(0);
        // 10% of 100000 = 10000 ceiling; already worth 12000 → nothing to add.
        assertThat(b.getMaxAddWithoutBreachingGuideline()).isEqualByComparingTo("0.00");
        assertThat(b.getSuggestedAmount()).isNull();
        assertThat(b.getConfidence()).isEqualTo("MEDIUM");
        assertThat(b.getDecision()).isNotNull();
        assertThat(resp.isHorizonAssumed()).isTrue();
    }

    @Test
    @DisplayName("A large unrealised gain alone never produces a sell — the engine's HOLD stands")
    void bigGainIsNotProfitBooking() {
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(stock("BIGCO.NS", 10, 1000, 1600)));
        when(stocks.decide(eq(USER), eq("BIGCO.NS"), isNull())).thenReturn(decision(Recommendation.HOLD, "Fairly valued."));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getSellReduce()).isEmpty();
        assertThat(resp.getHold()).hasSize(1);
        assertThat(resp.getHold().get(0).getWhy()).isEqualTo("Business quality intact; valuation full.");
    }

    @Test
    @DisplayName("PARTIAL SELL routes to Reduce with the engine's sizing and tax note; SELL is a full exit")
    void sellsCarrySizingAndTax() {
        Holding a = stock("TRIM.NS", 10, 100, 110);
        Holding b = stock("EXIT.NS", 10, 100, 80);
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(a, b));
        when(stocks.decide(eq(USER), eq("TRIM.NS"), isNull())).thenReturn(decision(Recommendation.PARTIAL_SELL, "Over the position limit."));
        when(stocks.decide(eq(USER), eq("EXIT.NS"), isNull())).thenReturn(decision(Recommendation.SELL, "Fundamentals deteriorating."));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getSellReduce()).extracting(TodaysActionsResponse.SellReduceAction::getAction)
            .containsExactly("REDUCE", "FULL_EXIT");
        assertThat(resp.getSellReduce().get(0).getSizing()).isEqualTo("Trim about a third.");
        assertThat(resp.getSellReduce().get(0).getTaxImpact()).isEqualTo("LTCG at 12.5%.");
    }

    @Test
    @DisplayName("Funds go through the fund engine with their AMFI code and the chosen horizon")
    void fundUsesFundEngine() {
        Holding h = Holding.builder().id(3L).symbol("GOOD.MF").name("Good Fund").amfiSchemeCode("120503")
            .quantity(BigDecimal.valueOf(100)).averageCost(BigDecimal.valueOf(50)).currentPrice(BigDecimal.valueOf(60)).build();
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(h));
        when(funds.decide(eq(USER), eq(new FundDecisionService.FundRequest("GOOD.MF", "Good Fund", "120503", "VERY_LONG"))))
            .thenReturn(decision(Recommendation.BUY, "Top-quartile risk-adjusted returns."));

        TodaysActionsResponse resp = service.build(USER, "VERY_LONG");

        assertThat(resp.getBuy()).hasSize(1);
        assertThat(resp.getHorizon()).isEqualTo("VERY_LONG");
        assertThat(resp.isHorizonAssumed()).isFalse();
    }

    @Test
    @DisplayName("INSUFFICIENT DATA is never dropped and never treated as HOLD")
    void insufficientDataGoesToNotAnalysed() {
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(stock("NEWCO.NS", 10, 100, 110)));
        when(stocks.decide(eq(USER), eq("NEWCO.NS"), isNull()))
            .thenReturn(decision(Recommendation.INSUFFICIENT_DATA, "Only 2 days of price history."));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getNotAnalysed()).hasSize(1);
        assertThat(resp.getNotAnalysed().get(0).getReason()).contains("2 days");
        assertThat(resp.getNotAnalysed().get(0).getDecision()).isNotNull();
        assertThat(resp.getHold()).isEmpty();
        assertThat(resp.getWatch()).isEmpty();
    }

    @Test
    @DisplayName("Portfolio-level concentration flags surface as Watch items even with no per-holding trigger")
    void portfolioFlagsSurfaceAsWatch() {
        PortfolioContext ctx = context(100000, 0);
        ctx.setConcentrationFlags(List.of(PortfolioContext.Flag.builder().type("SECTOR").label("Financial Services")
            .percent(42.0).severity("HIGH").message("42% in Financial Services — correlation risk.").build()));
        when(ctxService.build(USER)).thenReturn(ctx);

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getWatch()).hasSize(1);
        assertThat(resp.getWatch().get(0).getAssetType()).isEqualTo("PORTFOLIO");
        assertThat(resp.getWatch().get(0).getSymbol()).isNull();
    }

    @Test
    @DisplayName("Zero-value holdings are skipped rather than producing a nonsensical action")
    void zeroValueHoldingsSkipped() {
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(stock("GONE.NS", 0, 100, 0)));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getBuy()).isEmpty();
        assertThat(resp.getHold()).isEmpty();
        assertThat(resp.getNotAnalysed()).isEmpty();
    }

    @Test
    @DisplayName("A failed engine call surfaces as Not Analysed, never as a fabricated verdict")
    void engineFailureSurfacesAsNotAnalysed() {
        when(ctxService.getAllHoldings(USER)).thenReturn(List.of(stock("FLAKY.NS", 10, 100, 110)));
        when(stocks.decide(eq(USER), eq("FLAKY.NS"), isNull())).thenThrow(new RuntimeException("downstream timeout"));

        TodaysActionsResponse resp = service.build(USER);

        assertThat(resp.getNotAnalysed()).hasSize(1);
        assertThat(resp.getBuy()).isEmpty();
        assertThat(resp.getHold()).isEmpty();
    }
}
