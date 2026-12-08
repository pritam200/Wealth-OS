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
    void ordinaryMailIsNotANotice() {
        assertTrue(SipNoticeParser.parse("Your SIP of Rs 500 was processed successfully").isEmpty());
    }
}
