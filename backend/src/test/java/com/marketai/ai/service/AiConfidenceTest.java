package com.marketai.ai.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AiConfidenceTest {

    @Test
    @DisplayName("confidence is HIGH with no caveats, MEDIUM with caveats, LOW when a source the answer needs failed")
    void confidenceTracksCaveatsAndFailures() {
        assertThat(AiService.confidenceFrom(List.of())).isEqualTo("HIGH");
        assertThat(AiService.confidenceFrom(null)).isEqualTo("HIGH");
        assertThat(AiService.confidenceFrom(List.of("NumberGuard replaced 2 unverified figure(s) from model output.")))
            .isEqualTo("MEDIUM");
        assertThat(AiService.confidenceFrom(List.of("Portfolio figures could not be loaded.")))
            .isEqualTo("LOW");
        assertThat(AiService.confidenceFrom(List.of("Market overview fetch failed (timeout).")))
            .isEqualTo("LOW");
    }
}
