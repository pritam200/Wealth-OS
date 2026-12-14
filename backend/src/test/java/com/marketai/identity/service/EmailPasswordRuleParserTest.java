package com.marketai.identity.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The password rule a statement email states, read from its body; fixtures are masked. */
class EmailPasswordRuleParserTest {

    private static EmailPasswordRuleParser.Parsed parse(String body) {
        return EmailPasswordRuleParser.parse(body).orElse(null);
    }

    @Test
    void panUpper() {
        var p = parse("Dear Investor, the password to open the statement is your PAN in UPPER CASE (e.g. ABCDE1234F).");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.PAN_UPPER);
        assertThat(p.alternate()).isNull();
    }

    @Test
    @DisplayName("SBI MF: PAN in upper case, or the folio number when no PAN is registered")
    void panUpperOrFolio() {
        var p = parse("The statement is protected. Password is your PAN in capital letters. "
            + "If PAN is not registered in the folio, please open with your folio no. XXXXX720");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.PAN_UPPER);
        assertThat(p.alternate()).isEqualTo(StatementPasswordRule.FOLIO_NUMBER);
    }

    @Test
    @DisplayName("Axis: first 4 letters of the name + date of birth, or + the 9-digit Customer ID")
    void name4DdmmOrCustomerId() {
        var p = parse("To open, use the first four letters of your name in CAPITALS followed by your date of birth in DDMM "
            + "format, or the first four letters of your name followed by your 9-digit Customer ID.");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.NAME4_DDMM);
        assertThat(p.alternate()).isEqualTo(StatementPasswordRule.NAME4_CUSTOMERID9);
    }

    @Test
    @DisplayName("Axis FY: first 4 letters of the name + Customer ID")
    void name4CustomerId() {
        var p = parse("Password: first 4 letters of your name (in capitals) followed by your Customer ID (9 digits). Eg: RAVI000000000");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.NAME4_CUSTOMERID9);
        assertThat(p.alternate()).isNull();
    }

    @Test
    void name4Ddmm() {
        var p = parse("The password is the first 4 letters of your name in upper case and your date of birth (DDMM).");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.NAME4_DDMM);
    }

    @Test
    @DisplayName("HDFC: first 6 digits of the account number")
    void accountFirst6() {
        var p = parse("Dear Sir/ Madam, to open the attachment enter the first 6 digit of your account no.");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.ACCOUNT_FIRST6);
    }

    @Test
    @DisplayName("CAMS mailback: the password set by the requester")
    void mailbackCustom() {
        var p = parse("Dear Investor, the attachment is protected with the password set by you while placing the mailback request.");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.MAILBACK_CUSTOM);
    }

    @Test
    void folioNumber() {
        var p = parse("This statement is protected; the password is your folio number.");
        assertThat(p.rule()).isEqualTo(StatementPasswordRule.FOLIO_NUMBER);
    }

    @Test
    @DisplayName("a lower-case name rule is not mistaken for the upper-case one; nothing stated gives nothing")
    void otherFormatsAreLeftAlone() {
        assertThat(parse("Password: first 4 letters of your name in lower case followed by your date of birth.")).isNull();
        assertThat(parse("Please find your statement attached.")).isNull();
        assertThat(parse(null)).isNull();
    }

    @Test
    @DisplayName("hints are worded for the holder")
    void hints() {
        assertThat(PasswordRuleHints.describe(StatementPasswordRule.ACCOUNT_FIRST6, null, true, null, "HDFC Bank", "9546"))
            .isEqualTo("First 6 digits of your HDFC Bank account number ending 9546");
        assertThat(PasswordRuleHints.describe(StatementPasswordRule.PAN_UPPER, StatementPasswordRule.FOLIO_NUMBER, false, "Ravi", null, "720"))
            .isEqualTo("Ravi's PAN in capital letters (Ravi's folio number ending 720 if no PAN is registered on the folio)");
        assertThat(PasswordRuleHints.describe(StatementPasswordRule.MAILBACK_CUSTOM, null, true, null, "CAMS", null))
            .isEqualTo("The password you set when requesting this CAMS mailback statement");
    }

    @Test
    @DisplayName("issuer fallback is used only when the body states nothing")
    void issuerFallback() {
        assertThat(IssuerPasswordRules.fallbackRule("CAMS <donotreply@camsonline.com>", "CAMS Mailback Request"))
            .isEqualTo(StatementPasswordRule.MAILBACK_CUSTOM);
        assertThat(IssuerPasswordRules.fallbackRule("HDFC Bank <corporatenetbanking@hdfcbank.bank.in>", "Account statement"))
            .isEqualTo(StatementPasswordRule.ACCOUNT_FIRST6);
    }
}
