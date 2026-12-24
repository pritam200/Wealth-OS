package com.marketai.tax.lot;

import com.marketai.analyst.dto.AnalystAssessment;
import com.marketai.analyst.service.AnalystService;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.market.service.MarketDataService;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.recommendation.dto.MfRecommendationRequest;
import com.marketai.recommendation.service.RecommendationEngine;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.tax.dto.CapitalGainsExportRow;
import com.marketai.tax.service.TaxService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InvestmentLotAndTaxExportTest {

    @Autowired private UserRepository userRepo;
    @Autowired private PortfolioRepository portfolioRepo;
    @Autowired private HoldingRepository holdingRepo;
    @Autowired private PortfolioService portfolioService;
    @Autowired private InvestmentLotRepository lotRepo;
    @Autowired private LotConsumptionRepository consumptionRepo;
    @Autowired private MfRedemptionRepository redemptionRepo;
    @Autowired private TaxService taxService;

    @Test
    void persistedLotsDrivePerLotMixedMfExportWithIsinAndStampDuty() {
        User u = userRepo.save(User.builder()
            .email("lot-tax-" + System.nanoTime() + "@test.local")
            .password("hash")
            .name("Lot Tester")
            .build());
        Portfolio p = portfolioRepo.save(Portfolio.builder().user(u).name("MF").build());

        LocalDate buy1Date = LocalDate.of(2024, 1, 10);
        LocalDate buy2Date = LocalDate.of(2026, 2, 10);
        LocalDate sellDate = LocalDate.of(2026, 7, 15);

        AddHoldingRequest r1 = new AddHoldingRequest();
        r1.setSymbol("PPFAS.MF");
        r1.setName("Parag Parikh Flexi Cap");
        r1.setQuantity(new BigDecimal("100"));
        r1.setPrice(new BigDecimal("50"));
        r1.setTransactionDate(buy1Date);
        r1.setStampDuty(new BigDecimal("2.50"));
        r1.setFolio("FOLIO-9911");
        r1.setIsin("INF879O01027");
        Holding h = portfolioService.addHolding(p.getId(), u.getId(), r1);

        AddHoldingRequest r2 = new AddHoldingRequest();
        r2.setSymbol("PPFAS.MF");
        r2.setName("Parag Parikh Flexi Cap");
        r2.setQuantity(new BigDecimal("100"));
        r2.setPrice(new BigDecimal("70"));
        r2.setTransactionDate(buy2Date);
        r2.setFolio("FOLIO-9911");
        r2.setIsin("INF879O01027");
        h = portfolioService.addHolding(p.getId(), u.getId(), r2);

        List<InvestmentLot> lotsBefore = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(h.getId());
        assertThat(lotsBefore).hasSize(2);
        assertThat(lotsBefore.get(0).getStampDuty()).isEqualByComparingTo("2.50");
        assertThat(lotsBefore.get(0).getFolio()).isEqualTo("FOLIO-9911");
        assertThat(lotsBefore.get(0).getIsin()).isEqualTo("INF879O01027");

        // Redeem 150 units -> consumes all 100 from buy1 (LTCG) and 50 from buy2 (STCG)
        portfolioService.sellHolding(p.getId(), h.getId(), u.getId(), new BigDecimal("150"), new BigDecimal("80"), sellDate);

        List<InvestmentLot> lotsAfter = lotRepo.findByHoldingIdOrderByPurchaseDateAscIdAsc(h.getId());
        assertThat(lotsAfter.get(0).getRemainingUnits()).isEqualByComparingTo("0.0000");
        assertThat(lotsAfter.get(1).getRemainingUnits()).isEqualByComparingTo("50.0000");

        MfRedemption red = redemptionRepo.findByUserIdOrderByRedemptionDateDesc(u.getId()).get(0);
        assertThat(red.getGainType()).isEqualTo("MIXED");
        assertThat(red.getIsin()).isEqualTo("INF879O01027");

        List<LotConsumption> consumptions = consumptionRepo.findByRedemptionIdOrderByIdAsc(red.getId());
        assertThat(consumptions).hasSize(2);

        List<CapitalGainsExportRow> export = taxService.capitalGainsExport(u.getId(), 2026);
        assertThat(export).hasSize(2);
        assertThat(export.get(0).acquisitionDate()).isEqualTo(buy1Date);
        assertThat(export.get(0).quantity()).isEqualByComparingTo("100");
        assertThat(export.get(0).gainType()).isEqualTo("LTCG");
        assertThat(export.get(0).isin()).isEqualTo("INF879O01027");
        assertThat(export.get(0).acquisitionValue()).isNotNull();
        assertThat(export.get(0).saleValue()).isEqualByComparingTo("8000.00");

        assertThat(export.get(1).acquisitionDate()).isEqualTo(buy2Date);
        assertThat(export.get(1).quantity()).isEqualByComparingTo("50");
        assertThat(export.get(1).gainType()).isEqualTo("STCG");
        assertThat(export.get(1).saleValue()).isEqualByComparingTo("4000.00");
    }

    @Test
    void recommendMfEvaluatesPerLotStcgLtcgExitLoadAndUnknownDates() {
        RecommendationEngine engine = new RecommendationEngine(mock(AnalystService.class), mock(MarketDataService.class));
        LocalDate today = LocalDate.now();

        // Mixed SIP: 100 LTCG units (2 years old) + 50 STCG units (90 days old, inside exit load) + 20 unknown-date units
        MfRecommendationRequest req = new MfRecommendationRequest();
        req.setSymbol("TEST.MF");
        req.setFundName("Test Flexi Cap");
        req.setBuyDate(today.minusYears(2));
        req.setQuantity(new BigDecimal("170"));
        req.setInvestedValue(new BigDecimal("17000"));
        req.setCurrentValue(new BigDecimal("25500")); // NAV = 150
        req.setLots(List.of(
            new MfRecommendationRequest.LotSummary(today.minusYears(2), false, new BigDecimal("100"), new BigDecimal("100")),
            new MfRecommendationRequest.LotSummary(today.minusDays(90), false, new BigDecimal("50"), new BigDecimal("100")),
            new MfRecommendationRequest.LotSummary(null, true, new BigDecimal("20"), new BigDecimal("100"))
        ));

        // Without the scheme's terms no exit load is assumed, and the fund's tax type is flagged unknown.
        AnalystAssessment plain = engine.recommendMf(req);
        assertThat(plain.getRisks()).noneMatch(r -> r.contains("exit-load period"));
        assertThat(plain.getTaxImpact()).contains("tax type is not known");

        org.springframework.test.util.ReflectionTestUtils.setField(engine, "fundTerms",
            (com.marketai.ports.FundTerms) (user, code, isin) -> new com.marketai.ports.FundTerms.Terms(code,
                "Equity Scheme - Flexi Cap Fund", new com.marketai.ports.FundTerms.ExitLoad(365, new BigDecimal("0.01")), null, "SID"));
        AnalystAssessment a = engine.recommendMf(req);
        assertThat(a.getTaxImpact()).contains("LTCG-eligible (100 units)");
        assertThat(a.getTaxImpact()).contains("STCG (50 units)");
        assertThat(a.getTaxImpact()).contains("20 units have unknown dates (never assumed LTCG)");
        assertThat(a.getTaxImpact()).doesNotContain("tax type is not known");
        assertThat(a.getRisks()).anyMatch(r -> r.contains("50 units are inside the exit-load period (1% if redeemed within 365 days)"));

        // Pure unknown-date lots must never be classified as LTCG
        MfRecommendationRequest unknownOnly = new MfRecommendationRequest();
        unknownOnly.setSymbol("UNK.MF");
        unknownOnly.setQuantity(new BigDecimal("100"));
        unknownOnly.setInvestedValue(new BigDecimal("10000"));
        unknownOnly.setCurrentValue(new BigDecimal("15000"));
        unknownOnly.setLots(List.of(
            new MfRecommendationRequest.LotSummary(null, true, new BigDecimal("100"), new BigDecimal("100"))
        ));
        AnalystAssessment unk = engine.recommendMf(unknownOnly);
        assertThat(unk.getTaxImpact()).contains("not treated as LTCG");
        assertThat(unk.getRisks()).anyMatch(r -> r.contains("not treated as LTCG"));
    }
}
