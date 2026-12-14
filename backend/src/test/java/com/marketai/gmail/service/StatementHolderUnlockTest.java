package com.marketai.gmail.service;

import com.google.api.services.gmail.Gmail;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.entity.SavedPdfPassword;
import com.marketai.gmail.holder.LockedStatementHolderService;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.service.FinancialIdentityService;
import com.marketai.identity.service.PasswordStrategy;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Family members' statements are never tried or imported; saved passwords never cross holders; a stated rule is tried once. */
class StatementHolderUnlockTest {

    private static final Long USER_ID = 2L;

    private PendingPdfRepository pendingPdfRepo;
    private SavedPdfPasswordRepository savedPasswordRepo;
    private PasswordCipher passwordCipher;
    private FinancialIdentityService identity;
    private GmailClientService gmailClient;
    private LockedStatementHolderService holders;
    private PdfImportService service;

    @BeforeEach
    void setUp() throws Exception {
        pendingPdfRepo = mock(PendingPdfRepository.class);
        savedPasswordRepo = mock(SavedPdfPasswordRepository.class);
        GmailTokenRepository tokenRepo = mock(GmailTokenRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        gmailClient = mock(GmailClientService.class);
        passwordCipher = mock(PasswordCipher.class);
        identity = mock(FinancialIdentityService.class);
        holders = mock(LockedStatementHolderService.class);
        EmailLLMParserService parser = mock(EmailLLMParserService.class);
        when(parser.process(any(), any(), any(), any(), any(), any(), any(), anyInt(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.NOT_FINANCIAL).build());
        com.marketai.document.ocr.ScanTranscriber scans = mock(com.marketai.document.ocr.ScanTranscriber.class);
        when(scans.transcribePdf(any())).thenReturn("Statement of account for the period. ".repeat(20));
        service = new PdfImportService(pendingPdfRepo, identity, savedPasswordRepo, tokenRepo, userRepo, gmailClient,
            passwordCipher, parser, scans, null);
        ReflectionTestUtils.setField(service, "holders", holders);

        User user = new User();
        user.setId(USER_ID);
        when(tokenRepo.findByUserId(USER_ID)).thenReturn(Optional.of(GmailToken.builder().user(user).accessToken("a").refreshToken("r").build()));
        when(userRepo.findById(USER_ID)).thenReturn(Optional.of(user));
        when(gmailClient.buildGmailService(anyString(), anyString())).thenReturn(mock(Gmail.class));
        when(gmailClient.downloadAttachment(any(), anyString(), anyString())).thenReturn(encryptedPdf("RIGHTPASS1"));
        when(pendingPdfRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(passwordCipher.encrypt(anyString())).thenAnswer(i -> "enc:" + i.getArgument(0));
    }

    private static byte[] encryptedPdf(String userPassword) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-pw", userPassword, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static PendingPdf familyPdf() {
        return PendingPdf.builder().id(315L).userId(USER_ID).gmailMessageId("m315").attachmentId("a1")
            .filename("L$000000000$17112026.pdf").sender("SBI Mutual Fund <mailers@sbimf.com>").subject("Statement of Account")
            .providerKey("sbimf.com").status(LockedStatementHolderService.FAMILY_HELD).holderRole("FAMILY")
            .holderFirstName("Ravi").holderKey("name:father").passwordRule("PAN_UPPER").passwordRuleAlt("FOLIO_NUMBER").build();
    }

    private static PendingPdf selfPdf(String rule, String holderKey) {
        return PendingPdf.builder().id(404L).userId(USER_ID).gmailMessageId("m404").attachmentId("a1")
            .filename("statement.pdf").sender("SBI Mutual Fund <mailers@sbimf.com>").subject("Statement of Account")
            .providerKey("sbimf.com").status("NEEDS_PASSWORD").holderRole("SELF").holderKey(holderKey).passwordRule(rule).build();
    }

    @Test
    @DisplayName("a family member's statement is never downloaded, tried or imported, and not listed as locked")
    void familyIsNeverTried() throws Exception {
        PendingPdf pdf = familyPdf();

        service.tryAutoUnlock(USER_ID, pdf);

        verify(gmailClient, never()).downloadAttachment(any(), anyString(), anyString());
        verify(identity, never()).derivePassword(any(), any());
        verify(passwordCipher, never()).decrypt(anyString());
        assertThat(pdf.getStatus()).isEqualTo(LockedStatementHolderService.FAMILY_HELD);

        when(pendingPdfRepo.findByIdAndUserId(315L, USER_ID)).thenReturn(Optional.of(pdf));
        assertThatThrownBy(() -> service.unlock(USER_ID, 315L, "ANYTHING")).isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("family member");
        verify(gmailClient, never()).downloadAttachment(any(), anyString(), anyString());

        when(pendingPdfRepo.findByUserIdAndStatusInOrderByCreatedAtDesc(eq(USER_ID), anyList())).thenAnswer(i -> {
            List<String> statuses = i.getArgument(1);
            return statuses.contains(pdf.getStatus()) ? List.of(pdf) : List.of();
        });
        assertThat(service.list(USER_ID)).isEmpty();
        assertThat(service.listFamily(USER_ID)).containsExactly(pdf);
        assertThat(service.bulkAutoUnlock(USER_ID)).isZero();
        verify(gmailClient, never()).downloadAttachment(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("the user's saved password and the father's, for the same sender, are separate rows and never overwrite each other")
    void savedPasswordsAreScopedToTheHolder() {
        SavedPdfPasswordRepository repo = mock(SavedPdfPasswordRepository.class, CALLS_REAL_METHODS);
        SavedPdfPassword legacy = SavedPdfPassword.builder().id(1L).providerKey("sbimf.com").encryptedPassword("enc-own").build();
        SavedPdfPassword father = SavedPdfPassword.builder().id(2L).providerKey("sbimf.com").holderKey("name:father").encryptedPassword("enc-f").build();
        SavedPdfPassword self = SavedPdfPassword.builder().id(3L).providerKey("sbimf.com").holderKey("name:self").encryptedPassword("enc-s").build();
        doReturn(List.of(legacy, father, self)).when(repo).findAllByUserIdAndProviderKeyAndDocumentType(USER_ID, "sbimf.com", null);

        assertThat(repo.findForHolder(USER_ID, "sbimf.com", null, "name:self")).contains(self);
        assertThat(repo.findForHolder(USER_ID, "sbimf.com", null, "name:father")).contains(father);
        assertThat(repo.findForHolder(USER_ID, "sbimf.com", null, null)).contains(legacy);
        assertThat(repo.findByUserIdAndProviderKeyAndDocumentType(USER_ID, "sbimf.com", null)).contains(legacy);

        PendingPdf own = selfPdf("PAN_UPPER", "name:self");
        assertThat(PdfImportService.appliesToHolder(legacy, own)).isTrue();
        assertThat(PdfImportService.appliesToHolder(self, own)).isTrue();
        assertThat(PdfImportService.appliesToHolder(father, own)).isFalse();
    }

    @Test
    @DisplayName("a manual unlock saves under the statement's holder and leaves the other holder's row alone")
    void manualUnlockSavesForTheHolder() {
        PendingPdf own = selfPdf("PAN_UPPER", "name:self");
        SavedPdfPassword father = SavedPdfPassword.builder().id(2L).userId(USER_ID).providerKey("sbimf.com")
            .holderKey("name:father").encryptedPassword("enc-f").build();
        when(pendingPdfRepo.findByIdAndUserId(404L, USER_ID)).thenReturn(Optional.of(own));
        when(savedPasswordRepo.findForHolder(USER_ID, "sbimf.com", null, "name:self")).thenReturn(Optional.empty());

        var result = service.unlock(USER_ID, 404L, "RIGHTPASS1");

        assertThat(result.unlocked).isTrue();
        var saved = org.mockito.ArgumentCaptor.forClass(SavedPdfPassword.class);
        verify(savedPasswordRepo).save(saved.capture());
        assertThat(saved.getValue().getHolderKey()).isEqualTo("name:self");
        assertThat(saved.getValue().getId()).isNull();
        assertThat(saved.getValue().getPasswordHint()).isEqualTo("PAN_UPPER");
        assertThat(father.getEncryptedPassword()).isEqualTo("enc-f");
    }

    @Test
    @DisplayName("the user's own PAN-rule statement is opened with the derived PAN, once; not again until the PAN changes")
    void selfRuleTriedOnce() {
        PendingPdf own = selfPdf("PAN_UPPER", "name:self");
        when(identity.derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE)).thenReturn(Optional.of("WRONGPASS1"));
        when(identity.updatedAt(USER_ID)).thenReturn(Optional.of(LocalDateTime.now().minusDays(5)));
        when(identity.hasPan(USER_ID)).thenReturn(true);

        service.tryAutoUnlock(USER_ID, own);

        assertThat(own.getStatus()).isEqualTo("PASSWORD_FAILED");
        assertThat(own.getRuleAttemptedAt()).isNotNull();
        assertThat(own.getResultSummary()).contains("Your PAN in capital letters").doesNotContain("WRONGPASS1");
        verify(identity, times(1)).derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE);

        service.tryAutoUnlock(USER_ID, own);
        verify(identity, times(1)).derivePassword(USER_ID, PasswordStrategy.PAN_UPPERCASE);
    }

    @Test
    @DisplayName("HDFC first-6-digits with only the last 4 stored: nothing is tried, the hint names the account")
    void accountRuleWithoutFullNumberOnlyHints() {
        PendingPdf hdfc = PendingPdf.builder().id(119L).userId(USER_ID).gmailMessageId("m119").attachmentId("a1")
            .filename("CR0000000000_17112026.pdf").sender("HDFC Bank <corporatenetbanking@hdfcbank.bank.in>")
            .subject("Account statement").providerKey("hdfcbank.bank.in").status("PASSWORD_FAILED").holderRole("SELF")
            .holderKey("acct:9546").holderAccountTail("9546").passwordRule("ACCOUNT_FIRST6").build();
        when(holders.fullNumberEnding(USER_ID, "9546")).thenReturn(Optional.empty());
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of(
            SavedPdfPassword.builder().id(9L).providerKey("hdfcbank.bank.in").passwordHint("PAN_UPPERCASE").encryptedPassword("enc9").build()));

        service.tryAutoUnlock(USER_ID, hdfc);

        verify(passwordCipher, never()).decrypt(anyString());
        assertThat(hdfc.getStatus()).isEqualTo("NEEDS_PASSWORD");
        assertThat(hdfc.getResultSummary()).contains("First 6 digits of your").contains("account number ending 9546");
        assertThat(hdfc.getRuleAttemptedAt()).isNull();
    }
}
