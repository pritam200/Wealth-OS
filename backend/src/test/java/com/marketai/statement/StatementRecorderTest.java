package com.marketai.statement;

import com.marketai.statement.domain.*;
import com.marketai.statement.repo.*;
import com.marketai.statement.service.*;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The recorder commits in its own transaction, so these tests run without a surrounding one and use a
 * fresh user id each, which keeps them independent without cleaning tables.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({StatementRecorder.class, StatementStore.class, DocumentReader.class, StatementQueryService.class, StatementLinkService.class})
class StatementRecorderTest {

    private static final AtomicLong USERS = new AtomicLong(9_000);

    @Autowired StatementRecorder recorder;
    @Autowired StatementStore store;
    @Autowired StatementQueryService query;
    @Autowired StatementRepository statements;
    @Autowired StatementArrivalRepository arrivals;
    @Autowired StatementFileRepository files;

    private static Long newUser() { return USERS.incrementAndGet(); }

    private static byte[] csv(String body) { return ("Date,Narration,Amount\n" + body + "\n").getBytes(); }

    @Test @DisplayName("the same file twice is stored once; the second arrival is kept as provenance, not dropped")
    void identicalFileIsStoredOnce() {
        Long u = newUser();
        byte[] bytes = csv("2026-01-05,SALARY,50000");
        var first = recorder.record(StatementRecorder.Request.upload(u, bytes, "jan.csv"));
        var second = recorder.record(StatementRecorder.Request.upload(u, bytes, "jan-copy.csv"));

        assertThat(first.newStatement()).isTrue();
        assertThat(second.newStatement()).isFalse();
        assertThat(second.exactDuplicate()).isTrue();
        assertThat(second.statement().getId()).isEqualTo(first.statement().getId());
        assertThat(files.findAll().stream().filter(f -> f.getUserId().equals(u))).hasSize(1);
        assertThat(statements.findByUserIdOrderByImportedAtDesc(u)).hasSize(1);
        assertThat(arrivals.findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(first.statement().getId(), u))
            .extracting(StatementArrival::getOriginalFilename).containsExactly("jan.csv", "jan-copy.csv");
    }

    @Test @DisplayName("the original is stored byte for byte and keyed by its SHA-256")
    void originalIsExact() {
        Long u = newUser();
        byte[] bytes = new byte[]{0, 1, 2, (byte) 0xFF, 10, 13, 10, 'x'};
        var rec = recorder.record(StatementRecorder.Request.upload(u, bytes, "raw.csv"));
        var stored = store.read(u, rec.statement().getFileId()).orElseThrow();
        assertThat(stored.bytes()).isEqualTo(bytes);
        assertThat(stored.file().getSha256()).isEqualTo(StatementHasher.sha256(bytes));
    }

    @Test @DisplayName("a Gmail attachment seen again adds nothing; the same file from another email adds an arrival")
    void gmailArrivalsAreIdempotentPerMessage() {
        Long u = newUser();
        byte[] bytes = csv("2026-02-05,RENT,20000");
        var a = recorder.record(StatementRecorder.Request.gmail(u, bytes, "s.csv", "msg-1", "a@bank.com", "Statement", Instant.now()));
        var again = recorder.record(StatementRecorder.Request.gmail(u, bytes, "s.csv", "msg-1", "a@bank.com", "Statement", Instant.now()));
        var other = recorder.record(StatementRecorder.Request.gmail(u, bytes, "s.csv", "msg-2", "a@bank.com", "Statement again", Instant.now()));

        assertThat(again.newArrival()).isFalse();
        assertThat(other.newArrival()).isTrue();
        assertThat(other.statement().getId()).isEqualTo(a.statement().getId());
        var list = arrivals.findByStatementIdAndUserIdOrderByImportedAtAscIdAsc(a.statement().getId(), u);
        assertThat(list).hasSize(2);
        assertThat(list).extracting(StatementArrival::getGmailMessageId).containsExactly("msg-1", "msg-2");
        assertThat(list).extracting(StatementArrival::getSourceKind).containsOnly(StatementSourceKind.GMAIL);
    }

