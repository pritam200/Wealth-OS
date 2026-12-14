package com.marketai.reconciliation.check;

import com.marketai.gmail.entity.DocumentCounts;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.gmail.service.MfRedemptionRequests;
import com.marketai.portfolio.repository.TransactionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StatementTotalsAndAmcCreditCheckTest {

    @Mock PendingPdfRepository pendingPdfRepo;
    @Mock ProcessedEmailRepository processedEmailRepo;
    @Mock EmailFinancialEventRepository events;
    @Mock TransactionRepository transactions;
    @Mock MfRedemptionRequests requests;

    private static PendingPdf pdf(long id, String docType, String filename, String detail) {
        DocumentCounts counts = new DocumentCounts();
        counts.setTotalsCheck("MISMATCHED");
        counts.setTotalsDetail(detail);
        return PendingPdf.builder().id(id).userId(1L).documentType(docType).filename(filename).counts(counts).build();
    }

    @Test
    void suppressesCreditCardSignInversionAndBrokerSummariesButKeepsTruncatedBankStatement() {
        PendingPdf ccSignFlip = pdf(156L, "CARD_STATEMENT", "CC_STMT_0001.pdf",
            "The statement's totals don't match the lines read from it (balance: opening ₹0.0 + credits − debits = ₹-12281.0, but the closing balance is ₹12281.0) — a line may have been missed or misread.");
        PendingPdf ccOverpaid = pdf(183L, "CARD_STATEMENT", "4854XXXXXXXXXX32_18-09-2026_718.pdf",
            "The statement's totals don't match the lines read from it (balance: opening ₹10466.16 + credits − debits = ₹21166.16, but the closing balance is ₹0.0) — a line may have been missed or misread.");
        PendingPdf ccCreditsOnly = pdf(181L, "CARD_STATEMENT", "6529XXXXXXXXXX86_18-08-2026_403.pdf",
            "The statement's totals don't match the lines read from it (credits: statement says ₹1046.4, lines add up to ₹0) — a line may have been missed or misread.");
        PendingPdf brokerRof = pdf(18L, null, "ROF_MA0001_2026.pdf",
            "The statement's totals don't match the lines read from it (credits: statement says ₹225193.9, lines add up to ₹0) — a line may have been missed or misread.");
        PendingPdf brokerWfl = pdf(130L, null, "WFL_2ZALJ6_2026.pdf",
            "The statement's totals don't match the lines read from it (balance: opening ₹23.59 + credits − debits = ₹0.00, but the closing balance is ₹23.59) — a line may have been missed or misread.");
        PendingPdf realPartialBank = pdf(240L, null, "Statement_0001.pdf",
            "The statement's totals don't match the lines read from it (count: the document says 211 transaction(s), 17 were read) — a line may have been missed or misread.");

        when(pendingPdfRepo.findByUserIdAndCounts_TotalsCheck(1L, "MISMATCHED"))
            .thenReturn(List.of(ccSignFlip, ccOverpaid, ccCreditsOnly, brokerRof, brokerWfl, realPartialBank));
        when(processedEmailRepo.findByUserIdAndCounts_TotalsCheck(1L, "MISMATCHED"))
            .thenReturn(List.of());

        var check = new StatementTotalsMismatchCheck(processedEmailRepo, pendingPdfRepo);
        var issues = check.run(1L);

        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).getReferenceId()).isEqualTo(240L);
    }

    @Test
    void unmatchedAmcCreditSkipsOtmBankDebitsButKeepsRealRedemptionCredits() {
        EmailFinancialEvent misclassifiedOtmDebit = EmailFinancialEvent.builder()
            .id(176L).userId(1L).eventType("MF/REDEMPTION").eventDate(LocalDate.now().minusDays(10))
            .amount(new BigDecimal("5000.00")).merchant("HDFC Mutual Fund OTM")
            .evidence("Rs.5000.00 has been debited from HDFC Bank Account **1234 towards HDFC Mutual Fund OTM/00001234.")
            .build();
        EmailFinancialEvent realRedemptionCredit = EmailFinancialEvent.builder()
            .id(999L).userId(1L).eventType("BANK/CREDIT").eventDate(LocalDate.now().minusDays(5))
            .amount(new BigDecimal("25000.00")).merchant("HDFC Mutual Fund")
            .evidence("Rs.25000.00 has been credited to your account from HDFC Mutual Fund redemption proceeds.")
            .build();

        when(transactions.findRecentSales(eq(1L), any())).thenReturn(List.of());
        when(events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(eq(1L), eq("MF/REDEMPTION"), any(), any()))
            .thenReturn(List.of(misclassifiedOtmDebit));
        when(events.findByUserIdAndEventTypeAndEventDateBetweenOrderByEventDateDescIdDesc(eq(1L), eq("BANK/CREDIT"), any(), any()))
            .thenReturn(List.of(realRedemptionCredit));
        when(requests.openRequests(1L)).thenReturn(List.of());

        var check = new UnmatchedAmcCreditCheck(events, transactions, requests);
        var issues = check.run(1L);

        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).getReferenceId()).isEqualTo(999L);
    }
}
