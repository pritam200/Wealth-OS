package com.marketai.card.optimizer;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.service.RewardProgramResolver;
import com.marketai.card.rewards.service.SeedViews;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * "Should I get this card?" must be answered with the same net-value rigor as "should I keep
 * this card?" — computed against the user's own spend, not a catalog headline rate.
 */
class CardOptimizerProspectiveTest {

    private CreditCardRepository cardRepository;
    private SpendAggregator spendAggregator;
    private CardOptimizerService optimizer;

    @BeforeEach
    void setup() {
        cardRepository = mock(CreditCardRepository.class);
        spendAggregator = mock(SpendAggregator.class);
        optimizer = new CardOptimizerService(cardRepository, spendAggregator,
            new RewardCatalogService(List.of(SeedViews.provider())), new RewardProgramResolver(List.of()));
    }

    @Test
    void feeIsChargedUntilTheWaiverThresholdIsReached() {
        // HDFC Millennia: ₹1,000 + GST fee, waived at ₹1,00,000 a year; 5% on Dining in the catalog.
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "40000"));
        CardOptimizerService.CardVerdict below = optimizer.analyseCatalogCard(1L, "HDFC Millennia").getVerdict();
        assertThat(below.getAnnualFeeWithGst()).isEqualByComparingTo("1180.00");
        assertThat(below.getNetValue()).isEqualByComparingTo("820.00");
        assertThat(below.getFeeWaiverSpend()).isEqualByComparingTo("100000");
        assertThat(below.getFeeWaiverProgress()).isEqualByComparingTo("0.40");

        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "120000"));
        CardOptimizerService.CardVerdict above = optimizer.analyseCatalogCard(1L, "HDFC Millennia").getVerdict();
        assertThat(above.getNetValue()).isEqualByComparingTo("6000.00");
        assertThat(above.getFeeWaiverProgress()).isEqualByComparingTo("1");
        assertThat(above.getVerdict()).isEqualTo(CardOptimizerService.Verdict.KEEP);
        assertThat(above.getNotes()).anyMatch(n -> n.contains("fee-waiver threshold"));
    }

    @Test
    void ownedCardWithAKnownProgrammeIsValuedFromTheIssuerEarnTable() {
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Shopping", "120000"));
        CreditCard moneyBack = CreditCard.builder().id(2L).userId(1L).name("HDFC MoneyBack+").issuer("HDFC")
            .network("Mastercard").annualFee(new BigDecimal("500")).rewardRates(new LinkedHashMap<>()).build();
        when(cardRepository.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(moneyBack));

        CardOptimizerService.CardVerdict v = optimizer.analyse(1L).getPortfolio().get(0);
        assertThat(v.getRewardBasis()).isEqualTo("ISSUER_EARN_TABLE");
        assertThat(v.getProjectedAnnualRewards()).isPositive();
        assertThat(v.getNotes()).anyMatch(n -> n.contains("earn table"));
    }

    @Test
    void spendPlanSendsEachCategoryToTheBestOwnedCardAndShowsRegaliaGoldsThresholdGaps() {
        SpendAggregator.CategorySpend dining = SpendAggregator.CategorySpend.builder().category("Dining")
            .observedAmount(new BigDecimal("30000")).projectedAnnual(new BigDecimal("120000")).txnCount(30).inferred(true).build();
        SpendAggregator.CategorySpend unknown = SpendAggregator.CategorySpend.builder().category("Uncategorized")
            .observedAmount(new BigDecimal("10000")).projectedAnnual(new BigDecimal("40000")).txnCount(5).inferred(true).build();
        when(spendAggregator.aggregate(1L)).thenReturn(SpendAggregator.SpendProfile.builder()
            .days(90).observedSpend(new BigDecimal("40000")).projectedAnnualSpend(new BigDecimal("160000"))
            .annualizationBasis("test").coverage(new BigDecimal("0.75")).byCategory(List.of(dining, unknown))
            .note("test profile").build());
        CreditCard regalia = CreditCard.builder().id(1L).userId(1L).name("HDFC Regalia Gold").issuer("HDFC")
            .network("Visa").annualFee(new BigDecimal("2500")).rewardRates(new LinkedHashMap<>()).build();
        CreditCard plain = CreditCard.builder().id(2L).userId(1L).name("Some Bank Card").issuer("Some Bank")
            .annualFee(BigDecimal.ZERO).rewardRates(new LinkedHashMap<>(Map.of("Dining", new BigDecimal("0.1")))).build();
        when(cardRepository.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(regalia, plain));

        CardOptimizerService.OptimizerResult r = optimizer.analyse(1L);

        assertThat(r.getUncategorisedPct()).isEqualByComparingTo("25.0");
        assertThat(r.getCaveats().get(0)).contains("25% of your card spend has no category");
        CardOptimizerService.AllocationPlan plan = r.getAllocation();
        assertThat(plan.getRows()).singleElement().satisfies(row -> {
            assertThat(row.getCategory()).isEqualTo("Dining");
            assertThat(row.getCardName()).isEqualTo("HDFC Regalia Gold");
            assertThat(row.getRunnerUp()).isEqualTo("Some Bank Card");
        });
        assertThat(plan.getThresholds()).anySatisfy(g -> {
            assertThat(g.getMilestoneKey()).isEqualTo("renewal_fee_waiver");
            assertThat(g.getShortfall()).isEqualByComparingTo("280000");
            assertThat(g.isReached()).isFalse();
        });
        assertThat(plan.getThresholds()).anySatisfy(g -> {
            assertThat(g.getMilestoneKey()).isEqualTo("quarterly_voucher");
            assertThat(g.getPlannedPerWindow()).isEqualByComparingTo("30000");
        });
        assertThat(plan.getThresholds()).noneMatch(g -> g.getMilestoneKey().equals("annual_flight_voucher_500k"));
        CardOptimizerService.CardVerdict rg = r.getPortfolio().stream().filter(v -> v.getCardId() == 1L).findFirst().orElseThrow();
        assertThat(rg.getAnnualFeeWithGst()).isEqualByComparingTo("2950.00");
    }

    private SpendAggregator.SpendProfile trustworthySpend(String category, String projectedAnnual) {
        SpendAggregator.CategorySpend cs = SpendAggregator.CategorySpend.builder()
            .category(category)
            .observedAmount(new BigDecimal("10000"))
            .projectedAnnual(new BigDecimal(projectedAnnual))
            .txnCount(20).inferred(true).build();
        return SpendAggregator.SpendProfile.builder()
            .days(90).observedSpend(new BigDecimal("10000"))
            .projectedAnnualSpend(new BigDecimal(projectedAnnual))
            .annualizationBasis("test").coverage(new BigDecimal("0.90"))
            .byCategory(List.of(cs)).note("test profile").build();
    }

    @Test
    void unknownCatalogCardNameIsRejected() {
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "40000"));
        assertThatThrownBy(() -> optimizer.analyseCatalogCard(1L, "Not A Real Card"))
            .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void prospectiveVerdictHasNoCardIdSinceTheUserDoesNotOwnItYet() {
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "40000"));
        CardOptimizerService.ProspectiveResult result = optimizer.analyseCatalogCard(1L, "HDFC Millennia");

        assertThat(result.getVerdict().getCardId()).isNull();
        assertThat(result.getVerdict().getCardName()).isEqualTo("HDFC Millennia");
        // HDFC Millennia earns 5% on Dining with no cap relevant here at this spend level.
        assertThat(result.getVerdict().getProjectedAnnualRewards())
            .isEqualByComparingTo(new BigDecimal("2000.00")); // 5% of 40000
    }

    @Test
    void catalogRankingExcludesCardsTheUserAlreadyOwns() {
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "40000"));
        CreditCard owned = CreditCard.builder().id(9L).userId(1L).name("HDFC Millennia")
            .annualFee(BigDecimal.ZERO).rewardRates(new LinkedHashMap<>()).build();
        when(cardRepository.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of(owned));

        CardOptimizerService.CatalogRanking ranking = optimizer.analyseAllCatalogCards(1L);

        assertThat(ranking.getCandidates())
            .extracting(CardOptimizerService.CardVerdict::getCardName)
            .doesNotContain("HDFC Millennia");
        assertThat(ranking.getCandidates()).isNotEmpty();
    }

    @Test
    void catalogRankingSortsByNetValueDescending() {
        when(spendAggregator.aggregate(1L)).thenReturn(trustworthySpend("Dining", "40000"));
        when(cardRepository.findByUserIdOrderByCreatedAtDesc(1L)).thenReturn(List.of());

        CardOptimizerService.CatalogRanking ranking = optimizer.analyseAllCatalogCards(1L);
        List<BigDecimal> netValues = ranking.getCandidates().stream()
            .map(CardOptimizerService.CardVerdict::getNetValue).toList();

        for (int i = 1; i < netValues.size(); i++) {
            assertThat(netValues.get(i - 1)).isGreaterThanOrEqualTo(netValues.get(i));
        }
    }

    @Test
    void lowCoverageSpendMakesProspectiveVerdictsAdvisoryOnly() {
        SpendAggregator.SpendProfile weak = SpendAggregator.SpendProfile.builder()
            .days(90).observedSpend(new BigDecimal("500"))
            .projectedAnnualSpend(new BigDecimal("2000"))
            .annualizationBasis("test").coverage(new BigDecimal("0.10"))
            .byCategory(List.of()).note("weak profile").build();
        when(spendAggregator.aggregate(1L)).thenReturn(weak);

        CardOptimizerService.ProspectiveResult result = optimizer.analyseCatalogCard(1L, "HDFC Millennia");
        assertThat(result.isTrustworthy()).isFalse();
        assertThat(result.getVerdict().getVerdict()).isEqualTo(CardOptimizerService.Verdict.UNKNOWN);
    }
}
