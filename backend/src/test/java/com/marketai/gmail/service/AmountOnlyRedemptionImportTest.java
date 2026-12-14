package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.document.identity.ReferenceHarvester;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.parser.ParsedEmail;
import com.marketai.gmail.repository.ImportedTransactionFingerprintRepository;
import com.marketai.mf.entity.MfNavHistory;
import com.marketai.mf.service.HeldFundResolver;
import com.marketai.mf.service.MfNavHistoryService;
import com.marketai.portfolio.entity.Holding;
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
 * The HDFC Flexi Cap credit: "FT- HDFC MUTUAL FUND REDEMPTION NEW A/C - HDFC Flexi Cap Fund DP Growth" for
 * ₹3,28,797.46 on 11 Nov, no units stated, against 133.081 units held and the request of 6 Nov on file.
 */
class AmountOnlyRedemptionImportTest {

    static final Long USER = 9L;
    static final String SYMBOL = "HDFCFLEXICAPFUNDDIRECTPLANGROW.MF";

    private PortfolioService portfolioService;
    private HeldFundResolver heldFunds;
    private MfNavHistoryService navHistory;
    private MfRedemptionRequests requests;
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
        Holding h = new Holding();
        h.setId(78L);
        h.setSymbol(SYMBOL);
        h.setName("HDFC Flexi Cap Fund - Direct Plan - Growth Option");
        h.setAmfiSchemeCode("118955");
        when(portfolioService.getUserPortfolios(USER)).thenReturn(List.of(p));
        when(portfolioService.resolveFundSymbol(any(), any(), any())).thenAnswer(i -> i.getArgument(1));
        when(portfolioService.findHoldingId(1L, SYMBOL)).thenReturn(78L);
        when(portfolioService.unitsHeldOn(eq(78L), any())).thenReturn(new BigDecimal("133.0810"));

        heldFunds = mock(HeldFundResolver.class);
        when(heldFunds.find(eq(USER), anyString(), any(), any(), any())).thenReturn(Optional.of(new HeldFundResolver.Held(p, h)));
        navHistory = mock(MfNavHistoryService.class);
        when(navHistory.navApplicableOn(eq("118955"), eq(LocalDate.of(2026, 11, 6)), anyInt())).thenReturn(Optional.of(
            MfNavHistory.builder().schemeCode("118955").date(LocalDate.of(2026, 11, 6)).nav(new BigDecimal("2335.942")).build()));
        requests = mock(MfRedemptionRequests.class);
        EmailFinancialEvent request = EmailFinancialEvent.builder().id(1389L).eventDate(LocalDate.of(2026, 11, 6)).build();
        when(requests.findOpenRequest(eq(USER), eq(78L), eq(LocalDate.of(2026, 11, 11)))).thenReturn(Optional.of(request));

