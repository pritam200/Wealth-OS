package com.marketai.card.benefits.extract;

import java.util.List;

/**
 * What an extraction produced. {@code ok} false means nothing usable came back and the stored
 * benefits must be left exactly as they are. {@code complete} false means some source text was not
 * shown to the model, so a benefit's absence proves nothing.
 */
public record ExtractionResult(boolean ok, boolean complete, List<ExtractedBenefit> benefits,
                               List<String> warnings, String error) {

    public static ExtractionResult failed(String error, List<String> warnings) {
        return new ExtractionResult(false, false, List.of(), warnings, error);
    }

    public static ExtractionResult ok(List<ExtractedBenefit> benefits, boolean complete, List<String> warnings) {
        return new ExtractionResult(true, complete, benefits, warnings, null);
    }
}
