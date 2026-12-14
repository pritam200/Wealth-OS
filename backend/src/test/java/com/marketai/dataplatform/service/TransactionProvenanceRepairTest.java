package com.marketai.dataplatform.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.ledger.Provenance;
import com.marketai.dataplatform.domain.*;
import com.marketai.dataplatform.pipeline.EmailEventNormalizer;
import com.marketai.dataplatform.pipeline.RawRecord;
import com.marketai.dataplatform.repo.CanonicalTransactionRepository;
import com.marketai.dataplatform.repo.FinancialAccountRepository;
import com.marketai.dataplatform.repo.RawFinancialDataRepository;
import com.marketai.dataplatform.repo.TransactionSourceRepository;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TransactionProvenanceRepairTest {

    @Autowired private UserRepository users;
    @Autowired private PortfolioRepository portfolios;
    @Autowired private PortfolioService portfolioService;
    @Autowired private TransactionRepository legacyTxns;
    @Autowired private FinancialAccountRepository accountRepo;
    @Autowired private RawDataStore rawStore;
    @Autowired private RawFinancialDataRepository rawRepo;
    @Autowired private CanonicalTransactionRepository canonicalRepo;
    @Autowired private TransactionSourceRepository sourceRepo;
    @Autowired private TransactionProvenanceRepairService repairService;

    private User user;
    private Portfolio portfolio;
    private FinancialAccount account;

    @BeforeEach
    void setup() {
        user = users.save(User.builder()
            .email("prov-" + System.nanoTime() + "@test.local")
            .password("h").name("T").build());
        portfolio = portfolios.save(Portfolio.builder().user(user).name("Main").build());
        account = accountRepo.save(FinancialAccount.builder()
            .ownerUserId(user.getId())
            .institution("HDFC")
            .accountType(AccountType.MF_FOLIO)
            .accountKey("mf-prov-" + System.nanoTime())
            .build());
    }

    @Test
    @DisplayName("re-links mismatched transaction_sources.raw_record_id by gmailMessageId + amount, backfills legacy_transaction_id, and never changes amounts")
    void relinksMismatchedSourcesAndBackfillsLegacyIdsWithoutChangingAmounts() {
        // Legacy email-sourced transaction A: ₹5,000.00 on 2026-11-12
        AddHoldingRequest buyA = new AddHoldingRequest();
        buyA.setSymbol("PROVFUNDA.MF");
        buyA.setName("Provenance Fund A");
        buyA.setQuantity(new BigDecimal("2.1060"));
        buyA.setPrice(new BigDecimal("2374.1320"));
        buyA.setTransactionDate(LocalDate.of(2026, 11, 12));
        buyA.setCharges(BigDecimal.ZERO);
        buyA.setProvenance(Provenance.builder()
            .sourceEmailId("gmail-msg-A")
            .sourceFingerprint("fp-A")
            .extractionMethod(Provenance.EMAIL_LLM)
            .build());
        Holding hA = portfolioService.addHolding(portfolio.getId(), user.getId(), buyA);
        Transaction txnA = legacyTxns.findByHoldingIdOrderByTransactionDateAscIdAsc(hA.getId()).get(0);

        // Legacy email-sourced transaction B: ₹21,433.60 on 2026-12-09
        AddHoldingRequest buyB = new AddHoldingRequest();
        buyB.setSymbol("PROVFUNDB.MF");
        buyB.setName("Provenance Fund B");
        buyB.setQuantity(new BigDecimal("10.0000"));
        buyB.setPrice(new BigDecimal("2143.3600"));
        buyB.setTransactionDate(LocalDate.of(2026, 12, 9));
        buyB.setCharges(BigDecimal.ZERO);
        buyB.setProvenance(Provenance.builder()
            .sourceEmailId("gmail-msg-B")
            .sourceFingerprint("fp-B")
            .extractionMethod(Provenance.EMAIL_LLM)
            .build());
        Holding hB = portfolioService.addHolding(portfolio.getId(), user.getId(), buyB);
        Transaction txnB = legacyTxns.findByHoldingIdOrderByTransactionDateAscIdAsc(hB.getId()).get(0);

        // Store two EMAIL raw_financial_data records (encrypted via RawDataStore)
        RawFinancialData rawA = rawStore.store(user.getId(), null, null, SourceType.EMAIL, "gmail", ProviderMode.LIVE,
            new RawRecord(RecordKind.TRANSACTION, null, "fp-A",
                "{\"type\":\"MF_SIP\",\"gmailMessageId\":\"gmail-msg-A\",\"tradeDate\":\"2026-11-12\",\"amount\":\"5000.00\"}",
                EmailEventNormalizer.SCHEMA)).row();
        RawFinancialData rawB = rawStore.store(user.getId(), null, null, SourceType.EMAIL, "gmail", ProviderMode.LIVE,
            new RawRecord(RecordKind.TRANSACTION, null, "fp-B",
                "{\"type\":\"TRADE_BUY\",\"gmailMessageId\":\"gmail-msg-B\",\"tradeDate\":\"2026-12-09\",\"amount\":\"21433.60\"}",
                EmailEventNormalizer.SCHEMA)).row();

        // Create canonical transactions with NO legacy_transaction_id AND intentionally SWAPPED/MISLINKED raw_record_ids!
        CanonicalTransaction ctA = canonicalRepo.save(CanonicalTransaction.builder()
            .userId(user.getId()).accountId(account.getId())
            .transactionType(TransactionType.BUY).transactionDate(LocalDate.of(2026, 11, 12))
            .grossAmount(new BigDecimal("5000.00")).netAmount(new BigDecimal("5000.00"))
            .sourceType(SourceType.EMAIL).status(TxnStatus.PENDING_RECONCILIATION)
            .reconciliationStatus(ReconStatus.PENDING)
            .legacyTransactionId(null)
            .build());
        CanonicalTransaction ctB = canonicalRepo.save(CanonicalTransaction.builder()
            .userId(user.getId()).accountId(account.getId())
            .transactionType(TransactionType.BUY).transactionDate(LocalDate.of(2026, 12, 9))
            .grossAmount(new BigDecimal("21433.60")).netAmount(new BigDecimal("21433.60"))
            .sourceType(SourceType.EMAIL).status(TxnStatus.PENDING_RECONCILIATION)
            .reconciliationStatus(ReconStatus.PENDING)
            .legacyTransactionId(null)
            .build());

        // Mislinked: ctA points to rawB (mismatched amount ₹21,433.60 vs ₹5,000.00), ctB points to rawA!
        TransactionSource tsA = sourceRepo.save(TransactionSource.builder()
            .transactionId(ctA.getId()).rawRecordId(rawB.getId())
            .sourceType(SourceType.EMAIL).sourceProvider("gmail")
            .reportedDate(LocalDate.of(2026, 11, 12)).reportedNetAmount(new BigDecimal("5000.00"))
            .build());
        TransactionSource tsB = sourceRepo.save(TransactionSource.builder()
            .transactionId(ctB.getId()).rawRecordId(rawA.getId())
            .sourceType(SourceType.EMAIL).sourceProvider("gmail")
            .reportedDate(LocalDate.of(2026, 12, 9)).reportedNetAmount(new BigDecimal("21433.60"))
            .build());

        TransactionProvenanceRepairService.RepairSummary summary = repairService.repairForUser(user.getId());
        assertThat(summary.sourcesRelinked()).isEqualTo(2);
        assertThat(summary.legacyLinked()).isEqualTo(2);

        // Both transaction_sources rows now point to their true raw_financial_data records!
        assertThat(sourceRepo.findById(tsA.getId()).orElseThrow().getRawRecordId()).isEqualTo(rawA.getId());
        assertThat(sourceRepo.findById(tsB.getId()).orElseThrow().getRawRecordId()).isEqualTo(rawB.getId());

        // Both canonical_transactions rows have legacy_transaction_id linked & amounts untouched!
        CanonicalTransaction afterA = canonicalRepo.findById(ctA.getId()).orElseThrow();
        CanonicalTransaction afterB = canonicalRepo.findById(ctB.getId()).orElseThrow();
        assertThat(afterA.getLegacyTransactionId()).isEqualTo(txnA.getId());
        assertThat(afterA.getNetAmount()).isEqualByComparingTo("5000.00");
        assertThat(afterB.getLegacyTransactionId()).isEqualTo(txnB.getId());
        assertThat(afterB.getNetAmount()).isEqualByComparingTo("21433.60");

        // Legacy transaction amounts completely untouched.
        assertThat(legacyTxns.findById(txnA.getId()).orElseThrow().getPrice()).isEqualByComparingTo("2374.1320");
        assertThat(legacyTxns.findById(txnB.getId()).orElseThrow().getPrice()).isEqualByComparingTo("2143.3600");

        // Second run is strictly idempotent.
        TransactionProvenanceRepairService.RepairSummary second = repairService.repairForUser(user.getId());
        assertThat(second.sourcesRelinked()).isZero();
        assertThat(second.legacyLinked()).isZero();
    }
}
