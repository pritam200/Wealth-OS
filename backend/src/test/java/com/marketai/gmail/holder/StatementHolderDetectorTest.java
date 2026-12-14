package com.marketai.gmail.holder;

import com.marketai.gmail.entity.PendingPdf;
import com.marketai.identity.service.EmailPasswordRuleParser;
import com.marketai.identity.service.StatementPasswordRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whose a locked statement is, from what its email and file name already show. Fixtures follow the nine
 * real locked statements with every identifier masked and every name replaced.
 */
class StatementHolderDetectorTest {

    private static final long USER = 2L;
    /** The user (Arjun), whose own folio ends 953; Ravi and Meera are family. */
    private static final StatementHolderDetector.Profile PROFILE = new StatementHolderDetector.Profile(
        "Arjun Kumar Rao", mask -> Optional.of(mask.startsWith("AB")), Set.of("0953", "9546"), Set.of("1111"),
        Map.of("alerts@axis.bank.in", "father account"));

    private static StatementHolderDetector.Detection detect(String sender, String subject, String filename, String body) {
        return StatementHolderDetector.detect(new StatementHolderDetector.Input(sender, subject, filename, body), PROFILE);
    }

    @Test
    @DisplayName("CAMS mailback 'Dear Investor': the masked PAN in the file name that is not the user's makes it family")
    void mailbackByPanMask() {
        var d = detect("CAMS <donotreply@camsonline.com>", "Consolidated Account Statement - CAMS Mailback Request",
            "MQXXXXXX7N_01012026-17112026_CP000000000.pdf", "Dear Investor,\nPlease use the password set by you at request time.");
        assertThat(d.role()).isEqualTo(HolderRole.FAMILY);
        assertThat(d.panMask()).isEqualTo("MQXXXXXX7N");
    }

    @Test
    @DisplayName("the second CAMS mailback file names nobody: unknown on its own")
    void mailbackWithoutEvidence() {
        var d = detect("CAMS <donotreply@camsonline.com>", "Consolidated Portfolio Statement - CAMS Mailback Request",
            "Consolidated_PortFolio_PF000000001.pdf", "Dear Investor,\nPlease use the password set by you.");
        assertThat(d.role()).isEqualTo(HolderRole.UNKNOWN);
        assertThat(StatementHolderDetector.holderKey(USER, d, StatementPasswordRule.MAILBACK_CUSTOM)).isNull();
    }

    @Test
    @DisplayName("SBI MF statement addressed to the father, folio …720: family, with his first name")
    void sbiFamilyFolio() {
        var d = detect("SBI Mutual Fund <mailers@sbimf.com>", "Statement of Account", "L$000000000$17112026.pdf",
            "Dear Ravi Kumar Rao,\nPlease find your statement for Folio No: XXXXX720.");
        assertThat(d.role()).isEqualTo(HolderRole.FAMILY);
        assertThat(d.firstName()).isEqualTo("Ravi");
        assertThat(d.accountTail()).isEqualTo("720");
    }

    @Test
    @DisplayName("SBI MF statement addressed to the user, folio …953: self")
    void sbiOwnFolio() {
        var d = detect("SBI Mutual Fund <mailers@sbimf.com>", "Statement of Account", "L$000000001$17112026.pdf",
            "Dear Arjun Kumar Rao,\nPlease find your statement for Folio No: XXXXX953.");
        assertThat(d.role()).isEqualTo(HolderRole.SELF);
        assertThat(d.firstName()).isNull();
    }

    @Test
    @DisplayName("HDFC 'Dear Sir/ Madam' with the user's full name in the subject: self, account …9546")
    void hdfcBySubjectName() {
        var d = detect("HDFC Bank <corporatenetbanking@hdfcbank.bank.in>",
            "Account Statement for A/c no ending withXXXX9546 TO ARJUN KUMAR RAO", "CR0000000000_17112026.pdf",
            "Dear Sir/ Madam,\nThe password is the first 6 digits of your account number.");
        assertThat(d.role()).isEqualTo(HolderRole.SELF);
        assertThat(d.accountTail()).isEqualTo("9546");
        assertThat(StatementHolderDetector.holderKey(USER, d, StatementPasswordRule.ACCOUNT_FIRST6)).isEqualTo("acct:9546");
    }

    @Test
    @DisplayName("Axis monthly statements to 'MRS MEERA RAO' (three files): family, titled name reduced to the first name")
    void axisMother() {
        for (String month : new String[]{"September", "October", "November"}) {
            var d = detect("Axis Bank <statements@axis.bank.in>", "Your Axis Bank statement for " + month + " 2026",
                "XXXXXXXX2222_" + month + ".pdf", "Dear MRS MEERA RAO,\nYour statement is attached.");
            assertThat(d.role()).isEqualTo(HolderRole.FAMILY);
            assertThat(d.firstName()).isEqualTo("Meera");
        }
    }

