package com.marketai.card.benefits.service;

import com.marketai.card.benefits.domain.CardBenefit;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.product.ProductResolution;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.entity.CreditCard;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Benefit lines for a card, preferring what the refresh read from the bank's own documents and
 * falling back to the built-in {@code CardCatalog} text only when nothing has been read for that
 * product yet. Only VERIFIED and PARTIAL records count: an unverified model reading is not
 * allowed to replace the catalog.
 */
@Service
public class CardBenefitLookup {

    private final CardBenefitRepository benefits;
    private final CardProductResolver resolver;

    public CardBenefitLookup(CardBenefitRepository benefits, CardProductResolver resolver) {
        this.benefits = benefits; this.resolver = resolver;
    }

    /** Refreshed lines for a saved card whose variant is settled; empty when there are none. */
    @Transactional(readOnly = true)
    public Optional<List<String>> forCard(CreditCard card) {
        return linesFor(resolver.resolve(card));
    }

    /** Refreshed lines for a catalog entry (name and issuer only, no user), else the catalog's own. */
    @Transactional(readOnly = true)
    public List<String> forCatalogEntry(String name, String issuer, List<String> catalogLines) {
        CreditCard probe = CreditCard.builder().name(name).issuer(issuer).build();
        return linesFor(CardProductResolver.resolve(probe, null)).orElse(catalogLines);
    }

    private Optional<List<String>> linesFor(ProductResolution r) {
        if (r.product() == null || !r.confirmed()) return Optional.empty();
        List<String> lines = benefits.findByProductKey(r.product().key()).stream()
            .filter(CardBenefit::isActive)
            .filter(b -> b.getVerificationStatus() == VerificationStatus.VERIFIED || b.getVerificationStatus() == VerificationStatus.PARTIAL)
            .sorted(Comparator.comparing(CardBenefit::getBenefitCategory).thenComparing(CardBenefit::getBenefitName))
            .map(b -> b.getBenefitValue() != null ? b.getBenefitName() + " — " + b.getBenefitValue() : b.getBenefitName())
            .toList();
        return lines.isEmpty() ? Optional.empty() : Optional.of(lines);
    }
}
