package com.marketai.provenance;

import com.marketai.common.ledger.Provenance;
import com.marketai.expense.entity.Expense;
import com.marketai.expense.repository.ExpenseRepository;
import com.marketai.gmail.entity.ImportedTransactionFingerprint;
import com.marketai.gmail.entity.ProcessedEmail;
import com.marketai.gmail.repository.ImportedTransactionFingerprintRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.rent.repository.RentRepository;
import com.marketai.tracking.repository.FixedDepositRepository;
import com.marketai.tracking.repository.RecurringDepositRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProvenanceServiceTest {

    private static final long USER = 7L;

    private ExpenseRepository expenses;
    private TransactionRepository transactions;
    private ImportedTransactionFingerprintRepository fingerprints;
    private ProcessedEmailRepository emails;
    private ProvenanceService service;

    @BeforeEach
    void setUp() {
        expenses = mock(ExpenseRepository.class);
        transactions = mock(TransactionRepository.class);
        fingerprints = mock(ImportedTransactionFingerprintRepository.class);
        emails = mock(ProcessedEmailRepository.class);
        service = new ProvenanceService(expenses, mock(IncomeRepository.class), transactions,
            mock(FixedDepositRepository.class), mock(RecurringDepositRepository.class), mock(RentRepository.class),
            fingerprints, emails);
        when(fingerprints.findFirstByUserIdAndFingerprint(anyLong(), any())).thenReturn(Optional.empty());
        when(emails.findByUserIdAndGmailMessageId(anyLong(), any())).thenReturn(Optional.empty());
    }

    @Test
    void emailImportedExpenseShowsTheEmailTheImportLogAndTheExtractor() {
        Expense e = Expense.builder().id(1L).userId(USER).sourceEmailId("msg-1").sourceFingerprint("fp-1").build();
        when(expenses.findByIdAndUserId(1L, USER)).thenReturn(Optional.of(e));
        LocalDateTime imported = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(fingerprints.findFirstByUserIdAndFingerprint(USER, "fp-1")).thenReturn(Optional.of(
            ImportedTransactionFingerprint.builder().fingerprint("fp-1").extractionMethod(Provenance.PDF_LLM)
                .extractionConfidence(0.93).attachmentId("att-9").description("Debit ₹500 at SWIGGY")
                .duplicateState("NEW").extractionVersion("ollama:qwen2.5:7b/transaction-extraction-v1")
                .importedAt(imported).build()));
        when(emails.findByUserIdAndGmailMessageId(USER, "msg-1")).thenReturn(Optional.of(
            ProcessedEmail.builder().gmailMessageId("msg-1").sender("alerts@bank.example").build()));

        ProvenanceService.SourceView v = service.sourceOf(USER, "expense", 1L);

        assertThat(v.getOrigin()).isEqualTo(Provenance.PDF_LLM);
        assertThat(v.getConfidence()).isEqualTo(0.93);
        assertThat(v.getGmailLink()).isEqualTo("https://mail.google.com/mail/u/0/#all/msg-1");
        assertThat(v.getEmailSender()).isEqualTo("alerts@bank.example");
        assertThat(v.getAttachmentId()).isEqualTo("att-9");
        assertThat(v.getDuplicateState()).isEqualTo("NEW");
        assertThat(v.getImportedAt()).isEqualTo(imported);
        assertThat(v.getExtractionVersion()).contains("transaction-extraction-v1");
    }

    @Test
    void emailExpenseWithoutAnImportLogIsStillAttributedToEmailWithNoInventedConfidence() {
        when(expenses.findByIdAndUserId(2L, USER)).thenReturn(Optional.of(
            Expense.builder().id(2L).userId(USER).sourceEmailId("msg-2").build()));

        ProvenanceService.SourceView v = service.sourceOf(USER, "expense", 2L);

        assertThat(v.getOrigin()).isEqualTo(Provenance.EMAIL_LLM);
        assertThat(v.getConfidence()).isNull();
        assertThat(v.getAttachmentId()).isNull();
    }

    @Test
    void handEnteredExpenseIsManualWithNoLink() {
        when(expenses.findByIdAndUserId(3L, USER)).thenReturn(Optional.of(Expense.builder().id(3L).userId(USER).build()));

        ProvenanceService.SourceView v = service.sourceOf(USER, "expense", 3L);

        assertThat(v.getOrigin()).isEqualTo(Provenance.MANUAL);
        assertThat(v.getGmailLink()).isNull();
        assertThat(v.getGmailMessageId()).isNull();
    }

    @Test
    void tradeFromBeforeProvenanceExistedIsUnknownNotManual() {
        Transaction t = Transaction.builder().id(4L).build();
        t.setProvenance(null);
        when(transactions.findByIdAndHolding_Portfolio_User_Id(4L, USER)).thenReturn(Optional.of(t));

        assertThat(service.sourceOf(USER, "transaction", 4L).getOrigin()).isEqualTo("UNKNOWN");
    }

    @Test
    void tradeUsesItsEmbeddedProvenance() {
        Transaction t = Transaction.builder().id(5L).build();
        t.setProvenance(Provenance.builder().sourceEmailId("msg-5").extractionMethod(Provenance.EMAIL_LLM)
            .extractionConfidence(0.88).build());
        when(transactions.findByIdAndHolding_Portfolio_User_Id(5L, USER)).thenReturn(Optional.of(t));

        ProvenanceService.SourceView v = service.sourceOf(USER, "transaction", 5L);

        assertThat(v.getOrigin()).isEqualTo(Provenance.EMAIL_LLM);
        assertThat(v.getConfidence()).isEqualTo(0.88);
        assertThat(v.getGmailMessageId()).isEqualTo("msg-5");
    }

    @Test
    void anotherUsersRecordIsNotFoundAndUnknownKindsAreRejected() {
        when(expenses.findByIdAndUserId(9L, USER)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sourceOf(USER, "expense", 9L))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.sourceOf(USER, "holding", 1L))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(400));
    }
}
