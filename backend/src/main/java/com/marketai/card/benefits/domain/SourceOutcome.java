package com.marketai.card.benefits.domain;

/** What happened when a source was fetched. */
public enum SourceOutcome {
    /** New or changed content was read. */
    FETCHED,
    /** Server said 304, or the content hash matched the last read. */
    UNCHANGED,
    /** Fetched but holds no usable text (a script-rendered page, a scanned PDF). */
    UNUSABLE,
    /** Refused before or during the request: domain, scheme, address, redirect, or size. */
    BLOCKED,
    /** Network failure, timeout or an HTTP error status. */
    FAILED
}
