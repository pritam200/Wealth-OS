package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.service.ChargeClassifier.Origin;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ChargeClassifierTest {

    private static ChargeClassifier.Match match(String text, Origin origin) {
        return ChargeClassifier.classify(text, origin, false).orElse(null);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', value = {
        "MIN BAL CHGS 03/2026|MIN_BALANCE_PENALTY",
        "NON MAINT OF MIN AVG BAL|MIN_BALANCE_PENALTY",
        "SMS CHRG 01JAN-31MAR|SMS_ALERT_CHARGE",
        "SMS ALERT CHARGES|SMS_ALERT_CHARGE",
        "DCARD FEE 4521|DEBIT_CARD_ANNUAL_FEE",
        "DEBIT CARD ANNUAL FEE|DEBIT_CARD_ANNUAL_FEE",
        "ATM WDL CHG 2ND TXN|ATM_WITHDRAWAL_CHARGE",
        "EXCESS ATM TXN CHARGES|ATM_WITHDRAWAL_CHARGE",
        "NEFT CHG|FUND_TRANSFER_CHARGE",
        "IMPS CHARGES|FUND_TRANSFER_CHARGE",
        "RTGS CHRG|FUND_TRANSFER_CHARGE",
        "ECS RTN CHGS|NACH_ECS_RETURN",
        "NACH RETURN CHARGES|NACH_ECS_RETURN",
        "CHQ RTN CHG|CHEQUE_RETURN",
        "INWARD CHEQUE RETURN CHARGES|CHEQUE_RETURN",
        "FCY MARKUP FEE|FOREIGN_CURRENCY_MARKUP",
        "FOREIGN CURRENCY TRANSACTION FEE|FOREIGN_CURRENCY_MARKUP",
        "LATE PAYMENT FEE|LATE_PAYMENT_FEE",
        "LATE FEE|LATE_PAYMENT_FEE",
        "FINANCE CHARGES|INTEREST_CHARGES",
        "INTEREST ON OUTSTANDING BALANCE|INTEREST_CHARGES",
        "DEMAT AMC|DEMAT_AMC",
        "DP AMC CHARGES|DEMAT_AMC",
        "ACCOUNT MAINTENANCE CHARGES|ACCOUNT_MAINTENANCE",
        "A/C MAINT CHG|ACCOUNT_MAINTENANCE",
        "PROCESSING FEE|PROCESSING_FEE",
        "PREPAYMENT CHARGES|LOAN_CHARGE",
        "FORECLOSURE CHARGES|LOAN_CHARGE",
        "UPI MDR CHARGES|UPI_CHARGE",
        "CASH ADVANCE FEE|CASH_WITHDRAWAL_FEE",
        "SERVICE CHARGES|OTHER_BANK_DEDUCTION",
        "STT 1.20 SEBI TURNOVER FEE|BROKERAGE_STATUTORY"
    })
    @DisplayName("bank wording is classified to its category with the rule that matched")
    void classifiesBankWording(String narration, ChargeCategory expected) {
        var m = match(narration, Origin.BANK_ROW);
        assertThat(m).as(narration).isNotNull();
        assertThat(m.category()).isEqualTo(expected);
        assertThat(m.ruleId()).isNotBlank();
        assertThat(m.evidence()).isNotBlank();
        assertThat(m.possible()).as("strong wording is not a mere possibility").isFalse();
    }

    @Test @DisplayName("a card annual fee needs card context: with it, it counts; without it, it is only a possible charge")
    void annualFeeNeedsCardContext() {
        var withCard = match("HDFC CREDIT CARD ANNUAL FEE", Origin.EXPENSE);
        assertThat(withCard.category()).isEqualTo(ChargeCategory.CREDIT_CARD_ANNUAL_FEE);
        assertThat(withCard.possible()).isFalse();

        var line = match("ANNUAL FEE", Origin.CARD_LINE);
        assertThat(line.category()).isEqualTo(ChargeCategory.CREDIT_CARD_ANNUAL_FEE);
        assertThat(line.possible()).isFalse();

        var bare = match("ANNUAL FEE", Origin.EXPENSE);
        assertThat(bare.possible()).isTrue();
    }

    @Test @DisplayName("GST lines are recognised so they can be paired with their charge")
    void recognisesGstLines() {
        assertThat(match("IGST-SMS CHRG", Origin.BANK_ROW).gstLine()).isTrue();
        assertThat(match("CGST", Origin.BANK_ROW).gstLine()).isTrue();
        assertThat(match("GST ON CHARGES", Origin.CARD_LINE).gstLine()).isTrue();
        assertThat(match("SMS CHRG", Origin.BANK_ROW).gstLine()).isFalse();
    }

    @ParameterizedTest(name = "not a charge: {0}")
    @ValueSource(strings = {
        "SWIGGY ORDER 8291", "AMAZON PAY INDIA", "BIG BAZAAR GROCERIES", "NETFLIX SUBSCRIPTION 649",
        "UPI-RAMESH KUMAR-PAYMENT", "ELECTRICITY BILL BESCOM", "ZOMATO ORDER", "INDIAN OIL FUEL",
        "SCHOOL ANNUAL FEE 2026", "ABC SCHOOL TUITION FEE", "COLLEGE EXAM FEE", "SOCIETY MAINTENANCE CHARGES",
        "HOTEL TAJ SERVICE CHARGE", "RESTAURANT SERVICE CHARGE", "COURIER DELIVERY CHARGES", "PARKING CHARGES MALL",
        "GYM MEMBERSHIP FEE", "CLUB ANNUAL FEE", "HOSPITAL CONSULTATION FEE", "RENT FOR FLAT",
        "HDFC AMC SIP 5000", "SBI MUTUAL FUND AMC INSTALMENT", "SALARY CREDIT", "EMI 4521 PERSONAL LOAN",
        "NEFT-ABC CORP-INVOICE 4421", "CREDIT CARD BILL PAYMENT", "SWIGGY CONVENIENCE FEE", "UBER TRIP"
    })
    @DisplayName("ordinary spending is never classified as a bank charge")
    void normalSpendIsNotACharge(String narration) {
        for (Origin origin : Origin.values()) {
            assertThat(ChargeClassifier.classify(narration, origin, false)).as(narration + " as " + origin).isEmpty();
        }
    }

    @Test @DisplayName("a generic 'fee' or 'charges' alone is only a possible charge for the user to confirm, never counted outright")
    void genericWordsAreOnlyPossible() {
        var m = match("CHRG ADJ 4411", Origin.CARD_LINE);
        assertThat(m).isNotNull();
        assertThat(m.possible()).isTrue();
        var fee = match("LOUNGE FEE", Origin.CARD_LINE);
        assertThat(fee).isNotNull();
        assertThat(fee.possible()).isTrue();
        // An expense needs the bank-style abbreviation; the plain word "fee" in a purchase is ignored.
        assertThat(ChargeClassifier.classify("Camp registration fee", Origin.EXPENSE, false)).isEmpty();
        assertThat(ChargeClassifier.classify("Library fee", Origin.EXPENSE, false)).isEmpty();
    }

    @Test @DisplayName("an expense the mail reader already filed as a bank charge still counts when its wording is unfamiliar")
    void bankChargeHintCounts() {
        var m = ChargeClassifier.classify("Debit adj 20.00", Origin.EXPENSE, true).orElseThrow();
        assertThat(m.category()).isEqualTo(ChargeCategory.OTHER_BANK_DEDUCTION);
        assertThat(m.possible()).isFalse();
        assertThat(ChargeClassifier.classify("Debit adj 20.00", Origin.EXPENSE, false)).isEmpty();
    }

    @Test @DisplayName("bare AMC is read as a demat fee only in a bank row with no mutual fund wording")
    void bareAmcIsGuarded() {
        assertThat(match("AMC", Origin.BANK_ROW).possible()).isTrue();
        assertThat(ChargeClassifier.classify("AMC", Origin.EXPENSE, false)).isEmpty();
        assertThat(ChargeClassifier.classify("HDFC AMC MUTUAL FUND", Origin.BANK_ROW, false)).isEmpty();
    }

    @Test @DisplayName("the pattern key ignores digits and reference numbers so one decision covers a recurring charge")
    void patternKeyIsStable() {
        assertThat(ChargeClassifier.patternKey("SMS CHRG 0824 REF 99812"))
            .isEqualTo(ChargeClassifier.patternKey("SMS CHRG 0925 REF 11222"));
        assertThat(ChargeClassifier.patternKey("SMS CHRG")).isNotEqualTo(ChargeClassifier.patternKey("ATM WDL CHG"));
        assertThat(ChargeClassifier.patternKey("   ")).isEmpty();
    }
}
