package com.marketai.identity.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.entity.FinancialIdentity;
import com.marketai.identity.repository.FinancialIdentityRepository;
import com.marketai.statement.service.DefaultPdfPasswordSource;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IssuerPasswordRulesTest {

    private static final Long USER = 7L;
    private static final LocalDate FAKE_DOB = LocalDate.of(1975, 12, 5);
    private static final String FAKE_NAME = "Ravi Shankar";
    private static final String EXPECTED = "RAVI0512";

    private FinancialIdentityService identity;
    private PasswordCipher cipher;
    private FinancialIdentityRepository repo;
    private UserRepository users;

    @BeforeEach
    void setUp() {
        cipher = new PasswordCipher();
        ReflectionTestUtils.setField(cipher, "configuredKeyB64",
            java.util.Base64.getEncoder().encodeToString(new byte[32]));
        ReflectionTestUtils.invokeMethod(cipher, "init");
        repo = mock(FinancialIdentityRepository.class);
        users = mock(UserRepository.class);
        identity = new FinancialIdentityService(repo, cipher);
        ReflectionTestUtils.setField(identity, "userRepo", users);
        when(users.findById(USER)).thenReturn(Optional.of(User.builder().id(USER).name(FAKE_NAME).build()));
    }

    private void storeDob(LocalDate dob) {
        FinancialIdentity fi = FinancialIdentity.builder().userId(USER)
            .encryptedDob(cipher.encrypt(dob.toString())).build();
        when(repo.findByUserId(USER)).thenReturn(Optional.of(fi));
    }

    @Test
    void hdfcDomainsGetTheNameFirstFourPlusDdmmRule() {
        for (String d : List.of("hdfcbank.net", "hdfcbank.bank.in", "emailstatements.hdfcbank.net", "hdfcbank.com")) {
            assertThat(IssuerPasswordRules.forDomain(d)).as(d)
                .containsExactly(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM);
        }
    }

    @Test
    void otherIssuersAndUnknownDomainsGetNoIssuerRule() {
        assertThat(IssuerPasswordRules.forDomain("zerodha.com")).isEmpty();
        assertThat(IssuerPasswordRules.forDomain("example.org")).isEmpty();
        assertThat(IssuerPasswordRules.forDomain(null)).isEmpty();
        assertThat(IssuerPasswordRules.forDomain(" ")).isEmpty();
    }

    @Test
    void ruleDerivesFirstFourLettersOfNameInCapitalsPlusDdmm() {
        storeDob(FAKE_DOB);
        assertThat(identity.derivePassword(USER, PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM)).contains(EXPECTED);
    }

    @Test
    void nameShorterThanFourLettersOrWithPunctuationIsHandledWithoutGuessing() {
        assertThat(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM.derive(null, FAKE_DOB, "Al")).isNull();
        assertThat(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM.derive(null, FAKE_DOB, "Mr. Ravi")).isEqualTo("MRRA0512");
        assertThat(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM.derive(null, FAKE_DOB, null)).isNull();
    }

    @Test
    void noCandidateWithoutStoredDob() {
        when(repo.findByUserId(USER)).thenReturn(Optional.empty());
        assertThat(identity.derivePassword(USER, PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM)).isEmpty();
    }

    @Test
    void noCandidateWithoutName() {
        storeDob(FAKE_DOB);
        when(users.findById(USER)).thenReturn(Optional.of(User.builder().id(USER).name(" ").build()));
        assertThat(identity.derivePassword(USER, PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM)).isEmpty();
    }

    @Test
    void lockedPdfOpensWithTheDerivedCandidateFromTheStatementPasswordSource() throws Exception {
        storeDob(FAKE_DOB);
        SavedPdfPasswordRepository saved = mock(SavedPdfPasswordRepository.class);
        when(saved.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(any())).thenReturn(List.of());
        DefaultPdfPasswordSource source = new DefaultPdfPasswordSource(saved, cipher, identity);

        byte[] locked = lockedPdf(EXPECTED);
        assertThatThrownBy(() -> Loader.loadPDF(locked, "")).isInstanceOf(InvalidPasswordException.class);

        List<String> candidates = source.candidates(USER, null, "HDFC Bank <emailstatements@hdfcbank.net>");
        assertThat(candidates).contains(EXPECTED);

        boolean opened = false;
        for (String c : candidates) {
            try (PDDocument d = Loader.loadPDF(locked, c)) {
                opened = d.getNumberOfPages() == 1;
                break;
            } catch (InvalidPasswordException wrong) { /* next */ }
        }
        assertThat(opened).isTrue();
    }

    @Test
    void otherSendersDoNotGetTheNameRule() {
        storeDob(FAKE_DOB);
        SavedPdfPasswordRepository saved = mock(SavedPdfPasswordRepository.class);
        when(saved.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(any())).thenReturn(List.of());
        DefaultPdfPasswordSource source = new DefaultPdfPasswordSource(saved, cipher, identity);
        assertThat(source.candidates(USER, null, "alerts@zerodha.com")).doesNotContain(EXPECTED);
    }

    private static byte[] lockedPdf(String userPassword) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner-" + userPassword, userPassword, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(out);
            return out.toByteArray();
        }
    }
}
