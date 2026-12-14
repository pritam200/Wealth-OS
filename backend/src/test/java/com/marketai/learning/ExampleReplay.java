package com.marketai.learning;

import com.marketai.gmail.parser.ParsedEmail;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Replays one stored example through the extractor's checks: the model is replaced by the example's expected JSON and
 * the source is the example's own masked line, so a change to the validators that would have rejected a reading a
 * person confirmed fails here.
 */
final class ExampleReplay {

    private ExampleReplay() { }

    static ParsedEmail replay(Long userId, ExtractionExampleService.Fixture f) throws Exception {
        ParserHarness h = new ParserHarness(userId);
        h.run("alerts@" + f.senderDomain(), f.subjectShape().replace("#", "5"), f.input(), f.expected());
        ParsedEmail booked = h.booked();
        assertThat(booked).as("the confirmed reading of '%s' must still be accepted", f.input()).isNotNull();
        return booked;
    }
}
