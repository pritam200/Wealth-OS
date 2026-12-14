package com.marketai.card.benefits.service;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.api.BenefitDtos.*;
import com.marketai.card.benefits.domain.*;
import com.marketai.card.benefits.product.CardProduct;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.product.ProductResolution;
import com.marketai.card.benefits.repo.*;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Reads for the benefits screen. Everything is scoped to the signed-in user's own cards. */
@Service
public class CardBenefitQueryService {

    private final CreditCardRepository cards;
    private final CardProductResolver resolver;
    private final CardBenefitRepository benefits;
    private final CardBenefitVersionRepository versions;
    private final CardBenefitRefreshRunRepository runs;
    private final CardVariantChoiceRepository choices;
    private final CardBenefitSourceRepository sources;
    private final CardBenefitRefreshService refresh;
    private final CardBenefitsProperties props;

    public CardBenefitQueryService(CreditCardRepository cards, CardProductResolver resolver, CardBenefitRepository benefits,
                                   CardBenefitVersionRepository versions, CardBenefitRefreshRunRepository runs,
                                   CardVariantChoiceRepository choices, CardBenefitSourceRepository sources,
                                   CardBenefitRefreshService refresh, CardBenefitsProperties props) {
        this.cards = cards; this.resolver = resolver; this.benefits = benefits; this.versions = versions;
        this.runs = runs; this.choices = choices; this.sources = sources; this.refresh = refresh; this.props = props;
    }

    @Transactional(readOnly = true)
    public List<CardBenefitsDto> allCards(Long userId) {
        return cards.findByUserIdOrderByCreatedAtDesc(userId).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public CardBenefitsDto card(Long userId, Long cardId) {
        return view(owned(userId, cardId));
    }

    @Transactional(readOnly = true)
    public List<VersionDto> history(Long userId, Long cardId, int limit) {
        ProductResolution r = resolver.resolve(owned(userId, cardId));
        if (!r.supported()) return List.of();
        return versions.findByProductKeyInOrderByCreatedAtDesc(r.productKeys(), PageRequest.of(0, Math.max(1, Math.min(limit, 200))))
            .stream().map(CardBenefitQueryService::toDto).toList();
    }

    @Transactional
    public CardBenefitsDto chooseVariant(Long userId, Long cardId, String productKey) {
        CreditCard card = owned(userId, cardId);
        ProductResolution r = resolver.resolve(card);
        CardProduct chosen = CardProductRegistry.byKey(productKey)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown card variant"));
        if (r.issuer() == null || !r.issuer().equals(chosen.issuer())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That variant belongs to a different bank than this card");
        }
        CardVariantChoice row = choices.findByUserIdAndCardId(userId, cardId)
            .orElseGet(() -> CardVariantChoice.builder().userId(userId).cardId(cardId).build());
        row.setProductKey(chosen.key());
        row.setConfirmedAt(Instant.now());
        choices.save(row);
        return view(card);
    }

    @Transactional(readOnly = true)
    public List<RunDto> runs(int limit) {
        return runs.findAllByOrderByStartedAtDesc(PageRequest.of(0, Math.max(1, Math.min(limit, 100))))
            .stream().map(CardBenefitQueryService::toDto).toList();
    }

    @Transactional(readOnly = true)
    public RunDto run(Long id) {
        return runs.findById(id).map(CardBenefitQueryService::toDto)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public StatusDto status() {
        RunDto last = runs.findAllByOrderByStartedAtDesc(PageRequest.of(0, 1)).stream().findFirst()
            .map(CardBenefitQueryService::toDto).orElse(null);
        CardBenefitsProperties.Refresh r = props.getRefresh();
        return new StatusDto(props.isEnabled() && !"-".equals(r.getCron()), r.getCron(), r.getZone(), refresh.isRunning(), last);
    }

    private CreditCard owned(Long userId, Long cardId) {
        return cards.findByIdAndUserId(cardId, userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private CardBenefitsDto view(CreditCard card) {
        ProductResolution r = resolver.resolve(card);
        List<VariantOption> options = r.candidates().stream()
            .map(p -> new VariantOption(p.key(), p.cardName(), p.variant())).toList();
        if (!r.supported()) {
            return new CardBenefitsDto(card.getId(), card.getName(), card.getIssuer(), card.getLastFour(), false, false, null, options, List.of());
        }
        List<CardBenefit> all = benefits.findByProductKeyInOrderByProductKeyAscBenefitCategoryAscBenefitNameAsc(r.productKeys());
        Map<String, List<CardBenefit>> byProduct = all.stream().collect(Collectors.groupingBy(CardBenefit::getProductKey));
        List<ProductBenefitsDto> products = new ArrayList<>();
        for (CardProduct p : r.candidates()) {
            List<CardBenefit> list = byProduct.getOrDefault(p.key(), List.of());
            Instant refreshed = list.stream().map(CardBenefit::getLastVerifiedAt).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            products.add(new ProductBenefitsDto(p.key(), p.cardName(), p.variant(), !r.confirmed(), refreshed,
                list.stream().filter(CardBenefit::isActive).map(CardBenefitQueryService::toDto).toList()));
        }
        return new CardBenefitsDto(card.getId(), card.getName(), card.getIssuer(), card.getLastFour(), true, r.confirmed(),
            r.product() != null ? r.product().key() : null, options, products);
    }

    static BenefitDto toDto(CardBenefit b) {
        return new BenefitDto(b.getId(), b.getProductKey(), b.getCardName(), b.getCardVariant(), b.getBenefitName(),
            b.getBenefitCategory().name(), b.getBenefitDescription(), b.getBenefitValue(), b.getEligibilityRequirements(),
            b.getMinimumSpendingRequirement(), b.getSpendingPeriod(), b.getUsageFrequency(), b.getRedemptionProcess(),
            b.getExpiryDate(), b.getApplicableExclusions(), b.getOfficialSourceUrl(), b.getSourceDocument(),
            b.getEffectiveFrom(), b.getEffectiveTo(), b.getLastVerifiedAt(), b.getVerificationStatus().name(),
            b.getConflictNote(), b.getRemovedAt());
    }

    static VersionDto toDto(CardBenefitVersion v) {
        return new VersionDto(v.getId(), v.getBenefitId(), v.getProductKey(), v.getBenefitName(), v.getBenefitCategory().name(),
            v.getChangeType().name(), v.isMaterial(), v.getChangedFieldsJson(), v.getSourceUrl(), v.getRunId(), v.getCreatedAt());
    }

    static RunDto toDto(CardBenefitRefreshRun r) {
        return new RunDto(r.getId(), r.getTrigger().name(), r.getStatus().name(), r.getStartedAt(), r.getFinishedAt(),
            r.getSourcesChecked(), r.getSourcesChanged(), r.getSourcesFailed(), r.getProductsProcessed(),
            r.getBenefitsAdded(), r.getBenefitsChanged(), r.getBenefitsRemoved(), r.getBenefitsDiscontinued(),
            r.getErrors(), r.getSourceResultsJson());
    }

    static SourceDto toDto(CardBenefitSource s) {
        return new SourceDto(s.getId(), s.getIssuer(), s.getProductKey(), s.getDocumentKind().name(), s.getLabel(), s.getUrl(),
            s.getSourceType().name(), s.getAllowedDomain(), s.isEnabled(), s.isUrlVerified(), s.isSeeded(),
            s.getLastFetchedAt(), s.getLastChangedAt(), s.getHttpStatus(), s.getLastOutcome(), s.getLastError(),
            s.getConsecutiveFailures());
    }
}
