package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.common.ledger.Provenance;
import com.marketai.document.identity.ReferenceHarvester;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.ImportedTransactionFingerprintRepository;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.ConfirmedFolios;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * SBI Focused Fund folio ending 4720: the user confirmed it is theirs, the imported CAS never listed it, and the notice of
 * 17 Nov states 73.307 units and no amount. It is booked against an assumed opening of exactly those units, at the published NAV.
 */
class ConfirmedFolioRedemptionTest {

    static final Long USER = 9L;
    static final String SYMBOL = "SBIFOCUSEDFUND.MF";

    private PortfolioService portfolioService;
    private ParsedEmailImporter importer;

    @BeforeEach
    void setUp() {
        portfolioService = mock(PortfolioService.class);
        ImportedTransactionFingerprintRepository fpRepo = mock(ImportedTransactionFingerprintRepository.class);
        when(fpRepo.existsByUserIdAndFingerprint(any(), anyString())).thenReturn(false);
        when(fpRepo.findFirstByUserIdAndExternalRefAndExternalRefType(any(), any(), any())).thenReturn(Optional.empty());
        when(fpRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        Portfolio p = new Portfolio();
        p.setId(1L);
        when(portfolioService.getUserPortfolios(USER)).thenReturn(List.of(p));
        when(portfolioService.resolveFundSymbol(any(), any(), any())).thenAnswer(i -> i.getArgument(1));
        when(portfolioService.findHoldingId(any(), any())).thenReturn(null);
        when(portfolioService.addAssumedFolioOpening(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(200L);

        MfSchemeLinkService schemeLinks = mock(MfSchemeLinkService.class);
        when(schemeLinks.resolveSameScheme("SBI Focused Fund")).thenReturn(Optional.of("119727"));
        when(schemeLinks.resolveSchemeCodeByFundName("SBI Focused Fund")).thenReturn(Optional.of("119727"));
        when(schemeLinks.isinOf("119727")).thenReturn(Optional.of("INF200K01RJ1"));
        MfNavHistoryService navHistory = mock(MfNavHistoryService.class);
        when(navHistory.navApplicableOn(eq("119727"), eq(LocalDate.of(2026, 11, 17)), anyInt())).thenReturn(Optional.of(
            MfNavHistory.builder().schemeCode("119727").date(LocalDate.of(2026, 11, 17)).nav(new BigDecimal("467.9")).build()));

        importer = new ParsedEmailImporter(
            mock(com.marketai.tracking.service.TrackingService.class), portfolioService,
            mock(com.marketai.income.repository.IncomeRepository.class), mock(com.marketai.expense.repository.ExpenseRepository.class),
            mock(com.marketai.card.repository.CreditCardRepository.class), mock(com.marketai.card.repository.CardStatementRepository.class),
            mock(com.marketai.card.repository.CardPaymentRepository.class), mock(com.marketai.tracking.repository.FixedDepositRepository.class),
            mock(com.marketai.tracking.repository.RecurringDepositRepository.class),
            new TransactionFingerprinter(), fpRepo, new ReferenceHarvester(), mock(TransactionMatchScorer.class),
            mock(com.marketai.rent.service.RentService.class));
        ReflectionTestUtils.setField(importer, "heldFunds", mock(HeldFundResolver.class));
        ReflectionTestUtils.setField(importer, "navHistory", navHistory);
        ReflectionTestUtils.setField(importer, "schemeLinks", schemeLinks);
        ReflectionTestUtils.setField(importer, "confirmedFolios", new ConfirmedFolios("4720"));
    }

    private static ParsedEmail redemption(String folio) {
        return ParsedEmail.builder().type(ParsedEmail.Type.MF_REDEEM).fundName("SBI Focused Fund").folio(folio)
            .units(new BigDecimal("73.307")).tradeDate(LocalDate.of(2026, 11, 17)).sourceDescription("scheduled redemption notice").build();
    }

    @Test
    @DisplayName("a redemption from the confirmed folio adds an opening for exactly its units, then sells them at the published NAV")
    void bookedAgainstAnAssumedOpening() throws Exception {
        importer.importParsedEmail(USER, new User(), redemption("XXXXX4720"), "msg-1", null);

        ArgumentCaptor<BigDecimal> units = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> price = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<LocalDate> lotDate = ArgumentCaptor.forClass(LocalDate.class);
        verify(portfolioService).addAssumedFolioOpening(eq(1L), eq(USER), eq(SYMBOL), eq("SBI Focused Fund"), eq("INF200K01RJ1"),
            eq("XXXXX4720"), units.capture(), price.capture(), lotDate.capture(), any(Provenance.class));
        assertThat(units.getValue()).isEqualByComparingTo("73.307");
        assertThat(price.getValue()).isEqualByComparingTo("467.9");
        assertThat(lotDate.getValue()).as("the day before the redemption").isEqualTo(LocalDate.of(2026, 11, 16));

        ArgumentCaptor<BigDecimal> soldUnits = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> soldPrice = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<LocalDate> soldOn = ArgumentCaptor.forClass(LocalDate.class);
        verify(portfolioService).sellHolding(eq(1L), eq(200L), eq(USER), soldUnits.capture(), soldPrice.capture(), soldOn.capture(), any(),
            eq(BigDecimal.ZERO), eq("REDEMPTION"), isNull(), isNull(), contains("states units only"));
        assertThat(soldUnits.getValue()).isEqualByComparingTo("73.307");
        assertThat(soldPrice.getValue()).isEqualByComparingTo("467.9");
        assertThat(soldOn.getValue()).isEqualTo(LocalDate.of(2026, 11, 17));
    }

    @Test
    @DisplayName("a redemption from any other folio with no holding is still refused: nothing is assumed about someone else's folio")
    void otherFoliosStillRefused() {
        assertThatThrownBy(() -> importer.importParsedEmail(USER, new User(), redemption("XXXXX1111"), "msg-2", null))
            .isInstanceOf(ImportRejectedException.class).hasMessageContaining("no matching holding");
        verify(portfolioService, never()).addAssumedFolioOpening(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(portfolioService, never()).sellHolding(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }
}
