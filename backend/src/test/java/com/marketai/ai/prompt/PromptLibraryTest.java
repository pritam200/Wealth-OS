package com.marketai.ai.prompt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins every prompt's text to its version. The version is stored with each extraction, so a
 * text change without a version bump would make two different prompts look identical in the
 * record. If this fails after an intended change: bump the template's version in PromptLibrary,
 * then update its tag and hash here.
 */
class PromptLibraryTest {

    private static final Map<String, String> PINNED = Map.of(
        "email-classification-v2", "2e30e8b21d07f9cd",
        "transaction-extraction-v4", "b14f315d63f06aab",
        "scan-transcription-v1", "fbbe1913031b0286",
        "advisor-routing-v1", "8601dcb7de5c58af",
        "general-analyst-v2", "9fbf456c0ff07384",
        "research-analyst-v2", "eb6984bdab1ccd5d",
        "research-devils-advocate-v2", "d5de50ac020d46ae",
        "research-web-v1", "02f8823b848c57d1",
        "analyst-report-v1", "bcf3586e26089f3f",
        "connection-check-v1", "eb9be5e2fc3fa64d");

    @Test
    @DisplayName("a prompt's text never changes without its version")
    void textIsPinnedToVersion() {
        Map<String, String> actual = PromptLibrary.all().stream()
            .collect(Collectors.toMap(PromptTemplate::tag, t -> sha(t.system())));
        assertThat(actual).isEqualTo(PINNED);
    }

    @Test
    void idsAreUnique() {
        assertThat(PromptLibrary.all().stream().map(PromptTemplate::id).distinct().count())
            .isEqualTo(PromptLibrary.all().size());
    }

    private static String sha(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
