package com.marketai.card.benefits.product;

import java.util.List;

/**
 * Which product(s) a saved card could be.
 *
 * @param product    the card's product when it is settled (by its name or by the user), else null
 * @param candidates every product the card may be; just {@code product} when settled
 * @param confirmed  false when the variant is a guess and the user should be asked
 * @param issuer     issuer key, or null when the issuer is not one the refresh covers
 */
public record ProductResolution(CardProduct product, List<CardProduct> candidates, boolean confirmed, String issuer) {

    public boolean supported() { return !candidates.isEmpty(); }

    public List<String> productKeys() { return candidates.stream().map(CardProduct::key).toList(); }

    public static ProductResolution unsupported() { return new ProductResolution(null, List.of(), false, null); }
}
