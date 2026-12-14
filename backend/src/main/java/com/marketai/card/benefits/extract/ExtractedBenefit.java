package com.marketai.card.benefits.extract;

import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.VerificationStatus;

import java.time.LocalDate;

/**
 * One benefit as read from the official sources, in the 19-field schema. Every text field is null
 * when the sources do not state it. Checked by {@link BenefitJsonValidator} before it gets here.
 */
public record ExtractedBenefit(
    String cardName,
    String cardVariant,
    String benefitName,
    BenefitCategory benefitCategory,
    String benefitDescription,
    String benefitValue,
    String eligibilityRequirements,
    String minimumSpendingRequirement,
    String spendingPeriod,
    String usageFrequency,
    String redemptionProcess,
    String expiryDate,
    String applicableExclusions,
    String officialSourceUrl,
    String sourceDocument,
    LocalDate effectiveFrom,
    LocalDate effectiveTo,
    VerificationStatus verificationStatus,
    String evidenceQuote,
    String conflictNote) {}
