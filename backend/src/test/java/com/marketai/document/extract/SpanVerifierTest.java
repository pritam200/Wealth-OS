package com.marketai.document.extract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpanVerifierTest {

    private static final String CONTRACT_NOTE = """
        Contract Note cum Tax Invoice
        Trade Date: 12-Sep-2026
        Symbol: RELIANCE   Qty: 25   Rate: 1,412.50
        Brokerage: 20.00   Net Amount: 35,332.50
        """;

    @Test
    void groundedFieldsVerify() {
        SpanVerifier.Result r = SpanVerifier.verify(CONTRACT_NOTE, List.of(
            ExtractedField.ofEmail("symbol", "RELIANCE", "Symbol: RELIANCE"),
            ExtractedField.ofEmail("quantity", "25", "Qty: 25"),
            ExtractedField.ofEmail("price", "1412.50", "Rate: 1,412.50")));

        assertThat(r.allFound()).isTrue();
        assertThat(r.score()).isEqualTo(1.0);
        assertThat(r.unfoundFields()).isEmpty();
    }

    @Test
    @DisplayName("a value that is not in the document is caught, however plausible it looks")
    void fabricatedValuesAreCaught() {
        // The shape is right, the format is right, the number is invented. Nothing about the
        // JSON would reveal that — only checking it against the source does.
        SpanVerifier.Result r = SpanVerifier.verify(CONTRACT_NOTE, List.of(
            ExtractedField.ofEmail("symbol", "RELIANCE", "Symbol: RELIANCE"),
            ExtractedField.ofEmail("stt", "42.15", "STT: 42.15")));

        assertThat(r.allFound()).isFalse();
        assertThat(r.unfoundFields()).containsExactly("stt");
        assertThat(r.score()).isEqualTo(0.5);
    }

    @Test
    @DisplayName("line wrapping from PDF extraction does not cause a false negative")
    void whitespaceIsNormalised() {
        String wrapped = "Net\n  Amount:\t35,332.50";
        SpanVerifier.Result r = SpanVerifier.verify(wrapped, List.of(
            ExtractedField.ofEmail("netAmount", "35332.50", "Net Amount: 35,332.50")));

        assertThat(r.allFound()).isTrue();
    }

    @Test
    @DisplayName("extracting nothing is not the same as verifying everything")
    void emptyExtractionScoresZero() {
        // Scoring an empty extraction 1.0 would read as perfect confidence about nothing.
        SpanVerifier.Result r = SpanVerifier.verify(CONTRACT_NOTE, List.of());

        assertThat(r.allFound()).isFalse();
        assertThat(r.score()).isZero();
        assertThat(r.checked()).isZero();
    }

    @Test
    void nullSourceGroundsNothing() {
        SpanVerifier.Result r = SpanVerifier.verify(null, List.of(
            ExtractedField.ofEmail("symbol", "RELIANCE", "Symbol: RELIANCE")));

        assertThat(r.allFound()).isFalse();
        assertThat(r.unfoundFields()).containsExactly("symbol");
    }

    @Test
    @DisplayName("a field cannot be constructed without a span")
    void spansAreMandatoryAtConstruction() {
        // Enforced at the type level rather than by a later check, so the guarantee cannot
        // erode one extractor at a time.
        assertThatThrownBy(() -> ExtractedField.ofEmail("quantity", "25", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("no source span");

        assertThatThrownBy(() -> ExtractedField.ofEmail("quantity", "25", "   "))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> ExtractedField.ofEmail("", "25", "Qty: 25"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("named");
    }

    @Test
    @DisplayName("A statement line is found when the PDF wraps a word across lines or prints a reference the quote masks")
    void statementLayout() {
        String pdf = "Purchases, EMIs & Other Debits \n03 Sep 26\nUPICC/DR/123456789622/FLIPKAR/HD\nFC/flipkar/UPIIntent  179.00 DR\n";
        assertThat(SpanVerifier.appearsIn(pdf, "03 Sep 26 UPICC/DR/••••9622/FLIPKAR/HDFC/flipkar/UPIIntent 179.00 DR")).isTrue();
        assertThat(SpanVerifier.appearsIn(pdf, "03 Sep 26 UPICC/DR/123456789622/FLIPKAR/HDFC/flipkar/UPIIntent 179.00 DR")).isTrue();

        // Every other character still has to be there: a different amount, or different
        // digits after the mask, is not found.
        assertThat(SpanVerifier.appearsIn(pdf, "03 Sep 26 UPICC/DR/••••9622/FLIPKAR/HDFC/flipkar/UPIIntent 197.00 DR")).isFalse();
        assertThat(SpanVerifier.appearsIn(pdf, "03 Sep 26 UPICC/DR/••••1111/FLIPKAR/HDFC/flipkar/UPIIntent 179.00 DR")).isFalse();
        assertThat(SpanVerifier.appearsIn(pdf, "UPICC/DR/•/FLIPKAR")).isFalse();

        // Words separated by non-breaking spaces, and a table's columns quoted with "|".
        assertThat(SpanVerifier.appearsIn("31/08/2026 CAS*FLIPKART\u00A0INTERNET\u00A0P BENGALURU 12,281.00\u00A0DR",
            "31/08/2026 CAS*FLIPKART INTERNET P BENGALURU 12,281.00 DR")).isTrue();
        assertThat(SpanVerifier.appearsIn("09.\nNet Amount of Dividend paid (Rs.)\n212.50\n10.",
            "Net Amount of Dividend paid (Rs.) | 212.50")).isTrue();
        assertThat(SpanVerifier.appearsIn("09.\nNet Amount of Dividend paid (Rs.)\n212.50\n10.",
            "Net Amount of Dividend paid (Rs.) | 221.50")).isFalse();
    }

    @Test
    @DisplayName("Dividend intimation dates with spaced slashes, spaced ordinals, or a doubled-digit RTA year typo verify")
    void dividendIntimationDateFormats() {
        assertThat(SpanVerifier.containsDate("12.\nDate of credit\n19/ 11/ 2026\n", java.time.LocalDate.of(2026, 11, 19))).isTrue();
        assertThat(SpanVerifier.containsDate("Date: 19 - 11 - 2026", java.time.LocalDate.of(2026, 11, 19))).isTrue();
        assertThat(SpanVerifier.containsDate("Date: 2026 / 11 / 19", java.time.LocalDate.of(2026, 11, 19))).isTrue();
        assertThat(SpanVerifier.containsDate("09.\nDate of Remittance\n27 th November, 20266\n", java.time.LocalDate.of(2026, 11, 27))).isTrue();
        assertThat(SpanVerifier.containsDate("3 rd December, 2026", java.time.LocalDate.of(2026, 12, 3))).isTrue();
        // Unrelated 5-digit numbers (e.g. pincodes) are never treated as a doubled-digit year typo.
        assertThat(SpanVerifier.containsDate("27 th November, 70001", java.time.LocalDate.of(2026, 11, 27))).isFalse();
        assertThat(SpanVerifier.containsDate("27 th November, 20255", java.time.LocalDate.of(2026, 11, 27))).isFalse();
    }
}
