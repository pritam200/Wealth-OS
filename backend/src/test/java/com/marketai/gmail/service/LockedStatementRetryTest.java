package com.marketai.gmail.service;

import com.google.api.services.gmail.Gmail;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.entity.GmailToken;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.entity.SavedPdfPassword;
import com.marketai.gmail.repository.GmailTokenRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.service.FinancialIdentityService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Why 28 locked statements all said "Saved password failed": the saved password was never tried
 * for a statement whose kind or sender domain differed from when it was saved, and a changed
 * encryption key made every saved password unreadable without anyone being told.
 */
class LockedStatementRetryTest {

    private static final Long USER_ID = 11L;

    private PendingPdfRepository pendingPdfRepo;
    private SavedPdfPasswordRepository savedPasswordRepo;
    private PasswordCipher passwordCipher;
    private FinancialIdentityService identity;
    private GmailClientService gmailClient;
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
        EmailLLMParserService parser = mock(EmailLLMParserService.class);
        when(parser.process(any(), any(), any(), any(), any(), any(), any(), anyInt(), any()))
            .thenReturn(EmailLLMParserService.Result.builder().outcome(EmailLLMParserService.Outcome.NOT_FINANCIAL).build());

        com.marketai.document.ocr.ScanTranscriber scans = mock(com.marketai.document.ocr.ScanTranscriber.class);
        when(scans.transcribePdf(any())).thenReturn("Statement of account for the period. ".repeat(20));
        service = new PdfImportService(pendingPdfRepo, identity, savedPasswordRepo, tokenRepo, userRepo, gmailClient,
            passwordCipher, parser, scans, null);

        User user = new User();
        user.setId(USER_ID);
        when(tokenRepo.findByUserId(USER_ID)).thenReturn(Optional.of(GmailToken.builder().user(user).accessToken("a").refreshToken("r").build()));
        when(userRepo.findById(USER_ID)).thenReturn(Optional.of(user));
        when(gmailClient.buildGmailService(anyString(), anyString())).thenReturn(mock(Gmail.class));
        when(gmailClient.downloadAttachment(any(), anyString(), anyString())).thenReturn(encryptedPdf("secret1"));
        when(pendingPdfRepo.save(any())).thenAnswer(i -> i.getArgument(0));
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

    private PendingPdf lockedPdf(String provider) {
        return PendingPdf.builder().id(1L).userId(USER_ID).gmailMessageId("m1").attachmentId("a1").filename("s.pdf")
            .sender("alerts@" + provider).subject("Statement").providerKey(provider).status("NEEDS_PASSWORD").build();
    }

    private SavedPdfPassword saved(long id, String provider) {
        return SavedPdfPassword.builder().id(id).userId(USER_ID).providerKey(provider).encryptedPassword("enc" + id).build();
    }

    @Test
    @DisplayName("a password saved for the same bank's older domain is now tried on a statement from its new domain")
    void sameInstitutionPasswordIsTried() {
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of(saved(1, "hdfcbank.net")));
        when(passwordCipher.decrypt("enc1")).thenReturn("secret1");
        PendingPdf pdf = lockedPdf("hdfcbank.bank.in");

        service.tryAutoUnlock(USER_ID, pdf);

        verify(passwordCipher).decrypt("enc1");
        assertThat(pdf.getStatus()).isNotEqualTo("PASSWORD_FAILED");
    }

    @Test
    @DisplayName("when nothing saved can be decrypted the statement says so, with its own code, instead of 'wrong password'")
    void unreadableSavedPasswordsAreReportedAsAKeyProblem() {
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of(saved(1, "hdfcbank.net"), saved(2, "hdfcbank.bank.in")));
        when(passwordCipher.decrypt(anyString())).thenThrow(new IllegalStateException("Password decryption failed — the encryption key may have changed"));
        when(passwordCipher.isEphemeral()).thenReturn(false);
        PendingPdf pdf = lockedPdf("hdfcbank.bank.in");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isEqualTo("PASSWORD_FAILED");
        assertThat(pdf.getResultSummary()).startsWith("Saved passwords and PAN/date of birth cannot be read");
        assertThat(pdf.getFailureCode()).isEqualTo("ENCRYPTION_KEY_CHANGED");
        verify(savedPasswordRepo, never()).delete(any());
        verify(savedPasswordRepo, never()).deleteAll(anyIterable());
    }

    @Test
    void aTemporaryKeyIsNamedAsSuch() {
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of(saved(1, "hdfcbank.bank.in")));
        when(passwordCipher.decrypt(anyString())).thenThrow(new IllegalStateException("bad key"));
        when(passwordCipher.isEphemeral()).thenReturn(true);
        PendingPdf pdf = lockedPdf("hdfcbank.bank.in");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getFailureCode()).isEqualTo("ENCRYPTION_KEY_TEMPORARY");
    }

    @Test
    @DisplayName("a password that opens nothing is reported as a wrong password")
    void aReadablePasswordThatDoesNotOpenItIsAWrongPassword() {
        when(savedPasswordRepo.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(USER_ID)).thenReturn(List.of(saved(1, "hdfcbank.bank.in")));
        when(passwordCipher.decrypt("enc1")).thenReturn("not-the-password");
        when(identity.hasDob(USER_ID)).thenReturn(true);
        PendingPdf pdf = lockedPdf("hdfcbank.bank.in");

        service.tryAutoUnlock(USER_ID, pdf);

        assertThat(pdf.getStatus()).isEqualTo("PASSWORD_FAILED");
        assertThat(pdf.getFailureCode()).isEqualTo("WRONG_PASSWORD");
    }

    @Test
    @DisplayName("retrying failed statements keeps saved passwords — it only makes them eligible again")
    void resetFailedPasswordsKeepsSavedPasswords() {
        PendingPdf failed = lockedPdf("hdfcbank.bank.in");
        failed.setStatus("PASSWORD_FAILED");
        when(pendingPdfRepo.findByUserIdAndStatusOrderByCreatedAtDesc(USER_ID, "PASSWORD_FAILED")).thenReturn(List.of(failed));

        service.resetFailedPasswords(USER_ID);

        assertThat(failed.getStatus()).isEqualTo("NEEDS_PASSWORD");
        verify(savedPasswordRepo, never()).delete(any());
        verify(savedPasswordRepo, never()).deleteAll();
        verify(savedPasswordRepo, never()).deleteAll(anyIterable());
    }
}
