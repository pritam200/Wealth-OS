package com.marketai.gmail.service;

import com.marketai.ai.audit.entity.AiAuditTrail;
import com.marketai.ai.audit.repository.AiAuditTrailRepository;
import com.marketai.ai.review.entity.EmailReviewItem;
import com.marketai.ai.review.service.EmailReviewService;
import com.marketai.auth.entity.User;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StoredEmailRereaderTest {

    private static final String FROM = "Estatement <estatement@icici.bank.in>";
    private static final String SUBJECT = "ICICI Bank Statement from November 01, 2026 to November 30, 2026 for XXXXXXXX1528";

    private AiAuditTrailRepository audit;
    private EmailFinancialEventRepository events;
    private EmailLLMParserService parser;
    private EmailReviewService reviews;
    private StoredEmailRereader reader;
    private User user;

    @BeforeEach
    void setUp() {
        audit = mock(AiAuditTrailRepository.class);
        events = mock(EmailFinancialEventRepository.class);
        parser = mock(EmailLLMParserService.class);
        reviews = mock(EmailReviewService.class);
        reader = new StoredEmailRereader(audit, events, parser, reviews);
        user = new User();
        user.setId(7L);
    }

    private static AiAuditTrail row(long id, String subjectSuffix, String chunk, String output, int minutesAgo) {
        return AiAuditTrail.builder().id(id).userId(7L).task("EMAIL_LLM_EXTRACT").referenceId("m1")
            .prompt("From: " + FROM + "\nSubject: " + SUBJECT + subjectSuffix + "\n\n" + chunk)
            .rawOutput(output).createdAt(LocalDateTime.now().minusMinutes(minutesAgo)).build();
    }

    private static EmailReviewItem item(int index, String evidence) {
        return EmailReviewItem.builder().id(100L + index).userId(7L).gmailMessageId("m1").itemIndex(index)
            .evidence(evidence).status(com.marketai.ai.review.entity.ReviewStatus.PENDING).build();
    }

    @Test
    @DisplayName("a statement read in parts is rebuilt in order; a part whose model call failed has no answer but keeps its text")
    void partsAreRebuiltAndAFailedPartKeepsItsText() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(3, " (part 2 of 2)", "second half\n24-11-2026 M S JRF HOTEL 20.00 28,808.36", "{\"transactions\":[]}", 1),
            row(2, " (part 1 of 2)", "first half", null, 2)));

        List<StoredEmailRereader.Series> found = reader.candidates(7L, "m1");

        assertThat(found).hasSize(1);
        assertThat(found.get(0).chunks()).containsExactly("first half", "second half\n24-11-2026 M S JRF HOTEL 20.00 28,808.36");
        assertThat(found.get(0).outputs()).hasSize(1);
        assertThat(found.get(0).from()).isEqualTo(FROM);
        assertThat(found.get(0).subject()).isEqualTo(SUBJECT);
    }

    @Test
    @DisplayName("a reading with no stored answer at all is not replayable")
    void noAnswersMeansNothingToReplay() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(2, "", "body", null, 2)));

        assertThat(reader.candidates(7L, "m1")).isEmpty();
    }

    @Test
    @DisplayName("a newer failed read does not hide the older one that has an answer")
    void failureDoesNotHideAnAnswer() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(5, "", "same body", null, 1), row(4, "", "same body", "{\"transactions\":[]}", 30)));

        var found = reader.candidates(7L, "m1");

        assertThat(found).hasSize(1);
        assertThat(found.get(0).outputs().values()).containsExactly("{\"transactions\":[]}");
    }

    @Test
    @DisplayName("two different documents of one email are told apart by the item's own quoted evidence")
    void evidencePicksTheRightDocument() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(2, "", "contract note: BUY 2 ATHER ENERGY LIMITED 1646.80 on 28-10-2026", "{\"transactions\":[]}", 5),
            row(1, "", "Dear customer your statement is ready. Balance Rs 1,000.00 as on 30-11-2026", "{\"transactions\":[]}", 9)));
        var candidates = reader.candidates(7L, "m1");

        var chosen = StoredEmailRereader.choose(candidates, List.of(item(0, "BUY 2  ATHER ENERGY LIMITED 1646.80")), false);
        var none = StoredEmailRereader.choose(candidates, List.of(item(1, "a line no stored text contains at all")), false);

        assertThat(chosen).isNotNull();
        assertThat(chosen.joined()).contains("contract note");
        assertThat(none).isNull();
    }

    @Test
    @DisplayName("an email body's items are replayed through a body-only clear; nothing else of the message is touched")
    void bodyReplayClearsOnlyTheBodysItems() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(2, "", "Rs.250.00 has been debited on 18-11-2026 to CAFE", "{\"transactions\":[]}", 3)));
        when(parser.reprocessStored(anyLong(), any(), anyString(), anyString(), anyString(), anyInt(), any(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.IMPORTED).build());

        var pass = reader.reread(user, List.of(item(0, "Rs.250.00 has been debited on 18-11-2026 to CAFE")), 10, null);

        assertThat(pass.messagesRead()).isEqualTo(1);
        verify(parser).reprocessStored(eq(7L), eq(user), eq(FROM), eq(SUBJECT), eq("m1"), eq(0), any(), any());
        verify(reviews).finishAttachmentReread(eq(7L), eq("m1"), eq(-1), eq(100), eq(true), any());
    }

    @Test
    @DisplayName("an attachment's items are replayed as that attachment, taken from the ledger; unknown to the ledger, they are left alone")
    void attachmentReplayNeedsTheLedgerRecord() {
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m1")).thenReturn(List.of(
            row(2, "", "24-11-2026 M S JRF HOTEL 20.00 28,808.36", "{\"transactions\":[]}", 3)));
        EmailReviewItem att = item(1770000, "24-11-2026 M S JRF HOTEL 20.00 28,808.36");
        when(events.findByUserIdAndGmailMessageIdAndItemIndex(7L, "m1", 1770000)).thenReturn(List.of());

        assertThat(reader.reread(user, List.of(att), 10, null).messagesRead()).isZero();
        verify(parser, never()).reprocessStored(anyLong(), any(), anyString(), anyString(), anyString(), anyInt(), any(), any());

        EmailFinancialEvent ev = new EmailFinancialEvent();
        ev.setAttachmentId("att-1");
        ev.setAttachmentName("stmt.pdf");
        ev.setDocumentHash("h");
        when(events.findByUserIdAndGmailMessageIdAndItemIndex(7L, "m1", 1770000)).thenReturn(List.of(ev));
        when(parser.reprocessStored(anyLong(), any(), anyString(), anyString(), anyString(), anyInt(), any(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.IMPORTED).build());

        assertThat(reader.reread(user, List.of(att), 10, null).messagesRead()).isEqualTo(1);
        verify(parser).reprocessStored(eq(7L), eq(user), eq(FROM), eq(SUBJECT), eq("m1"), eq(1770000), any(), any());
    }

    @Test
    @DisplayName("a message attempted already in this process is skipped")
    void alreadyAttemptedIsSkipped() {
        var pass = reader.reread(user, List.of(item(0, "x")), 10, Set.of("m1"));

        assertThat(pass.messagesRead()).isZero();
        assertThat(pass.attempted()).isEmpty();
    }

    @Test
    @DisplayName("rereadMismatchedStatements clears a glued-count HDFC mismatch from stored chunks without calling the LLM")
    void rereadMismatchedStatementsClearsGluedCountFromStoredChunks() throws Exception {
        var pdfRepo = mock(com.marketai.gmail.repository.PendingPdfRepository.class);
        var field = StoredEmailRereader.class.getDeclaredField("pendingPdfRepo");
        field.setAccessible(true);
        field.set(reader, pdfRepo);

        var counts = com.marketai.gmail.entity.DocumentCounts.builder()
            .extracted(17).imported(17).totalsCheck("MISMATCHED")
            .totalsDetail("The statement's totals don't match the lines read from it (transactions: statement says 211, 17 were read)").build();
        var pdf = com.marketai.gmail.entity.PendingPdf.builder()
            .id(240L).userId(7L).gmailMessageId("m-hdfc").attachmentId("att-240").filename("HDFC_Oct.pdf")
            .contentHash("hash240").counts(counts).build();
        when(pdfRepo.findByUserIdAndCounts_TotalsCheck(7L, "MISMATCHED")).thenReturn(List.of(pdf));
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m-hdfc")).thenReturn(List.of(
            row(2, " (part 2 of 2)", "211\nCredit CountDebit Count", "{\"transactions\":[]}", 2),
            row(1, " (part 1 of 2)", "01/10/2026 UPI-TEST 500.00", "{\"transactions\":[]}", 1)));
        when(parser.reprocessStored(eq(7L), eq(user), eq(FROM), eq(SUBJECT), eq("m-hdfc"), anyInt(), any(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.IMPORTED)
                .totalsCheck("MATCHED").build());

        int cleared = reader.rereadMismatchedStatements(user);

        assertThat(cleared).isEqualTo(1);
        assertThat(pdf.getCounts().getTotalsCheck()).isEqualTo("MATCHED");
        assertThat(pdf.getCounts().getTotalsDetail()).isNull();
        verify(pdfRepo).save(pdf);
        verify(parser, never()).process(anyLong(), any(), anyString(), anyString(), anyString(), anyString(), any(), anyInt(), any());
    }

    @Test
    @DisplayName("rereadMismatchedStatements falls back to chunked re-read of joined stored text when stored answers were truncated")
    void rereadMismatchedStatementsFallsBackToChunkedRereadOnTruncatedStatement() throws Exception {
        var pdfRepo = mock(com.marketai.gmail.repository.PendingPdfRepository.class);
        var field = StoredEmailRereader.class.getDeclaredField("pendingPdfRepo");
        field.setAccessible(true);
        field.set(reader, pdfRepo);

        var counts = com.marketai.gmail.entity.DocumentCounts.builder()
            .extracted(17).imported(17).totalsCheck("MISMATCHED")
            .totalsDetail("debits: statement says ₹95000, lines add up to ₹12000").build();
        var pdf = com.marketai.gmail.entity.PendingPdf.builder()
            .id(241L).userId(7L).gmailMessageId("m-long").attachmentId("att-241").filename("Long_Statement.pdf")
            .contentHash("hash241").counts(counts).build();
        when(pdfRepo.findByUserIdAndCounts_TotalsCheck(7L, "MISMATCHED")).thenReturn(List.of(pdf));
        when(audit.findByUserIdAndReferenceIdOrderByCreatedAtDesc(7L, "m-long")).thenReturn(List.of(
            row(1, "", "01/10/2026 ROW 1 100.00\n02/10/2026 ROW 2 200.00", "{\"transactions\":[]}", 1)));
        when(parser.reprocessStored(eq(7L), eq(user), eq(FROM), eq(SUBJECT), eq("m-long"), anyInt(), any(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.IMPORTED)
                .totalsCheck("MISMATCHED").totalsDetail("still short").build());
        when(parser.process(eq(7L), eq(user), eq(FROM), eq(SUBJECT),
                eq("01/10/2026 ROW 1 100.00\n02/10/2026 ROW 2 200.00"), eq("m-long"), org.mockito.ArgumentMatchers.isNull(), anyInt(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.IMPORTED)
                .totalsCheck("MATCHED").build());

        int cleared = reader.rereadMismatchedStatements(user);

        assertThat(cleared).isEqualTo(1);
        assertThat(pdf.getCounts().getTotalsCheck()).isEqualTo("MATCHED");
        assertThat(pdf.getCounts().getTotalsDetail()).isNull();
        verify(parser).process(eq(7L), eq(user), eq(FROM), eq(SUBJECT), anyString(), eq("m-long"), org.mockito.ArgumentMatchers.isNull(), anyInt(), any());
        verify(pdfRepo).save(pdf);
    }
}
