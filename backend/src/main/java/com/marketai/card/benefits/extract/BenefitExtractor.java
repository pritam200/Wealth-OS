package com.marketai.card.benefits.extract;

import com.marketai.card.benefits.product.CardProduct;

import java.util.List;

/** Turns the text of a product's official sources into structured benefits. Faked in tests. */
public interface BenefitExtractor {

    ExtractionResult extract(CardProduct product, List<SourceDocument> documents);
}
