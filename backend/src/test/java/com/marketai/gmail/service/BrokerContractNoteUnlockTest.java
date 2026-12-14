package com.marketai.gmail.service;

import com.google.api.services.gmail.Gmail;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.parser.ContractNoteParsers;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.service.BrokerPdfPasswordCandidates;
import com.marketai.identity.service.FinancialIdentityService;
import com.marketai.identity.service.IssuerPasswordRules;
import com.marketai.identity.service.PasswordStrategy;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An m.Stock contract note is an encrypted PDF whose email says to open it with the PAN in
 * uppercase. The fake "TESTPAN123" stands in for the PAN; no real identifier appears here.
 */
class BrokerContractNoteUnlockTest {

    private static final Long USER_ID = 11L;
    private static final String FAKE_PAN = "TESTPAN123";
    private static final String NOTE_TEXT = "Contract Note Trade Date 13-10-2026 BUY 5 EXAMPLE LIMITED fake fixture line";

    private PendingPdfRepository pendingPdfRepo;
    private SavedPdfPasswordRepository savedPasswordRepo;
    private FinancialIdentityService identity;
    private GmailClientService gmailClient;
    private EmailLLMParserService parser;
    private PdfImportService service;

    @BeforeEach
    void setUp() throws Exception {
        pendingPdfRepo = mock(PendingPdfRepository.class);
        savedPasswordRepo = mock(SavedPdfPasswordRepository.class);
        GmailTokenRepository tokenRepo = mock(GmailTokenRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        gmailClient = mock(GmailClientService.class);
        PasswordCipher cipher = mock(PasswordCipher.class);
        identity = mock(FinancialIdentityService.class);
        parser = mock(EmailLLMParserService.class);
        when(parser.process(any(), any(), any(), any(), any(), any(), any(), anyInt(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.NOT_FINANCIAL).build());
        service = new PdfImportService(pendingPdfRepo, identity, savedPasswordRepo, tokenRepo, userRepo, gmailClient,
            cipher, parser, mock(com.marketai.document.ocr.ScanTranscriber.class), null);

        User user = new User();
        user.setId(USER_ID);
        when(tokenRepo.findByUserId(USER_ID)).thenReturn(Optional.of(GmailToken.builder().user(user).accessToken("a").refreshToken("r").build()));
        when(userRepo.findById(USER_ID)).thenReturn(Optional.of(user));
        when(gmailClient.buildGmailService(anyString(), anyString())).thenReturn(mock(Gmail.class));
        when(pendingPdfRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of());
    }

    private static byte[] encryptedPdf(String userPassword) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                cs.newLineAtOffset(40, 700);
                cs.showText(NOTE_TEXT);
                cs.endText();
            }
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-" + userPassword, userPassword, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private void attach(byte[] pdfBytes) throws Exception {
        when(gmailClient.downloadAttachment(any(), anyString(), anyString())).thenReturn(pdfBytes);
    }

    private static PendingPdf pending(String provider, String subject, String documentType) {
        return PendingPdf.builder().id(1L).userId(USER_ID).gmailMessageId("m1").attachmentId("a1").filename("note.pdf")
            .sender("\"m.Stock\" <info@" + provider + ">").subject(subject).providerKey(provider)
            .documentType(documentType).status("NEEDS_PASSWORD").build();
    }

    private static final String CONTRACT_SUBJECT = "Contract Note as on Oct 13 2026 Ref No.:(3986423) of MA0000000";

