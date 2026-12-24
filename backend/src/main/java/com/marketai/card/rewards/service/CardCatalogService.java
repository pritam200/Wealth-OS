package com.marketai.card.rewards.service;

import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.CardBenefit;
import com.marketai.card.benefits.domain.CardBenefitVersion;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProductResolver;
import com.marketai.card.benefits.product.ProductResolution;
import com.marketai.card.benefits.repo.CardBenefitRepository;
import com.marketai.card.benefits.repo.CardBenefitVersionRepository;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.rewards.domain.*;
import com.marketai.card.rewards.spi.EarnRuleView;
import com.marketai.card.rewards.spi.MilestoneView;
import com.marketai.card.rewards.spi.RedemptionOptionView;
import com.marketai.card.rewards.spi.RewardProgramView;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Everything stored about one card, sorted into the six buckets a benefits review works through. Curated
 * terms (earn rules, milestones, perks, charges, redemption routes) and what the benefits refresh read
 * from the issuer's pages sit side by side; each row carries its source, the date it was checked and
 * whether it is verified. Nothing here is computed or filled in.
 */
@Service
@RequiredArgsConstructor
public class CardCatalogService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int CHANGELOG_LIMIT = 50;

    private final CreditCardRepository cards;
    private final RewardCatalogService catalogService;
    private final RewardProgramResolver programResolver;
    private final CardProductResolver productResolver;
    private final CardBenefitRepository benefits;
    private final CardBenefitVersionRepository versions;
    private final CardTermsService terms;

    @Transactional(readOnly = true)
    public CardCatalogResponse catalog(Long userId, Long cardId) {
        CreditCard card = cards.findByIdAndUserId(cardId, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Optional<RewardProgramResolver.Match> match = programResolver.resolve(catalogService.load(), userId, card);
        ProductResolution product = productResolver.resolve(card);
        List<CardBenefit> pipeline = product.supported()
            ? benefits.findByProductKeyInOrderByProductKeyAscBenefitCategoryAscBenefitNameAsc(product.productKeys())
                .stream().filter(CardBenefit::isActive).toList()
            : List.of();
        RewardProgramView program = match.map(RewardProgramResolver.Match::program).orElse(null);
        String programKey = program == null ? null : program.programKey();

        Map<String, List<CatalogRow>> rows = new LinkedHashMap<>();
        for (String b : List.of("EARN_RULES", "MILESTONES_WAIVERS", "ACCESS_PERKS", "ACTION_TRIGGERED_PERKS",
            "REDEMPTION_ROUTES", "FRICTION_COSTS")) rows.put(b, new ArrayList<>());

        if (program != null) {
            for (EarnRuleView r : program.earnRules() == null ? List.<EarnRuleView>of() : program.earnRules()) {
                rows.get("EARN_RULES").add(earnRow(r, program.lastVerifiedAt()));
            }
            for (MilestoneView m : program.milestones()) {
                String bucket = m.kind() == MilestoneKind.ACCESS_GATE ? "ACCESS_PERKS" : "MILESTONES_WAIVERS";
                rows.get(bucket).add(milestoneRow(m));
            }
            for (RedemptionOptionView o : program.options() == null ? List.<RedemptionOptionView>of() : program.options()) {
                rows.get("REDEMPTION_ROUTES").add(optionRow(o));
            }
        }
        for (ActionPerk p : terms.perks(programKey)) rows.get("ACTION_TRIGGERED_PERKS").add(perkRow(p));
        for (FrictionCharge c : terms.charges(programKey)) rows.get("FRICTION_COSTS").add(chargeRow(c));
        for (CardBenefit b : pipeline) rows.get(bucketOf(b.getBenefitCategory())).add(benefitRow(b));

        List<CatalogBucket> buckets = new ArrayList<>();
        rows.forEach((k, list) -> buckets.add(new CatalogBucket(k, label(k), list,
            (int) list.stream().filter(r -> "VERIFIED".equals(r.status())).count(),
            (int) list.stream().filter(r -> !"VERIFIED".equals(r.status())).count())));

        List<CatalogChange> changelog = new ArrayList<>();
        if (programKey != null) {
            for (CardTermsSeedData.IssuerChange c : CardTermsSeedData.issuerChanges()) {
                if (!c.programKey().equals(programKey)) continue;
                changelog.add(new CatalogChange(c.effective(), c.kind(), c.title(), c.detail(), status(c.status()),
                    c.sourceUrl(), true));
            }
        }
        if (product.supported()) {
            for (CardBenefitVersion v : versions.findByProductKeyInOrderByCreatedAtDesc(product.productKeys(),
                PageRequest.of(0, CHANGELOG_LIMIT))) {
                changelog.add(new CatalogChange(v.getCreatedAt() == null ? null : v.getCreatedAt().atZone(IST).toLocalDate(),
                    v.getChangeType().name(), v.getBenefitName(), v.getChangedFieldsJson(), null, v.getSourceUrl(), v.isMaterial()));
            }
        }
        changelog.sort(Comparator.comparing(CatalogChange::date, Comparator.nullsLast(Comparator.reverseOrder())));

        List<String> notes = new ArrayList<>();
        if (program == null) notes.add("No curated reward terms are stored for this card, so earn, milestone and redemption rows are missing.");
        if (!product.supported()) notes.add("This card is not matched to an issuer product, so nothing from the benefits refresh is shown.");
        if (match.isPresent() && match.get().variantAssumed()) {
            notes.add("Card variant not confirmed; terms shown are for " + program.programName() + ".");
        }
        notes.add("Only verified rows feed the rankings; partial and pending rows are shown for review only.");
        return new CardCatalogResponse(card.getId(), card.getName(), programKey, program == null ? null : program.programName(),
            product.productKeys(), match.map(RewardProgramResolver.Match::variantAssumed).orElse(false),
            buckets, changelog, notes);
    }

    static String bucketOf(BenefitCategory c) {
        return switch (c) {
            case REWARDS -> "EARN_RULES";
            case WELCOME, MILESTONE, FEE_AND_RENEWAL -> "MILESTONES_WAIVERS";
            case CHARGES -> "FRICTION_COSTS";
            default -> "ACCESS_PERKS";
        };
    }

    static String label(String bucket) {
        return switch (bucket) {
            case "EARN_RULES" -> "Earn rules";
            case "MILESTONES_WAIVERS" -> "Milestones and fee waivers";
            case "ACCESS_PERKS" -> "Access perks";
            case "ACTION_TRIGGERED_PERKS" -> "Perks you must trigger";
            case "REDEMPTION_ROUTES" -> "Redemption routes";
            default -> "Fees and friction costs";
        };
    }

    static String status(RewardDataStatus s) {
        if (s == null) return "PENDING_VERIFICATION";
        return switch (s) {
            case VERIFIED -> "VERIFIED";
            case PARTIAL -> "PARTIAL";
            case UNVERIFIED -> "PENDING_VERIFICATION";
            case NOT_FOUND_ON_OFFICIAL_SOURCE -> "NOT_FOUND";
        };
    }

    static String status(VerificationStatus s) {
        if (s == null) return "PENDING_VERIFICATION";
        return switch (s) {
            case VERIFIED -> "VERIFIED";
            case PARTIAL -> "PARTIAL";
            case UNVERIFIED -> "PENDING_VERIFICATION";
            case DISCONTINUED -> "DISCONTINUED";
        };
    }

    private static CatalogRow earnRow(EarnRuleView r, LocalDate programVerified) {
        StringBuilder d = new StringBuilder();
        if (r.kind() == RuleKind.EXCLUDED) {
            d.append("No points");
        } else if (r.pointsPerBlock() != null && r.blockAmount() != null) {
            d.append(plain(r.pointsPerBlock())).append(" points per ₹").append(plain(r.blockAmount()));
        } else {
            d.append("Rate not stated");
        }
        List<String> on = new ArrayList<>();
        if (notBlank(r.category())) on.add(r.category());
        if (notBlank(r.merchantKeywords())) on.add(r.merchantKeywords());
        if (notBlank(r.mccRanges())) on.add("MCC " + r.mccRanges());
        if (notBlank(r.channel())) on.add(r.channel().toLowerCase(Locale.ROOT));
        if (!on.isEmpty()) d.append(" on ").append(String.join("; ", on));
        if (r.minTxnAmount() != null) d.append(". Minimum ₹").append(plain(r.minTxnAmount())).append(" a transaction");
        if (r.monthlyCapPoints() != null) {
            d.append(". Cap ").append(r.monthlyCapPoints()).append(" points a month")
                .append(r.capMode() == CapMode.BONUS_ONLY ? " on the bonus above base" : "");
        }
        if (r.surchargePct() != null && r.surchargePct().signum() > 0) d.append(". Fee ").append(plain(r.surchargePct())).append("%");
        return new CatalogRow(r.ruleKey(), r.label(), d.toString(), status(r.status()),
            r.monthlyCapPoints() != null ? "CALENDAR_MONTH" : "PER_TRANSACTION", r.sourceUrl(), programVerified,
            r.effectiveFrom(), r.effectiveTo(), "TERMS", r.notes());
    }

    private static CatalogRow milestoneRow(MilestoneView m) {
        StringBuilder d = new StringBuilder();
        if (m.thresholdInr() != null) d.append("Spend ₹").append(plain(m.thresholdInr()));
        if (m.windowDays() != null && m.windowKind() == WindowKind.DAYS_FROM_ISSUE) d.append(" in ").append(m.windowDays()).append(" days");
        if (notBlank(m.rewardLabel())) d.append(d.isEmpty() ? "" : " → ").append(m.rewardLabel());
        if (m.rewardInr() != null) d.append(" (₹").append(plain(m.rewardInr())).append(m.rewardIsCash() ? ", cash" : ", non-cash").append(")");
        return new CatalogRow(m.milestoneKey(), m.name(), d.toString(), status(m.status()), m.windowKind().name(),
            m.sourceUrl(), m.lastVerifiedAt(), m.effectiveFrom(), m.effectiveTo(), "TERMS", m.notes());
    }

    private static CatalogRow optionRow(RedemptionOptionView o) {
        String d;
        if (o.isTransfer() && o.pointsIn() != null && o.unitsOut() != null) {
            d = plain(o.pointsIn()) + " points → " + plain(o.unitsOut()) + " " + (o.partnerKey() == null ? "units" : o.partnerKey());
        } else if (o.valuePerPoint() != null) {
            d = "₹" + plain(o.valuePerPoint()) + " a point";
        } else {
            d = "Value not stated";
        }
        if (o.maxPointsPerMonth() != null) d += ". Up to " + o.maxPointsPerMonth() + " points a month";
        if (o.feeFlat() != null && o.feeFlat().signum() > 0) d += ". Fee ₹" + plain(o.feeFlat()) + (o.feeGstRate() != null ? " + GST" : "");
        return new CatalogRow(o.optionKey(), o.label(), d, status(o.status()),
            o.maxPointsPerMonth() != null ? "CALENDAR_MONTH" : null, o.sourceUrl(), o.lastVerifiedAt(), null, null, "TERMS", o.notes());
    }

    private static CatalogRow perkRow(ActionPerk p) {
        StringBuilder d = new StringBuilder(p.getTriggerAction());
        if (p.getWindowDaysBefore() != null || p.getWindowDaysAfter() != null) {
            d.append(" Window: ").append(p.getWindowDaysBefore() == null ? 0 : p.getWindowDaysBefore()).append(" days before to ")
                .append(p.getWindowDaysAfter() == null ? 0 : p.getWindowDaysAfter()).append(" days after.");
        }
        if (p.getQuota() != null) d.append(" Quota: ").append(p.getQuota()).append(".");
        if (notBlank(p.getChoices())) d.append(" Choices: ").append(p.getChoices()).append(".");
        if (notBlank(p.getValueNote())) d.append(" Value: ").append(p.getValueNote());
        List<String> extra = new ArrayList<>();
        if (notBlank(p.getEligibleLocations())) extra.add("Where: " + p.getEligibleLocations());
        if (notBlank(p.getExclusions())) extra.add("Conditions: " + p.getExclusions());
        if (notBlank(p.getNotes())) extra.add(p.getNotes());
        return new CatalogRow(p.getPerkKey(), p.getName(), d.toString().trim(), status(p.getVerificationStatus()),
            p.getQuotaWindow() == null ? null : p.getQuotaWindow().name(), p.getSourceUrl(), p.getLastVerifiedAt(),
            p.getEffectiveFrom(), p.getEffectiveTo(), "TERMS", extra.isEmpty() ? null : String.join(" ", extra));
    }

    private static CatalogRow chargeRow(FrictionCharge c) {
        List<String> d = new ArrayList<>();
        if (c.getRatePct() != null) d.add(plain(c.getRatePct()) + "%");
        if (c.getUsdAmount() != null) d.add("$" + plain(c.getUsdAmount()));
        if (c.getMinInr() != null) d.add("minimum ₹" + plain(c.getMinInr()));
        if (c.getCapInr() != null) d.add("capped at ₹" + plain(c.getCapInr()));
        if (c.getThresholdInr() != null) {
            d.add("above ₹" + plain(c.getThresholdInr()) + ("CALENDAR_MONTH".equals(c.getThresholdBasis()) ? " a month" : " a transaction"));
        }
        String detail = (d.isEmpty() ? "Amount not stated" : String.join(", ", d)) + (c.isGstApplies() ? " + GST" : "");
        return new CatalogRow(c.getChargeKey(), c.getLabel(), detail, status(c.getVerificationStatus()),
            c.getThresholdBasis(), c.getSourceUrl(), c.getLastVerifiedAt(), c.getEffectiveFrom(), c.getEffectiveTo(),
            "TERMS", c.getNotes());
    }

    private static CatalogRow benefitRow(CardBenefit b) {
        String detail = notBlank(b.getBenefitValue()) ? b.getBenefitValue() + (notBlank(b.getBenefitDescription()) ? " — " + b.getBenefitDescription() : "")
            : b.getBenefitDescription();
        String cycle = notBlank(b.getSpendingPeriod()) ? b.getSpendingPeriod() : b.getUsageFrequency();
        List<String> notes = new ArrayList<>();
        if (notBlank(b.getMinimumSpendingRequirement())) notes.add("Spend needed: " + b.getMinimumSpendingRequirement());
        if (notBlank(b.getEligibilityRequirements())) notes.add("Eligibility: " + b.getEligibilityRequirements());
        if (notBlank(b.getRedemptionProcess())) notes.add("How to use: " + b.getRedemptionProcess());
        if (notBlank(b.getApplicableExclusions())) notes.add("Exclusions: " + b.getApplicableExclusions());
        if (notBlank(b.getConflictNote())) notes.add("Conflict: " + b.getConflictNote());
        return new CatalogRow(b.getBenefitKey(), b.getBenefitName(), detail, status(b.getVerificationStatus()), cycle,
            b.getOfficialSourceUrl(), b.getLastVerifiedAt() == null ? null : b.getLastVerifiedAt().atZone(IST).toLocalDate(),
            b.getEffectiveFrom(), b.getEffectiveTo(), "PIPELINE", notes.isEmpty() ? null : String.join(" ", notes));
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    private static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }
}
