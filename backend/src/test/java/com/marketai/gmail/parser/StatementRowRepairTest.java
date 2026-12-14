package com.marketai.gmail.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Built from a real ICICI savings statement (names and handles cut): rows wrap, the figures close each row. */
class StatementRowRepairTest {

    private static final String STATEMENT = """
        DATE MODE PARTICULARS DEPOSITS WITHDRAWALS BALANCE
        01-11-2026  B/F  85,373.76
        23-11-2026
        Indian Railways
        UPI/Indian Rai/XX15ER@sbi/Payment fr/State
        Bank/712227321281/IBL9ae5591fe40e476e8f3b0a9afaef668
        d
        10.00 28,828.36
        24-11-2026
        M S JRF HOTEL
        UPI/M S JRF HO/XXypay@icici/Payment fr/ICICI
        Bank/••••2820/IBL5ad9fb2c7ab7474a91cd3b443cccc85
        b
        20.00 28,808.36
        24-11-2026
        MEDI PHARMA
        UPI/MEDI PHARM/XX2008@okbizax/Payment fr/AXIS
        BANK/••••8972/IBL90b82f56b722433fbf8f9326b8f1a06
        9
        77.00 28,731.36
        """;

    private static ObjectNode txn(String amount, String type, String evidence) throws Exception {
        return (ObjectNode) new ObjectMapper().readTree("{\"amount_inr\":" + amount + ",\"transaction_type\":\"" + type
            + "\",\"evidence\":" + new ObjectMapper().writeValueAsString(evidence) + "}");
    }

    private static final String ROW_922 = "24-11-2026\nM S JRF HOTEL\nUPI/M S JRF HO/XXypay@icici/Payment fr/ICICI\n"
        + "Bank/••••2820/IBL5ad9fb2c7ab7474a91cd3b443cccc85\nb\n20.00 28,808.36";

    @Test
    @DisplayName("the neighbouring row's amount is replaced by the row's own, and the balance gives the direction")
    void takesTheRowsOwnFigures() throws Exception {
        ObjectNode t = txn("2800.0", "CREDIT", ROW_922);

        assertThat(StatementRowRepair.repair(t, ROW_922, STATEMENT)).isTrue();
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(t.get("transaction_type").asText()).isEqualTo("DEBIT");
    }

    @Test
    @DisplayName("the next row, which the model also gave its neighbour's amount, is repaired the same way")
    void nextRowToo() throws Exception {
        String row923 = "24-11-2026\nMEDI PHARMA\nUPI/MEDI PHARM/XX2008@okbizax/Payment fr/AXIS\n"
            + "BANK/••••8972/IBL90b82f56b722433fbf8f9326b8f1a06\n9\n77.00 28,731.36";
        ObjectNode t = txn("20.0", "CREDIT", row923);

        assertThat(StatementRowRepair.repair(t, row923, STATEMENT)).isTrue();
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("77.00"));
        assertThat(t.get("transaction_type").asText()).isEqualTo("DEBIT");
    }

    @Test
    @DisplayName("a row whose balances do not agree with its figures is left exactly as it was")
    void unprovableRowsAreNotChanged() throws Exception {
        ObjectNode t = txn("2800.0", "CREDIT", ROW_922);
        String disagreeing = STATEMENT.replace("28,808.36", "28,000.00");
        String evidence = ROW_922.replace("28,808.36", "28,000.00");

        assertThat(StatementRowRepair.repair(t, evidence, disagreeing)).isFalse();
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("2800.0"));
    }

    @Test
    @DisplayName("the direction is the way the running balance moved")
    void directionFromTheBalance() throws Exception {
        String text = "01-11-2026  B/F  1,000.00\n02-11-2026\nSHOP\nUPI/SHOP/x\n40.00 960.00\n03-11-2026\nREFUND\nUPI/REF/y\n25.00 985.00\n";
        ObjectNode debit = txn("9999", "CREDIT", "02-11-2026\nSHOP\nUPI/SHOP/x\n40.00 960.00");
        ObjectNode credit = txn("9999", "DEBIT", "03-11-2026\nREFUND\nUPI/REF/y\n25.00 985.00");

        assertThat(StatementRowRepair.repair(debit, "02-11-2026\nSHOP\nUPI/SHOP/x\n40.00 960.00", text)).isTrue();
        assertThat(debit.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(StatementRowRepair.repair(credit, "03-11-2026\nREFUND\nUPI/REF/y\n25.00 985.00", text)).isTrue();
        assertThat(credit.get("transaction_type").asText()).isEqualTo("CREDIT");
        assertThat(credit.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("25.00"));
    }

    @Test
    @DisplayName("a chunk-split row whose model-quoted date came from the next row is repaired from the joined statement")
    void splitChunkRowRepairsDateAndEvidence() throws Exception {
        String joined = """
            23-11-2026
            Indian Railways
            UPI/Indian Rai/XX15ER@sbi/Payment fr/State
            10.00 31,628.36
            23-11-2026
            HOTEL ALPHA
            UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI
            Bank/000000001727/IBL0e8ee1695
            78
            2,800.00 28,828.36
            24-11-2026
            HOTEL ALPHA
            UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI
            20.00 28,808.36
            """;
        String badQuote = "24-11-2026 HOTEL ALPHA UPI/HOTEL ALPH/XXpay@icici/Payment fr/ICICI Bank/000000001727/IBL0e8ee1695 78 2,800.00 28,828.36";
        ObjectNode t = txn("2800.0", "DEBIT", badQuote);
        t.put("transaction_date", "2026-11-24");

        assertThat(StatementRowRepair.repairSplitRow(t, badQuote, joined)).isTrue();
        assertThat(t.get("transaction_date").asText()).isEqualTo("2026-11-23");
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("2800.00"));
        assertThat(t.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(t.get("evidence").asText()).startsWith("23-11-2026").endsWith("2,800.00 28,828.36");
    }

    @Test
    @DisplayName("SBI YONO dash-separated row whose model inverted the date after the amount/balance pair is repaired")
    void sbiYonoInvertedRowRepairsDateAmountAndEvidence() throws Exception {
        String sbiStatement = """
            09/11/2026 09/11/2026
            WDL TFR
            UPI/DR/000000000145/SBI
            MUTU/ICIC/sbimf.sbic/Mand
            000000002095 AT 00001
            BRANCH A
            - 500.00 - 1,65,541.85
            21Page no.
            Balance
            09/11/2026 09/11/2026
            WDL TFR
            UPI/DR/000000000146/SBI
            MUTU/ICIC/sbimf.sbic/Mand
            000000002095 AT 00001
            BRANCH A
            - 500.00 - 1,65,041.85
            """;
        String invertedQuote = """
            MUTU/ICIC/sbimf.sbic/Mand
            000000002095 AT 00001
            BRANCH A
            - 500.00 - 1,65,041.85
            09/11/2026 09/11/2026
            WDL TFR""";
        ObjectNode t = txn("500.0", "DEBIT", invertedQuote);
        t.put("transaction_date", "2026-11-09");

        assertThat(StatementRowRepair.repairSplitRow(t, invertedQuote, sbiStatement)).isTrue();
        assertThat(t.get("transaction_date").asText()).isEqualTo("2026-11-09");
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo(new BigDecimal("500.00"));
        assertThat(t.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(t.get("evidence").asText()).startsWith("09/11/2026").endsWith("- 500.00 - 1,65,041.85");
    }
}
