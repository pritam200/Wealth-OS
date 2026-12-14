package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.*;
import com.marketai.card.rewards.repo.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The write path for the scheduled benefit-refresh pipeline (or an admin tool). Rows written here are
 * stamped {@code PIPELINE}, so a newer seed revision never overwrites them. The pipeline owns the
 * decision of what is correct; this service only stores it and never invents values.
 */
@Service
@RequiredArgsConstructor
public class RewardDataUpsertService {

    private final RewardRedemptionOptionRepository options;
    private final RewardTransferPartnerRepository partners;

    /** Corrects or adds one redemption route. Fields left null keep their current value on update. */
    @Transactional
    public RewardRedemptionOption upsertOption(String programKey, String optionKey, RedemptionType type,
                                               String label, BigDecimal valuePerPoint, String partnerKey,
                                               BigDecimal pointsIn, BigDecimal unitsOut, Long minPoints,
                                               Long maxPerMonth, BigDecimal feeFlat, BigDecimal feeGstRate,
                                               RewardDataStatus status, String sourceUrl, String notes) {
        RewardRedemptionOption o = options.findByProgramKeyAndOptionKey(programKey, optionKey)
            .orElseGet(() -> RewardRedemptionOption.builder().programKey(programKey).optionKey(optionKey)
                .optionType(type).label(label == null ? optionKey : label).build());
        if (type != null) o.setOptionType(type);
        if (label != null) o.setLabel(label);
        if (valuePerPoint != null) o.setValuePerPoint(valuePerPoint);
        if (partnerKey != null) o.setPartnerKey(partnerKey);
        if (pointsIn != null) o.setPointsIn(pointsIn);
        if (unitsOut != null) o.setUnitsOut(unitsOut);
        if (minPoints != null) o.setMinPoints(minPoints);
        if (maxPerMonth != null) o.setMaxPointsPerMonth(maxPerMonth);
        if (feeFlat != null) o.setFeeFlat(feeFlat);
        if (feeGstRate != null) o.setFeeGstRate(feeGstRate);
        if (status != null) o.setVerificationStatus(status);
        if (sourceUrl != null) o.setSourceUrl(sourceUrl);
        if (notes != null) o.setNotes(notes);
        o.setLastVerifiedAt(LocalDate.now());
        o.setDataSource("PIPELINE");
        o.setActive(true);
        return options.save(o);
    }

    /** Updates a partner's assumed rupee value per unit. Always stays an estimate unless {@code estimate} is false. */
    @Transactional
    public RewardTransferPartner upsertPartnerValue(String partnerKey, String name, String kind, String unitName,
                                                    BigDecimal inrPerUnit, boolean estimate, String basis, String sourceUrl) {
        RewardTransferPartner p = partners.findByPartnerKey(partnerKey)
            .orElseGet(() -> RewardTransferPartner.builder().partnerKey(partnerKey)
                .partnerName(name == null ? partnerKey : name).kind(kind == null ? "AIRLINE" : kind)
                .unitName(unitName == null ? "mile" : unitName).build());
        if (name != null) p.setPartnerName(name);
        if (kind != null) p.setKind(kind);
        if (unitName != null) p.setUnitName(unitName);
        p.setAssumedInrPerUnit(inrPerUnit);
        p.setPlaceholder(inrPerUnit == null);
        p.setEstimate(estimate);
        if (basis != null) p.setValuationBasis(basis);
        if (sourceUrl != null) p.setSourceUrl(sourceUrl);
        p.setLastReviewedAt(LocalDate.now());
        p.setDataSource("PIPELINE");
        return partners.save(p);
    }
}
