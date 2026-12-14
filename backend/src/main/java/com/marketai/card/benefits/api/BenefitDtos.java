package com.marketai.card.benefits.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class BenefitDtos {

    private BenefitDtos() {}

    public record BenefitDto(
        Long id, String productKey, String cardName, String cardVariant, String benefitName, String benefitCategory,
        String benefitDescription, String benefitValue, String eligibilityRequirements, String minimumSpendingRequirement,
        String spendingPeriod, String usageFrequency, String redemptionProcess, String expiryDate,
        String applicableExclusions, String officialSourceUrl, String sourceDocument, LocalDate effectiveFrom,
        LocalDate effectiveTo, Instant lastVerifiedAt, String verificationStatus, String conflictNote, Instant removedAt) {}

    public record ProductBenefitsDto(String productKey, String cardName, String variant, boolean candidate,
                                     Instant lastRefreshedAt, List<BenefitDto> benefits) {}

    public record VariantOption(String productKey, String cardName, String variant) {}

    public record CardBenefitsDto(Long cardId, String cardName, String issuer, String lastFour, boolean supported,
                                  boolean variantConfirmed, String productKey, List<VariantOption> candidates,
                                  List<ProductBenefitsDto> products) {}

    public record VersionDto(Long id, Long benefitId, String productKey, String benefitName, String benefitCategory,
                             String changeType, boolean material, String changedFieldsJson, String sourceUrl,
                             Long runId, Instant createdAt) {}

    public record RunDto(Long id, String trigger, String status, Instant startedAt, Instant finishedAt,
                         int sourcesChecked, int sourcesChanged, int sourcesFailed, int productsProcessed,
                         int benefitsAdded, int benefitsChanged, int benefitsRemoved, int benefitsDiscontinued,
                         String errors, String sourceResultsJson) {}

    public record StatusDto(boolean scheduleEnabled, String cron, String zone, boolean running, RunDto lastRun) {}

    public record RefreshResponse(boolean started, Long runId, String message) {}

    public record VariantRequest(String productKey) {}

    public record SourceDto(Long id, String issuer, String productKey, String documentKind, String label, String url,
                            String sourceType, String allowedDomain, boolean enabled, boolean urlVerified, boolean seeded,
                            Instant lastFetchedAt, Instant lastChangedAt, Integer httpStatus, String lastOutcome,
                            String lastError, int consecutiveFailures) {}

    public record SourceRequest(String issuer, String productKey, String documentKind, String label, String url,
                                String sourceType, String allowedDomain, Boolean enabled,
                                Boolean urlVerified) {}
}
