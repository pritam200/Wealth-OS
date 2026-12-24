package com.marketai.rebalancing.service;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.fundtax.FundTaxRules.Treatment;
import com.marketai.portfolio.entity.Holding;
import com.marketai.rebalancing.dto.AllocationPlanResponse;
import com.marketai.rebalancing.dto.TaxImpactDto;
import com.marketai.rebalancing.dto.TrimSuggestionDto;
import com.marketai.rebalancing.entity.AllocationTarget;
import com.marketai.rebalancing.repository.AllocationTargetRepository;
import com.marketai.rebalancing.service.AllocationPlanner.AssetClass;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.tax.lot.FyExemptionLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TargetAllocationServiceTest {

    private static final Long USER = 5L;

    private AllocationTargetRepository repo;
    private PortfolioContextService context;
    private RebalancingService rebalancing;
    private TargetAllocationService service;

    @BeforeEach
    void setUp() {
        repo = mock(AllocationTargetRepository.class);
        context = mock(PortfolioContextService.class);
        rebalancing = mock(RebalancingService.class);
        service = new TargetAllocationService(repo, context, rebalancing);
        when(rebalancing.goldValue(USER)).thenReturn(BigDecimal.ZERO);
        when(rebalancing.taxContext(USER)).thenReturn(new RebalancingService.TaxContext(
            FyExemptionLedger.empty(LocalDate.now()), BigDecimal.ZERO, "Tax note"));

        AmfiNavService amfi = mock(AmfiNavService.class);
        when(amfi.findByCode("111")).thenReturn(AmfiNavResult.builder().schemeCode("111")
            .category("Hybrid Scheme - Dynamic Asset Allocation or Balanced Advantage").build());
        ReflectionTestUtils.setField(service, "amfi", amfi);
    }

    private void targets(String equity, String debt) {
        when(repo.findByUserId(USER)).thenReturn(List.of(
            AllocationTarget.builder().assetClass("EQUITY").targetPct(new BigDecimal(equity)).updatedAt(LocalDateTime.now()).build(),
            AllocationTarget.builder().assetClass("DEBT").targetPct(new BigDecimal(debt)).updatedAt(LocalDateTime.now()).build()));
    }

    private void holdings() {
        Holding infy = Holding.builder().id(1L).symbol("INFY.NS").name("Infosys")
            .quantity(new BigDecimal("700")).averageCost(new BigDecimal("500")).currentPrice(new BigDecimal("1000")).build();
        Holding baf = Holding.builder().id(2L).symbol("BAF.MF").name("Balanced Advantage Fund").amfiSchemeCode("111")
            .quantity(new BigDecimal("1000")).averageCost(new BigDecimal("40")).currentPrice(new BigDecimal("50")).build();
        when(context.getAllHoldings(USER)).thenReturn(List.of(infy, baf));
        when(context.build(USER)).thenReturn(PortfolioContext.builder()
            .stocksValue(new BigDecimal("700000")).fdValue(new BigDecimal("300000"))
            .rdValue(BigDecimal.ZERO).epfValue(BigDecimal.ZERO).cashValue(BigDecimal.ZERO)
            .otherAssetsValue(BigDecimal.ZERO).build());
        when(rebalancing.sizeAndPrice(eq("ALLOCATION"), eq("EQUITY"), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
            .thenAnswer(i -> TrimSuggestionDto.builder().symbol("INFY.NS").suggestedSellValue(i.getArgument(3))
                .taxImpact(TaxImpactDto.builder().tax(new BigDecimal("6500")).exitLoad(BigDecimal.ZERO).build()).build());
    }

    @Test
    void equityOverweightWithoutNewMoneyListsATaxCostedSale() {
        targets("60", "40");
        holdings();

        AllocationPlanResponse r = service.plan(USER, null);

        assertThat(r.targetsSet()).isTrue();
        assertThat(r.measuredTotal()).isEqualByComparingTo("1000000");
        assertThat(r.unclassified()).singleElement().satisfies(u -> assertThat(u.name()).isEqualTo("Balanced Advantage Fund"));
        var equity = r.drift().stream().filter(d -> d.assetClass() == AssetClass.EQUITY).findFirst().orElseThrow();
        assertThat(equity.actualPct()).isEqualByComparingTo("70");
        assertThat(equity.outOfBand()).isTrue();
        assertThat(r.sellAlternatives()).singleElement().satisfies(s -> {
            assertThat(s.getSuggestedSellValue()).isEqualByComparingTo("100000");
            assertThat(s.getSelectionReason()).contains("₹6500");
        });
        assertThat(r.notes()).anyMatch(n -> n.contains("New money of ₹166667"));
        assertThat(r.notes()).anyMatch(n -> n.contains("left out of the mix"));
    }

    @Test
    void enoughNewMoneyMeansNoSale() {
        targets("60", "40");
        holdings();

        AllocationPlanResponse r = service.plan(USER, new BigDecimal("200000"));

        assertThat(r.newMoney().split().get(AssetClass.DEBT)).isPositive();
        assertThat(r.newMoney().after()).noneMatch(AllocationPlanner.Drift::outOfBand);
        assertThat(r.sellAlternatives()).isEmpty();
    }

    @Test
    void withoutTargetsThereIsNoPlan() {
        when(repo.findByUserId(USER)).thenReturn(List.of());
        holdings();
        AllocationPlanResponse r = service.plan(USER, null);
        assertThat(r.targetsSet()).isFalse();
        assertThat(r.newMoney()).isNull();
        assertThat(r.notes()).anyMatch(n -> n.contains("No target mix is set"));
    }

    @Test
    void targetsMustAddUpToHundred() {
        assertThatThrownBy(() -> service.saveTargets(USER, Map.of("EQUITY", new BigDecimal("60"), "DEBT", new BigDecimal("30"))))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("add up to 90");
        assertThatThrownBy(() -> service.saveTargets(USER, Map.of("CRYPTO", new BigDecimal("100"))))
            .isInstanceOf(ResponseStatusException.class);
        assertThat(service.saveTargets(USER, Map.of("equity", new BigDecimal("70"), "DEBT", new BigDecimal("30"))))
            .containsEntry(AssetClass.EQUITY, new BigDecimal("70.00"));
    }

    @Test
    void fundsArePlacedByCategoryOrDeclaredType() {
        assertThat(TargetAllocationService.assetClass("Equity Scheme - Large Cap Fund", Treatment.EQUITY_ORIENTED)).isEqualTo(AssetClass.EQUITY);
        assertThat(TargetAllocationService.assetClass("Debt Scheme - Liquid Fund", Treatment.SPECIFIED)).isEqualTo(AssetClass.DEBT);
        assertThat(TargetAllocationService.assetClass("Other Scheme - Gold ETF", Treatment.OTHER)).isEqualTo(AssetClass.GOLD);
        assertThat(TargetAllocationService.assetClass("Other Scheme - Index Funds", Treatment.UNKNOWN)).isNull();
        assertThat(TargetAllocationService.assetClass("Other Scheme - Index Funds", Treatment.EQUITY_ORIENTED)).isEqualTo(AssetClass.EQUITY);
        assertThat(TargetAllocationService.assetClass("Hybrid Scheme - Aggressive Hybrid Fund", Treatment.EQUITY_ORIENTED)).isNull();
    }
}