        importer = new ParsedEmailImporter(
            mock(com.marketai.tracking.service.TrackingService.class), portfolioService,
            mock(com.marketai.income.repository.IncomeRepository.class), mock(com.marketai.expense.repository.ExpenseRepository.class),
            mock(com.marketai.card.repository.CreditCardRepository.class), mock(com.marketai.card.repository.CardStatementRepository.class),
            mock(com.marketai.card.repository.CardPaymentRepository.class), mock(com.marketai.tracking.repository.FixedDepositRepository.class),
            mock(com.marketai.tracking.repository.RecurringDepositRepository.class),
            new TransactionFingerprinter(), fpRepo, new ReferenceHarvester(), mock(TransactionMatchScorer.class),
            mock(com.marketai.rent.service.RentService.class));
        ReflectionTestUtils.setField(importer, "heldFunds", heldFunds);
        ReflectionTestUtils.setField(importer, "navHistory", navHistory);
        ReflectionTestUtils.setField(importer, "redemptionRequests", requests);
    }

    private ParsedEmail credit(String amount) {
        return ParsedEmail.builder().type(ParsedEmail.Type.MF_REDEEM).fundName("HDFC Flexi Cap Fund DP Growth")
            .amount(new BigDecimal(amount)).tradeDate(LocalDate.of(2026, 11, 11)).sourceDescription("bank statement").build();
    }

    @Test
    @DisplayName("proceeds with no units sell the held lot at the request day's NAV, keep the requested date, and complete the request")
    void bookedAsAFullRedemptionOnTheRequestDay() throws Exception {
        importer.importParsedEmail(USER, new User(), credit("328797.46"), "msg-1", null);

        ArgumentCaptor<BigDecimal> units = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<BigDecimal> price = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<LocalDate> date = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<String> note = ArgumentCaptor.forClass(String.class);
        verify(portfolioService).sellHolding(eq(1L), eq(78L), eq(USER), units.capture(), price.capture(), date.capture(), any(),
            eq(BigDecimal.ZERO), eq("REDEMPTION"), isNull(), isNull(), note.capture());
        assertThat(units.getValue()).isEqualByComparingTo("133.0810");
        assertThat(units.getValue().multiply(price.getValue())).isCloseTo(new BigDecimal("328797.46"),
            org.assertj.core.data.Offset.offset(new BigDecimal("0.05")));
        assertThat(date.getValue()).isEqualTo(LocalDate.of(2026, 11, 6));
        assertThat(note.getValue()).contains("whole holding").contains("requested on 2026-11-06");
        verify(requests).completeFor(eq(USER), eq(78L), eq(LocalDate.of(2026, 11, 6)), any(), any(), anyString());
        verify(portfolioService, never()).addHolding(any(), any(), any());
    }

    @Test
    @DisplayName("proceeds that imply far more units than were held are a missing purchase, not a clamped sale")
    void exceedingTheHoldingIsRejected() {
        when(portfolioService.unitsHeldOn(eq(78L), any())).thenReturn(new BigDecimal("40"));
        assertThatThrownBy(() -> importer.importParsedEmail(USER, new User(), credit("328797.46"), "msg-2", null))
            .isInstanceOf(ImportRejectedException.class).hasMessageContaining("purchase is probably missing");
        verify(portfolioService, never()).sellHolding(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a smaller credit redeems only the units it pays for")
    void partialRedemption() throws Exception {
        importer.importParsedEmail(USER, new User(), credit("100000"), "msg-3", null);
        ArgumentCaptor<BigDecimal> units = ArgumentCaptor.forClass(BigDecimal.class);
        verify(portfolioService).sellHolding(any(), eq(78L), any(), units.capture(), any(), any(), any(), any(), any(), any(), any(), anyString());
        assertThat(units.getValue()).isEqualByComparingTo(new BigDecimal("100000").divide(new BigDecimal("2335.942"), 4, java.math.RoundingMode.HALF_UP));
    }

    @Test
    @DisplayName("without a published NAV nothing is invented: the credit waits and is retried")
    void noNavWaits() {
        when(navHistory.navApplicableOn(any(), any(), anyInt())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> importer.importParsedEmail(USER, new User(), credit("328797.46"), "msg-4", null))
            .isInstanceOf(ImportRejectedException.class).hasMessageContaining("not published yet");
    }

    @Test
    @DisplayName("a request for all units redeems every unit held when the credit implies slightly fewer, leaving no residue; a plain request does not")
    void allFreeUnitsLeavesNoResidue() throws Exception {
        when(portfolioService.unitsHeldOn(eq(78L), any())).thenReturn(new BigDecimal("142.1789"));
        EmailFinancialEvent plain = EmailFinancialEvent.builder().id(1389L).eventDate(LocalDate.of(2026, 11, 6))
            .evidence("Transaction Initiated Date 06-Nov-2026").build();
        when(requests.findOpenRequest(eq(USER), eq(78L), eq(LocalDate.of(2026, 11, 11)))).thenReturn(Optional.of(plain));
        importer.importParsedEmail(USER, new User(), credit("328797.46"), "msg-plain", null);
        ArgumentCaptor<BigDecimal> partial = ArgumentCaptor.forClass(BigDecimal.class);
        verify(portfolioService).sellHolding(any(), eq(78L), any(), partial.capture(), any(), any(), any(), any(), any(), any(), any(), anyString());
        assertThat(partial.getValue()).as("without the request's words this reads as a part-redemption")
            .isEqualByComparingTo(new BigDecimal("328797.46").divide(new BigDecimal("2335.942"), 4, java.math.RoundingMode.HALF_UP));

        org.mockito.Mockito.clearInvocations(portfolioService);
        EmailFinancialEvent all = EmailFinancialEvent.builder().id(1389L).eventDate(LocalDate.of(2026, 11, 6))
            .evidence("Transaction Initiated Date 06-Nov-2026 10:18:09 AM Redeem All Free Units").build();
        when(requests.findOpenRequest(eq(USER), eq(78L), eq(LocalDate.of(2026, 11, 11)))).thenReturn(Optional.of(all));
        importer.importParsedEmail(USER, new User(), credit("328797.46"), "msg-all", null);
        ArgumentCaptor<BigDecimal> units = ArgumentCaptor.forClass(BigDecimal.class);
        ArgumentCaptor<String> note = ArgumentCaptor.forClass(String.class);
        verify(portfolioService).sellHolding(any(), eq(78L), any(), units.capture(), any(), any(), any(), any(), any(), any(), any(), note.capture());
        assertThat(units.getValue()).isEqualByComparingTo("142.1789");
        assertThat(note.getValue()).contains("whole holding");
    }
}
