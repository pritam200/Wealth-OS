package com.marketai.gmail.parser;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentDatesAndSecurityNamesTest {

    @Test
    void dividendPaymentDateIsReadFromTheNotice() {
        assertThat(DocumentDates.dividendDate("Dividend of Rs 5 per share. Date of payment: 19-Nov-2026."))
            .contains(LocalDate.of(2026, 11, 19));
        assertThat(DocumentDates.dividendDate("The dividend will be paid on 19/11/2026 to members whose names appear."))
            .contains(LocalDate.of(2026, 11, 19));
        assertThat(DocumentDates.dividendDate("Record Date: 12 November 2026. Payment date: 19 November 2026"))
            .contains(LocalDate.of(2026, 11, 19));
    }

    @Test
    void recordDateIsUsedWhenNoPaymentDateIsStated() {
        assertThat(DocumentDates.dividendDate("Record date: 12-11-2026")).contains(LocalDate.of(2026, 11, 12));
        assertThat(DocumentDates.dividendDate("Nothing dated here")).isEmpty();
    }

    @Test
    void textThatStatesADividendPayment() {
        assertThat(DocumentDates.statesDividendPayment("The dividend has been credited to your bank account")).isTrue();
        assertThat(DocumentDates.statesDividendPayment("Intimation of dividend payment for FY27")).isTrue();
        assertThat(DocumentDates.statesDividendPayment("Your SIP was processed")).isFalse();
    }

    @Test
    void abbreviatedAndListedNamesAgree() {
        assertThat(SecurityNames.canonical("POWER FIN CORP LTD.")).isEqualTo("POWER FINANCE");
        assertThat(SecurityNames.canonical("Power Finance Corporation Limited")).isEqualTo("POWER FINANCE");
        assertThat(SecurityNames.canonical("Larsen & Toubro Ltd")).isEqualTo("LARSEN & TOUBRO");
        assertThat(SecurityNames.canonical("HERO MOTOCORP LIMITE")).isEqualTo("HERO MOTOCORP");
        assertThat(SecurityNames.canonical("Tata Consultancy Services Limited")).isEqualTo("TATA CONSULTANCY SERVICES");
    }

    @Test
    void differentCompaniesStayDifferent() {
        assertThat(SecurityNames.canonical("HERO MOTORS LIMITED")).isNotEqualTo(SecurityNames.canonical("Hero MotoCorp Limited"));
        assertThat(SecurityNames.squashed("Power Grid Corporation")).isNotEqualTo(SecurityNames.squashed("Power Finance Corporation"));
    }
}
