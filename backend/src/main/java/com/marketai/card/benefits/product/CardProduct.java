package com.marketai.card.benefits.product;

import java.util.List;

/**
 * A card product the refresh knows how to research: one issuer's one variant.
 *
 * @param key     stable identifier benefits are filed under, e.g. {@code INDUSIND_LEGEND}
 * @param issuer  issuer key, e.g. {@code INDUSIND}
 * @param aliases words that must all appear in a card's saved name for it to be this product
 */
public record CardProduct(String key, String issuer, String cardName, String variant, List<String> aliases) {}
