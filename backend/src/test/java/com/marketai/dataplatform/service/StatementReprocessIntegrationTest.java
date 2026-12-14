package com.marketai.dataplatform.service;

import com.marketai.cas.CasImportService;
import com.marketai.statement.domain.ProcessingStatus;
import com.marketai.statement.domain.StatementType;
import com.marketai.statement.repo.StatementArrivalRepository;
import com.marketai.statement.repo.StatementRepository;
import com.marketai.statement.service.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real ingestion pipeline behind the statement reader: reading a stored file again must book
 * nothing twice, and must not create another statement or arrival.
 */
@Import({StatementProcessor.class, StatementRecorder.class, StatementStore.class, StatementIntake.class,
    StatementLinkService.class, StatementQueryService.class, StatementUploadService.class, DocumentReader.class,
    CasImportService.class})
class StatementReprocessIntegrationTest extends DataPlatformTestSupport {

    private static final String CSV = "Date,Type,Scheme,ISIN,Units,NAV,Amount,Reference\n"
        + "2026-01-10,BUY,Fund A," + ISIN_A + ",10,10,100,R1\n"
        + "2026-01-11,BUY,Fund A," + ISIN_A + ",10,10,100,R2\n"
        + "2026-01-12,BUY,Fund A," + ISIN_A + ",10,10,100,R3\n";

    @MockitoBean PdfPasswordSource passwords;

    @Autowired StatementUploadService uploads;
    @Autowired StatementProcessor processor;
    @Autowired StatementRepository statements;
    @Autowired StatementArrivalRepository arrivals;
    @Autowired StatementStore store;
    @Autowired com.marketai.statement.repo.StatementTransactionLinkRepository links;
    @Autowired com.marketai.statement.repo.StatementFailedRowRepository failed;
    @Autowired com.marketai.statement.repo.StatementFileRepository fileRepo;
    @Autowired com.marketai.statement.repo.StatementFileDataRepository fileData;

    @org.junit.jupiter.api.BeforeEach
    void cleanStatements() {
        links.deleteAllInBatch(); failed.deleteAllInBatch(); arrivals.deleteAllInBatch();
        statements.deleteAllInBatch(); fileData.deleteAllInBatch(); fileRepo.deleteAllInBatch();
    }

    @Test @DisplayName("reprocessing a stored file is idempotent: no new ledger rows, no new statement, no new arrival")
    void reprocessIsIdempotent() {
        var up = uploads.upload(USER, CSV.getBytes(), "mf.csv", StatementType.MF_CAS, "HDFC Mutual Fund", null, null);
        Long id = up.statement().statement().id();
        assertThat(up.processing().imported()).isEqualTo(3);
        assertThat(up.processing().processingStatus()).isNotNull();
        long ledger = txns.count();
        assertThat(ledger).isGreaterThanOrEqualTo(3);

        var again = processor.process(USER, id, null, null);
        var thrice = processor.process(USER, id, null, null);

        assertThat(again.imported()).isZero();
        assertThat(again.duplicates()).isEqualTo(3);
        assertThat(thrice.imported()).isZero();
        assertThat(thrice.extracted()).isEqualTo(again.extracted());
        assertThat(txns.count()).isEqualTo(ledger);
        assertThat(statements.findByUserIdOrderByImportedAtDesc(USER)).hasSize(1);
        assertThat(arrivals.findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(id, USER)).hasSize(1);
        var st = statements.findByIdAndUserId(id, USER).orElseThrow();
        assertThat(st.getProcessingStatus()).isIn(ProcessingStatus.PROCESSED, ProcessingStatus.PARTIAL);
        assertThat(st.getReprocessCount()).isGreaterThanOrEqualTo(3);
        assertThat(store.read(USER, st.getFileId()).orElseThrow().bytes()).isEqualTo(CSV.getBytes());
    }

    @Test @DisplayName("uploading the same file again records another arrival against the same statement and imports nothing new")
    void uploadingTwiceIsADuplicate() {
        var first = uploads.upload(USER, CSV.getBytes(), "mf.csv", StatementType.MF_CAS, "HDFC Mutual Fund", null, null);
        long ledger = txns.count();
        var second = uploads.upload(USER, CSV.getBytes(), "mf-again.csv", StatementType.MF_CAS, "HDFC Mutual Fund", null, null);

        assertThat(second.exactDuplicate()).isTrue();
        assertThat(second.newStatement()).isFalse();
        assertThat(second.statement().statement().id()).isEqualTo(first.statement().statement().id());
        assertThat(second.statement().arrivals()).hasSize(2);
        assertThat(txns.count()).isEqualTo(ledger);
        assertThat(statements.findByUserIdOrderByImportedAtDesc(USER)).hasSize(1);
    }

    @Test @DisplayName("another user cannot reprocess someone else's statement")
    void reprocessIsOwnerOnly() {
        var up = uploads.upload(USER, CSV.getBytes(), "mf.csv", StatementType.MF_CAS, "HDFC Mutual Fund", null, null);
        assertThatThrownBy(() -> processor.process(777L, up.statement().statement().id(), null, null))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }
}
