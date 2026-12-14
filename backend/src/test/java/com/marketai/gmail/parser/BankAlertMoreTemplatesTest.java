package com.marketai.gmail.parser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The alerts that used to reach the model and come back with no kind of transaction. */
class BankAlertMoreTemplatesTest {

    private static final String HOLDER = "PRITAM KUMAR SINGH";
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode only(String domain, String body) throws Exception {
        var r = BankAlertParsers.parse(domain, "alert", body, HOLDER);
        assertThat(r).as("template recognised").isPresent();
        JsonNode txns = json.readTree(r.get().json()).get("transactions");
        assertThat(txns).hasSize(1);
        return txns.get(0);
    }

    @Test
    @DisplayName("Axis: \"INR 100.00 was debited from your A/c no. XX3054\"")
    void axisWasDebited() throws Exception {
        JsonNode t = only("axis.bank.in", "Dear Customer, INR 100.00 was debited from your A/c no. XX3054. "
            + "20-10-26, 12:34:56 IST. Info- UPI/P2A/123456789/RAVI KUMAR. Available Bal INR 5,000.00");
        assertThat(t.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(t.get("instrument_type").asText()).isEqualTo("UPI");
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(t.get("transaction_date").asText()).isEqualTo("2026-10-20");
        assertThat(t.get("merchant").asText()).isEqualTo("RAVI KUMAR");
        assertThat(t.get("payment_method").asText()).isEqualTo("Axis Bank XX3054");
        assertThat(t.get("evidence").asText()).contains("INR 100.00").contains("20-10-26");
    }

    @Test
    @DisplayName("Axis: \"INR 2000.00 was credited to your A/c no. XX3054\" with no date leaves it to the received date")
    void axisWasCreditedWithoutADate() throws Exception {
        JsonNode t = only("axis.bank.in", "INR 2000.00 was credited to your A/c no. XX3054 by salary from ACME. Available Bal INR 9,000.00");
        assertThat(t.get("transaction_type").asText()).isEqualTo("CREDIT");
        assertThat(t.get("amount_inr").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(t.get("transaction_date").isNull()).isTrue();
    }

    @Test
    @DisplayName("HDFC: \"You have done a UPI txn\" debit and credit wordings")
    void hdfcUpiTxn() throws Exception {
        JsonNode d = only("hdfcbank.bank.in", "Dear Customer, Rs.100.00 has been debited from account 2548 to VPA abc@ybl RAVI KUMAR on 20-10-26. "
            + "Your UPI transaction reference number is 629812345678.");
        assertThat(d.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(d.get("amount_inr").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(d.get("transaction_date").asText()).isEqualTo("2026-10-20");
        assertThat(d.get("merchant").asText()).isEqualTo("RAVI KUMAR");
        assertThat(d.get("trade_number").asText()).isEqualTo("629812345678");

        JsonNode c = only("hdfcbank.bank.in", "Rs. 2000.00 is successfully credited to your account **2548 by VPA abc@ybl RAVI KUMAR on 20-10-26.");
        assertThat(c.get("transaction_type").asText()).isEqualTo("CREDIT");
        assertThat(c.get("amount_inr").decimalValue()).isEqualByComparingTo("2000.00");
    }

    @Test
    @DisplayName("SBI: UPI wording with a reference, and the CBSSBI alert without the usual closing full stop")
    void sbiMoreWordings() throws Exception {
        JsonNode upi = only("sbi.bank.in", "Dear UPI user A/C X3054 debited by 100.0 on date 20Oct26 trf to ZOMATO Refno 612345678901. "
            + "If not you, call 1800");
        assertThat(upi.get("transaction_type").asText()).isEqualTo("DEBIT");
        assertThat(upi.get("transaction_date").asText()).isEqualTo("2026-10-20");
        assertThat(upi.get("merchant").asText()).isEqualTo("ZOMATO");
        assertThat(upi.get("trade_number").asText()).isEqualTo("612345678901");

        JsonNode loose = only("alerts.sbi.bank.in", "Your A/C XXXXX953801 Debited INR 88.00 on 20/10/26 -Transferred to ZOMATO");
        assertThat(loose.get("amount_inr").decimalValue()).isEqualByComparingTo("88.00");
        assertThat(loose.get("merchant").asText()).isEqualTo("ZOMATO");
    }

    @Test
    void anAlertThatIsNotATemplateStillFallsBack() {
        assertThat(BankAlertParsers.parse("hdfcbank.bank.in", "x", "Welcome to HDFC Bank NetBanking", HOLDER)).isEmpty();
    }
}
