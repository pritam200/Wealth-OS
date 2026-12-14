package com.marketai.card.rewards.service;

import com.marketai.card.rewards.domain.RewardProgram;
import com.marketai.card.rewards.spi.*;

import java.util.*;
import java.util.stream.Collectors;

/** The bundled seed as the read models the engine consumes, without a database. */
public final class SeedViews {

    public static final RewardSeedData.Bundle BUNDLE = RewardSeedData.build();

    private SeedViews() {}

    public static Map<String, RewardProgramView> programs() {
        Map<String, RewardProgramView> out = new LinkedHashMap<>();
        for (RewardProgram p : BUNDLE.programs()) {
            out.put(p.getProgramKey(), new RewardProgramView(p.getProgramKey(), p.getProgramName(), p.getCurrencyName(),
                p.getIssuer(), p.getIssuerKeywords(), p.getNameKeywords(), p.getExcludeKeywords(), p.getVariantGroup(),
                p.isGroupDefault(), p.isCashbackLike(), p.getExpiryMonths(), p.getVerificationStatus(), p.getSourceUrl(),
                p.getLastVerifiedAt(), p.getNotes(),
                BUNDLE.options().stream().filter(o -> o.getProgramKey().equals(p.getProgramKey()))
                    .map(DbRedemptionOptionProvider::toView).toList(),
                BUNDLE.rules().stream().filter(r -> r.getProgramKey().equals(p.getProgramKey()))
                    .map(DbRedemptionOptionProvider::toView).toList(),
                BUNDLE.milestones().stream().filter(m -> m.getProgramKey().equals(p.getProgramKey()))
                    .map(DbRedemptionOptionProvider::toView).toList()));
        }
        return out;
    }

    public static Map<String, TransferPartnerView> partners() {
        return BUNDLE.partners().stream().collect(Collectors.toMap(p -> p.getPartnerKey(),
            p -> new TransferPartnerView(p.getPartnerKey(), p.getPartnerName(), p.getKind(), p.getUnitName(),
                p.getAssumedInrPerUnit(), p.isEstimate(), p.getValuationBasis(), p.getSourceUrl(), p.getLastReviewedAt(),
                p.isPlaceholder()),
            (a, b) -> a, LinkedHashMap::new));
    }

    public static RewardProgramView program(String key) {
        return Objects.requireNonNull(programs().get(key), key);
    }

    public static RedemptionOptionProvider provider() {
        return new RedemptionOptionProvider() {
            @Override public String sourceName() { return "seed"; }
            @Override public Collection<RewardProgramView> programs() { return SeedViews.programs().values(); }
            @Override public Collection<TransferPartnerView> partners() { return SeedViews.partners().values(); }
        };
    }
}
