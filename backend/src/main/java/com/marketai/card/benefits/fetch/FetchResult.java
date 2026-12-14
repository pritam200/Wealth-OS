package com.marketai.card.benefits.fetch;

import com.marketai.card.benefits.domain.SourceOutcome;

/**
 * What one source gave back. {@code text} is set only for {@link SourceOutcome#FETCHED}.
 * {@code contentHash} is a hash of the extracted text (not the bytes), so a page that varies only
 * in its markup, nonces or timestamps does not look changed.
 */
public record FetchResult(SourceOutcome outcome, Integer httpStatus, String text, String contentHash,
                          String etag, String lastModified, String message, String finalUrl) {

    public static FetchResult of(SourceOutcome outcome, Integer status, String message, String finalUrl) {
        return new FetchResult(outcome, status, null, null, null, null, message, finalUrl);
    }
}
