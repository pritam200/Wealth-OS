package com.marketai.card.benefits.product;

import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.SourceFormat;

/**
 * An official URL registered at startup. {@code productKey} null means the document covers every
 * product of the issuer. {@code verified} is true only for URLs read from the bank's own site by an earlier research pass; the refresh never requests an unverified source.
 */
public record SourceSeed(String issuer, String productKey, DocumentKind kind, SourceFormat format,
                         String label, String url, String domain, boolean verified) {}