    @Test @DisplayName("two users who hold the same bytes each get their own statement and file")
    void usersAreIsolated() {
        Long a = newUser(), b = newUser();
        byte[] bytes = csv("2026-03-01,FEE,10");
        var ra = recorder.record(StatementRecorder.Request.upload(a, bytes, "x.csv"));
        var rb = recorder.record(StatementRecorder.Request.upload(b, bytes, "x.csv"));
        assertThat(ra.statement().getId()).isNotEqualTo(rb.statement().getId());
        assertThat(ra.statement().getFileId()).isNotEqualTo(rb.statement().getFileId());
        assertThat(rb.newStatement()).isTrue();
    }

    @Test @DisplayName("ownership: another user can neither see, open nor download a statement")
    void ownershipIsEnforcedOnEveryRead() {
        Long owner = newUser(), intruder = newUser();
        var rec = recorder.record(StatementRecorder.Request.upload(owner, csv("2026-04-01,X,1"), "mine.csv"));
        Long id = rec.statement().getId();

        assertThat(query.detail(owner, id).statement().id()).isEqualTo(id);
        assertThatThrownBy(() -> query.detail(intruder, id)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> query.original(intruder, id)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> query.failedRows(intruder, id)).isInstanceOf(ResponseStatusException.class);
        assertThat(store.read(intruder, rec.statement().getFileId())).isEmpty();
        assertThat(query.list(intruder, new StatementQueryService.Filter(null, null, null, null, null, null, null, null, null), 0, 20).items())
            .isEmpty();
    }

    @Test @DisplayName("a password-protected PDF is stored as received and marked locked, never discarded")
    void lockedPdfIsKeptAsReceived() throws Exception {
        Long u = newUser();
        byte[] locked = lockedPdf("HDFC Bank credit card statement", "secret");
        var rec = recorder.record(StatementRecorder.Request.upload(u, locked, "locked.pdf"));
        assertThat(rec.statement().getProcessingStatus()).isEqualTo(ProcessingStatus.LOCKED);
        assertThat(rec.statement().isPasswordProtected()).isTrue();
        assertThat(store.read(u, rec.statement().getFileId()).orElseThrow().bytes()).isEqualTo(locked);
        assertThat(rec.statement().getFileFormat()).isEqualTo(StatementFormat.PDF);
    }

    @Test @DisplayName("probable duplicate: a different file for the same bank, account and overlapping period is shown, not hidden")
    void probableDuplicateIsFlaggedNotDropped() {
        Long u = newUser();
        var first = recorder.record(StatementRecorder.Request.upload(u, csv("2026-05-01,A,1"), "may-1.csv")
            .withHints(StatementType.BANK, "HDFC Bank", "1234").withText("Statement period 01/05/2026 to 31/05/2026"));
        var second = recorder.record(StatementRecorder.Request.upload(u, csv("2026-05-01,A,1\n2026-05-02,B,2"), "may-2.csv")
            .withHints(StatementType.BANK, "HDFC Bank", "1234").withText("Statement period 15/05/2026 to 14/06/2026"));
        var other = recorder.record(StatementRecorder.Request.upload(u, csv("2026-08-01,A,1"), "aug.csv")
            .withHints(StatementType.BANK, "HDFC Bank", "1234").withText("Statement period 01/08/2026 to 31/08/2026"));

        assertThat(first.statement().getProbableDuplicateOfId()).isNull();
        assertThat(second.newStatement()).isTrue();
        assertThat(second.statement().getProbableDuplicateOfId()).isEqualTo(first.statement().getId());
        assertThat(other.statement().getProbableDuplicateOfId()).isNull();
        assertThat(statements.findByUserIdOrderByImportedAtDesc(u)).hasSize(3);
    }

    @Test @DisplayName("an empty file is refused rather than stored")
    void emptyFileRefused() {
        Long u = newUser();
        assertThatThrownBy(() -> recorder.record(StatementRecorder.Request.upload(u, new byte[0], "e.csv")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(recorder.recordQuietly(StatementRecorder.Request.upload(u, new byte[0], "e.csv"))).isEmpty();
    }

    private static byte[] lockedPdf(String text, String password) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-" + password, password, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
