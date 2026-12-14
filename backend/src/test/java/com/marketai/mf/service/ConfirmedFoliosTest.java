package com.marketai.mf.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConfirmedFoliosTest {

    @Test
    @DisplayName("the masked form an email prints and the full number agree, with or without the /check-digit suffix")
    void matchesByTrailingDigits() {
        ConfirmedFolios folios = new ConfirmedFolios("4720");
        assertThat(folios.matches("XXXXX4720")).isTrue();
        assertThat(folios.matches("34504720")).isTrue();
        assertThat(folios.matches("34504720/61")).isTrue();
        assertThat(folios.matches("XXXX4720 / 91")).isTrue();
        assertThat(folios.matches("23655953")).isFalse();
        assertThat(folios.matches("47201234")).as("a folio merely containing the digits is not a match").isFalse();
        assertThat(folios.matches(null)).isFalse();
    }

    @Test
    @DisplayName("nothing is confirmed unless configured, and a suffix shorter than four characters is ignored")
    void emptyAndShortSuffixes() {
        assertThat(new ConfirmedFolios("").any()).isFalse();
        assertThat(new ConfirmedFolios(null).any()).isFalse();
        assertThat(new ConfirmedFolios("47").any()).isFalse();
        assertThat(new ConfirmedFolios("4720, 8812").matches("XXXX8812")).isTrue();
    }

    @Test
    @DisplayName("a folio confirmed for one fund house is not confirmed for another house's folio that ends the same")
    void aConfirmationCanBeScopedToAFundHouse() {
        ConfirmedFolios folios = new ConfirmedFolios("4720:SBI");
        assertThat(folios.matches("XXXXX4720", "SBI Focused Fund Direct Plan Growth")).isTrue();
        assertThat(folios.matches("34504720/61", "SBI Banking & Financial Services Fund - Regular Plan - Growth")).isTrue();
        assertThat(folios.matches("XXXXX4720", "HDFC Mid Cap Fund - Direct Plan - Growth")).as("another house, same trailing digits").isFalse();
        assertThat(folios.matches("XXXXX4720", null)).as("no scheme named: only an unscoped confirmation can answer").isFalse();
        assertThat(folios.matches("23326883", "SBI Focused Fund")).isFalse();
        assertThat(folios.any()).isTrue();
        assertThat(new ConfirmedFolios("4720").matches("XXXXX4720", "HDFC Mid Cap Fund")).as("unscoped stays for any house").isTrue();
    }
}
