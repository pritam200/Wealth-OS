package com.marketai.statement;

import com.marketai.statement.domain.StatementFormat;
import com.marketai.statement.domain.StatementType;
import com.marketai.statement.service.StatementClassifier;
import com.marketai.statement.service.StatementHasher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class StatementHasherAndClassifierTest {

    @Test @DisplayName("the hash is of the exact bytes: one flipped bit is a different file, the same bytes are the same file")
    void hashIsOfTheExactBytes() {
        byte[] a = "statement body".getBytes();
        byte[] b = a.clone();
        b[0] ^= 1;
        assertThat(StatementHasher.sha256(a)).isEqualTo(StatementHasher.sha256(a.clone())).hasSize(64);
        assertThat(StatementHasher.sha256(a)).isNotEqualTo(StatementHasher.sha256(b));
    }

    @Test @DisplayName("a credit card statement is recognised with its bank, last four digits and period")
    void classifiesCardStatement() {
        String text = "HDFC Bank Credit Card Statement\nCard No: XXXX XXXX XXXX 4321\n"
            + "Statement Period: 01/03/2026 to 31/03/2026\nTotal Amount Due 12,345.00 Minimum Amount Due 617.00 Payment Due Date";
        var meta = StatementClassifier.classify(StatementClassifier.Hints.of("stmt.pdf", "Your HDFC card statement", "emailstatements.cc@hdfcbank.net", text));
        assertThat(meta.type()).isEqualTo(StatementType.CREDIT_CARD);
        assertThat(meta.institution()).containsIgnoringCase("HDFC");
        assertThat(meta.accountMask()).endsWith("4321");
        assertThat(meta.periodStart()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(meta.periodEnd()).isEqualTo(LocalDate.of(2026, 3, 31));
    }

    @Test @DisplayName("an account number is reduced to its last four digits and never stored in full")
    void masksAccountNumbers() {
        assertThat(StatementClassifier.maskNumber("50100123456789")).isEqualTo("XXXX6789");
        assertThat(StatementClassifier.maskNumber("6789")).endsWith("6789");
        assertThat(StatementClassifier.maskNumber(null)).isNull();
    }

    @Test @DisplayName("the file format comes from the bytes when the name lies")
    void formatIsSniffedFromBytes() {
        byte[] pdf = "%PDF-1.7\nrest".getBytes();
        assertThat(StatementFormat.sniff(pdf, StatementFormat.fromFilename("statement.csv"))).isEqualTo(StatementFormat.PDF);
        assertThat(StatementFormat.fromFilename("a.XLSX")).isEqualTo(StatementFormat.XLSX);
        assertThat(StatementFormat.PDF.contentType()).isEqualTo("application/pdf");
    }
}