    @Test
    @DisplayName("the fixture is really encrypted: it opens with the user password only")
    void fixtureIsEncrypted() throws Exception {
        byte[] locked = encryptedPdf(FAKE_PAN);
        assertThatThrownBy(() -> Loader.loadPDF(locked, "")).isInstanceOf(InvalidPasswordException.class);
        assertThatThrownBy(() -> Loader.loadPDF(locked, "WRONG")).isInstanceOf(InvalidPasswordException.class);
        try (PDDocument d = Loader.loadPDF(locked, FAKE_PAN)) {
            assertThat(d.getNumberOfPages()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("a Mirae/m.Stock contract note opens with the stored PAN and is read by the contract-note reader")
    void panUnlocksTheContractNote() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isNotIn("NEEDS_PASSWORD", "PASSWORD_FAILED", "FAILED");
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(parser).process(eq(USER_ID), any(), eq(pdf.getSender()), eq(CONTRACT_SUBJECT), text.capture(),
            eq("m1"), any(), anyInt(), any());
        assertThat(text.getValue()).contains("EXAMPLE LIMITED");
        verify(identity).recordSuccessfulUse(USER_ID);
    }

    @Test
    @DisplayName("the PAN is the first candidate even when the email classifier named another format")
    void panIsFirstEvenWithAnotherHint() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.DOB_DDMMYYYY)).thenReturn(Optional.of("01011990"));
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, null);
        pdf.setPasswordHint(PasswordStrategy.DOB_DDMMYYYY.name());

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isNotIn("NEEDS_PASSWORD", "PASSWORD_FAILED");
        assertThat(pdf.getResultSummary()).contains(PasswordStrategy.PAN_UPPERCASE.describe());
    }

    @Test
    @DisplayName("a wrong PAN does not open it and the note stays PASSWORD_FAILED")
    void wrongCandidateDoesNotUnlock() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of("WRONGPAN99"));
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isEqualTo("PASSWORD_FAILED");
        verify(parser, never()).process(any(), any(), any(), any(), any(), any(), any(), anyInt(), any());
    }

    @Test
    @DisplayName("without a stored PAN the note says the PAN is not saved yet, and nothing is guessed")
    void missingPanIsReportedNotGuessed() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(any(), any())).thenReturn(Optional.empty());
        when(identity.hasPan(USER_ID)).thenReturn(false);
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isEqualTo("PASSWORD_FAILED");
        assertThat(pdf.getResultSummary()).contains("PAN, which is not saved yet");
    }

    @Test
    @DisplayName("a bank statement is never tried with the PAN candidate")
    void bankStatementsDoNotGetThePanCandidate() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));

        PendingPdf bank = pending("hdfcbank.bank.in", "Your HDFC Bank Account Statement", "BANK_STATEMENT");
        service.tryAutoUnlock(USER_ID, bank);

        assertThat(bank.getStatus()).isEqualTo("PASSWORD_FAILED");
        verify(identity, never()).derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE);
    }

    @Test
    @DisplayName("the same broker's non-contract-note documents are not tried with the PAN candidate either")
    void brokerStatementsDoNotGetThePanCandidate() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));

        PendingPdf stmt = pending("mstock.com", "Retention Statement as on Oct 16 2026", "BROKER_STATEMENT");
        service.tryAutoUnlock(USER_ID, stmt);

        verify(identity, never()).derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE);
    }

    @Test
    void candidateRule() {
        assertThat(BrokerPdfPasswordCandidates.forContractNote("mstock.com", CONTRACT_SUBJECT, null))
            .containsExactly(PasswordStrategy.PAN_UPPERCASE);
        assertThat(BrokerPdfPasswordCandidates.forContractNote("alerts.mstock.com", "Statement", "CONTRACT_NOTE"))
            .containsExactly(PasswordStrategy.PAN_UPPERCASE);
        assertThat(BrokerPdfPasswordCandidates.forContractNote("miraeassetcm.com", CONTRACT_SUBJECT, null))
            .containsExactly(PasswordStrategy.PAN_UPPERCASE);
        assertThat(BrokerPdfPasswordCandidates.forContractNote("mail.miraeasset.com", "Statement", "CONTRACT_NOTE"))
            .containsExactly(PasswordStrategy.PAN_UPPERCASE);
        assertThat(IssuerPasswordRules.forDocument("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE"))
            .containsExactly(PasswordStrategy.PAN_UPPERCASE);
        assertThat(IssuerPasswordRules.forDocument("hdfcbank.net", "Credit Card Statement", "CARD_STATEMENT"))
            .containsExactly(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM);
        assertThat(BrokerPdfPasswordCandidates.forContractNote("mstock.com", "Retention Statement", "BROKER_STATEMENT")).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote("miraeassetcm.com", "Retention Statement", "BROKER_STATEMENT")).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote("hdfcbank.net", "Credit Card Statement", "CARD_STATEMENT")).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote("notmstock.com", CONTRACT_SUBJECT, null)).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote("notmiraeasset.com", CONTRACT_SUBJECT, null)).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote("upstox.com", CONTRACT_SUBJECT, null)).isEmpty();
        assertThat(BrokerPdfPasswordCandidates.forContractNote(null, CONTRACT_SUBJECT, null)).isEmpty();
    }

    @Test
    @DisplayName("an encrypted Mirae contract note unlocked with the PAN parses through the fixed contract-note parser")
    void unlockedContractNoteParsesWithFixedContractNoteParser() throws Exception {
        String noteLine = "1100001234 10:15:02 90001234 10:15:02 NSE - M BSE LIMITED BUY 5 3200.0000 0.0000 3200.0000 0.0000 -16000.0000";
        byte[] locked;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9);
                cs.newLineAtOffset(30, 720);
                cs.showText("Trade Date: 13-10-2026");
                cs.newLineAtOffset(0, -16);
                cs.showText(noteLine);
                cs.newLineAtOffset(0, -16);
                cs.showText("INE118H01025 BSE LIMITED 5 3200.0000");
                cs.endText();
            }
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-" + FAKE_PAN, FAKE_PAN, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            locked = out.toByteArray();
        }
        attach(locked);
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE");

        service.tryAutoUnlock(USER_ID, pdf);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(parser).process(eq(USER_ID), any(), eq(pdf.getSender()), eq(CONTRACT_SUBJECT), text.capture(),
            eq("m1"), any(), anyInt(), any());
        var parsed = ContractNoteParsers.parse("mstock.com", CONTRACT_SUBJECT, text.getValue());
        assertThat(parsed).isPresent();
        assertThat(parsed.get().parser()).isEqualTo("mstock-contract-note");
        assertThat(parsed.get().json()).contains("BSE LIMITED").contains("\"quantity\":5").contains("INE118H01025");
    }

    @Test
    @DisplayName("bulk retry unlocks older Mirae contract notes before newer ones and retries held short-sale review items")
    void bulkRetryUnlocksOldestFirstAndRetriesHeldItems() throws Exception {
        byte[] locked = encryptedPdf(FAKE_PAN);
        attach(locked);
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of(FAKE_PAN));
        when(parser.process(any(), any(), any(), any(), any(), any(), any(), anyInt(), any()))
            .thenReturn(EmailLLMParserService.Result.builder()
                .outcome(EmailLLMParserService.Outcome.IMPORTED).extracted(1).imported(1).summaries(List.of("ok")).build());

        ReviewReevaluationService reeval = mock(ReviewReevaluationService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "reviewReevaluation", reeval);

        PendingPdf novSale = PendingPdf.builder().id(2L).userId(USER_ID).gmailMessageId("m-nov").attachmentId("a2")
            .filename("nov.pdf").sender("\"m.Stock\" <info@mstock.com>")
            .subject("Contract Note as on Nov 05 2026 Ref No.:(4420246)").providerKey("mstock.com")
            .documentType("CONTRACT_NOTE").status("PASSWORD_FAILED").passwordHint("PAN_UPPERCASE")
            .createdAt(java.time.LocalDateTime.of(2026, 11, 5, 18, 0)).build();
        PendingPdf octBuy = PendingPdf.builder().id(1L).userId(USER_ID).gmailMessageId("m-oct").attachmentId("a1")
            .filename("oct.pdf").sender("\"m.Stock\" <info@mstock.com>")
            .subject("Contract Note as on Oct 13 2026 Ref No.:(3986423)").providerKey("mstock.com")
            .documentType("CONTRACT_NOTE").status("PASSWORD_FAILED").passwordHint("PAN_UPPERCASE")
            .createdAt(java.time.LocalDateTime.of(2026, 10, 13, 18, 0)).build();

        // Repository returns newest-first; bulkAutoUnlock must unlock oldest-first.
        when(pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(eq(USER_ID), anyList()))
            .thenAnswer(inv -> {
                List<String> statuses = inv.getArgument(1);
                if (statuses.contains("PASSWORD_FAILED") && !statuses.contains("IMPORTED")) return List.of(novSale, octBuy);
                return List.of();
            });
        when(pendingPdfRepo.findById(1L)).thenReturn(Optional.of(octBuy));
        when(pendingPdfRepo.findById(2L)).thenReturn(Optional.of(novSale));

        int unlocked = service.bulkAutoUnlock(USER_ID);

        assertThat(unlocked).isEqualTo(2);
        var order = org.mockito.Mockito.inOrder(parser, reeval);
        order.verify(parser).process(eq(USER_ID), any(), any(), eq(octBuy.getSubject()), any(), eq("m-oct"), any(), anyInt(), any());
        order.verify(parser).process(eq(USER_ID), any(), any(), eq(novSale.getSubject()), any(), eq("m-nov"), any(), anyInt(), any());
        order.verify(reeval).retryHeld(any(User.class));
    }

    @Test
    @DisplayName("an unreadable stored PAN on a Mirae contract note without a hint reports ENCRYPTION_KEY_CHANGED")
    void unreadablePanWithoutHintReportsKeyProblem() throws Exception {
        attach(encryptedPdf(FAKE_PAN));
        when(identity.derivePassword(any(), any())).thenReturn(Optional.empty());
        when(identity.hasUnreadableValue(USER_ID)).thenReturn(true);
        PendingPdf pdf = pending("mstock.com", CONTRACT_SUBJECT, "CONTRACT_NOTE");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isEqualTo("PASSWORD_FAILED");
        assertThat(pdf.getFailureCode()).isEqualTo("ENCRYPTION_KEY_CHANGED");
    }
}