    @Test
    @DisplayName("Axis …1111 FY statements to the father (two files): family, and his excluded account agrees")
    void axisFatherAccount() {
        var d = detect("Axis Bank <statements@axis.bank.in>", "Statement of account FY 2025-26", "XXXXXXXX1111_FY2526.pdf",
            "Dear RAVI KUMAR RAO,\nYour statement is attached.");
        assertThat(d.role()).isEqualTo(HolderRole.FAMILY);
        assertThat(d.firstName()).isEqualTo("Ravi");
        assertThat(d.evidence()).anyMatch(e -> e.contains("excluded as someone else's"));
    }

    @Test
    @DisplayName("'Thank you for opting for…' is not read as a name")
    void thanksIsNotAName() {
        assertThat(StatementHolderDetector.addressee("Thank you for opting for e-statements.")).isNull();
        assertThat(StatementHolderDetector.addressee("Thank you Ravi Kumar Rao for your redemption request")).isEqualTo("RAVI KUMAR RAO");
    }

    @Test
    @DisplayName("the user's …953 statement and the father's …720 statement get different holder keys")
    void holderKeysDoNotCollide() {
        var self = detect("SBI Mutual Fund <mailers@sbimf.com>", "Statement of Account", "L$1$x.pdf",
            "Dear Arjun Kumar Rao,\nFolio No: XXXXX953. Your PAN in UPPER CASE is the password.");
        var family = detect("SBI Mutual Fund <mailers@sbimf.com>", "Statement of Account", "L$2$x.pdf",
            "Dear Ravi Kumar Rao,\nFolio No: XXXXX720. Your PAN in UPPER CASE is the password.");
        String a = StatementHolderDetector.holderKey(USER, self, StatementPasswordRule.PAN_UPPER);
        String b = StatementHolderDetector.holderKey(USER, family, StatementPasswordRule.PAN_UPPER);
        assertThat(a).isNotNull().startsWith("name:");
        assertThat(b).isNotNull().startsWith("name:");
        assertThat(a).isNotEqualTo(b);
        assertThat(a).doesNotContain("ARJUN").doesNotContain("953");
    }

    @Test
    @DisplayName("annotating a family member's locked statement moves it out of the locked list, with the rule its email states")
    void annotateMovesFamilyOut() {
        LockedStatementHolderService svc = new LockedStatementHolderService(null, null, null, null, null, null, null);
        PendingPdf pdf = PendingPdf.builder().id(315L).userId(USER).sender("SBI Mutual Fund <mailers@sbimf.com>")
            .subject("Statement of Account").filename("L$000000000$17112026.pdf").providerKey("sbimf.com")
            .status("PASSWORD_FAILED").build();
        String body = "Dear Ravi Kumar Rao,\nFolio No: XXXXX720. The password is your PAN in UPPER CASE. "
            + "If PAN is not registered in the folio, please open with your folio no.";

        svc.annotate(USER, pdf, body, PROFILE);

        assertThat(pdf.getStatus()).isEqualTo(LockedStatementHolderService.FAMILY_HELD);
        assertThat(pdf.getHolderRole()).isEqualTo("FAMILY");
        assertThat(pdf.getHolderFirstName()).isEqualTo("Ravi");
        assertThat(pdf.getPasswordRule()).isEqualTo("PAN_UPPER");
        assertThat(pdf.getPasswordRuleAlt()).isEqualTo("FOLIO_NUMBER");
        assertThat(pdf.getPasswordRuleHint()).contains("Ravi's PAN in capital letters").contains("folio number ending 720");
        assertThat(EmailPasswordRuleParser.parse(body)).isPresent();
    }

    @Test
    @DisplayName("a mailback file that names nobody takes the holder of the file the same request sent minutes before")
    void mailbackSessionInheritance() {
        var repo = org.mockito.Mockito.mock(com.marketai.gmail.repository.PendingPdfRepository.class);
        LockedStatementHolderService svc = new LockedStatementHolderService(repo, null, null, null, null, null, null);
        java.time.LocalDateTime t = java.time.LocalDateTime.of(2026, 11, 17, 14, 21, 27);
        PendingPdf known = PendingPdf.builder().id(91L).gmailMessageId("m91").sender("CAMS <donotreply@camsonline.com>")
            .createdAt(t).holderRole("FAMILY").holderKey("pan:abc").passwordRule("MAILBACK_CUSTOM").status("FAMILY_HELD").build();
        PendingPdf unknown = PendingPdf.builder().id(92L).gmailMessageId("m92").sender("CAMS <donotreply@camsonline.com>")
            .createdAt(t.plusSeconds(23)).holderRole("UNKNOWN").passwordRule("MAILBACK_CUSTOM").status("PASSWORD_FAILED").build();
        org.mockito.Mockito.when(repo.findByUserIdAndSenderAndCreatedAtBetween(org.mockito.ArgumentMatchers.eq(USER),
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(java.util.List.of(known, unknown));

        assertThat(svc.inheritFromMailbackSession(USER, unknown)).isTrue();
        assertThat(unknown.getHolderRole()).isEqualTo("FAMILY");
        assertThat(unknown.getHolderKey()).isEqualTo("pan:abc");
        assertThat(unknown.getStatus()).isEqualTo(LockedStatementHolderService.FAMILY_HELD);
    }
}
