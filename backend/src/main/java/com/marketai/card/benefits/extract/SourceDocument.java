package com.marketai.card.benefits.extract;

import com.marketai.card.benefits.domain.DocumentKind;

/** The text of one official source, as handed to the extractor. */
public record SourceDocument(Long sourceId, String url, String label, DocumentKind kind, String text) {}
