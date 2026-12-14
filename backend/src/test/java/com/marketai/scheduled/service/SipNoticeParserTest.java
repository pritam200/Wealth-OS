package com.marketai.scheduled.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SipNoticeParserTest {

    @Test
    void sbiNotice() {
        var n = SipNoticeParser.parse("We would like to inform you that your SIP instalment of Rs. 4000 in SBI BFS FUND- Reg Plan-Growth "
            + "under Folio 12345678, Frequency Monthly is due on 05-DEC-2026.\nPlease note").orElseThrow();
        assertEquals("SBI BFS FUND- Reg Plan-Growth", n.fundName());
        assertEquals(new BigDecimal("4000"), n.amount());
        assertEquals(LocalDate.of(2026, 12, 5), n.dueDate());
    }

    @Test
    void axisNotice() {
        var n = SipNoticeParser.parse("your SIP of INR 5000 in HDFC Flexi Cap Fund - Regular Plan - IDCW is due on 01-12-2026. Please maintain").orElseThrow();
        assertEquals("HDFC Flexi Cap Fund - Regular Plan - IDCW", n.fundName());
        assertEquals(LocalDate.of(2026, 12, 1), n.dueDate());
    }

    @Test
    void iciciNotice() {
        var n = SipNoticeParser.parse("the SIP amount of Rs.11000\nfor installment dated 04-DEC-2026 under folio\n44403217, Large Cap Fund "
            + "(erstwhile Bluechip Fund) - Direct Plan Growth is due for debit\nfrom your bank").orElseThrow();
        assertEquals(new BigDecimal("11000"), n.amount());
        assertTrue(n.fundName().startsWith("Large Cap Fund"));
    }

    @Test
    void hdfcNotice() {
        var n = SipNoticeParser.parse("Folio Number\n: 123\nInstallment Date\n: 03-DEC-2026\nSIP registered under\n: HDFC Flexi Cap Fund - Direct Plan - Growth Option\n"
            + "Installment Amount (Rs.)\n:5000\nIn case of any").orElseThrow();
        assertEquals("HDFC Flexi Cap Fund - Direct Plan - Growth Option", n.fundName());
        assertEquals(new BigDecimal("5000"), n.amount());
    }

    @Test
    void axisSipRegistrationNamesTheNextDebitDate() {
        var n = SipNoticeParser.parse("23-11-2026\nDear Customer,\nCongratulations on initiating a Systematic Investment Plan (SIP)!\n"
            + "We are pleased to inform you that your purchase details have been sent to the AMC and units will be allotted on the basis of applicable NAV. "
            + "Please note the following details:\nReference no. AB0007638117\nScheme name: HDFC Flexi Cap Fund - Regular Plan - Growth\n"
            + "Amount: INR 5000.0\nNumber of SIPs: Until Cancelled\nFrequency: monthly\nDebit date: 1st of every month\nThis transaction will reflect").orElseThrow();
        assertEquals("HDFC Flexi Cap Fund - Regular Plan - Growth", n.fundName());
        assertEquals(new BigDecimal("5000.0"), n.amount());
        assertEquals(LocalDate.of(2026, 12, 1), n.dueDate());
    }

    @Test
    void iciciSipRequestSubmittedNamesTheNextDebitDate() {
        var n = SipNoticeParser.parse("Dear\nPritam Kumar Singh,\nWe are happy to inform that your SIP request has been successfully submitted through\n"
            + "Website with below details:\nHolder\nPritam Kumar Singh\nFolio Number\n4***7\nTransaction ID\n2506741017\n"
            + "Transaction Date Time\n2026-10-03, 15:21\nTransaction\nDetails\nICICI Prudential Large & Mid Cap Fund - Direct Plan - Growth\n"
            + "SIP Instalment Amount\n₹ 8000.0\nSIP Period\n360\nSIP Date\n2\nSIP Frequency\nMonthly\nSIP Top Up Amount / %\n-").orElseThrow();
        assertEquals("ICICI Prudential Large & Mid Cap Fund - Direct Plan - Growth", n.fundName());
        assertEquals(new BigDecimal("8000.0"), n.amount());
        assertEquals(LocalDate.of(2026, 11, 2), n.dueDate());
    }

    @Test
    void ordinaryMailIsNotANotice() {
        assertTrue(SipNoticeParser.parse("Your SIP of Rs 500 was processed successfully").isEmpty());
    }
}
