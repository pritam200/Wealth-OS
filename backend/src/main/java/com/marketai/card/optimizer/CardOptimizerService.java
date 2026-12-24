package com.marketai.card.optimizer;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.service.RewardCatalog;
import com.marketai.card.rewards.service.RewardCatalogService;
import com.marketai.card.rewards.service.RewardProgramResolver;
import com.marketai.card.rewards.domain.MilestoneKind;
import com.marketai.card.rewards.domain.RewardDataStatus;
import com.marketai.card.rewards.domain.WindowKind;
import com.marketai.card.rewards.spi.MilestoneView;
import com.marketai.card.rewards.spi.RewardProgramView;
import com.marketai.card.service.CardCatalog;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Net-value card optimizer.
 *
 * Net Value = projected annual rewards − annual fee with 18% GST, computed against the user's OWN observed
 * spend rather than a headline rate. A new card is only ever recommended when it beats the
 * current best by more than its fee.
 *
 * Two honesty constraints shape the output:
 *
 *  - Where 12 months of history exist, the realized figure is reported instead of a
 *    projection. A projection is an estimate; a measurement is evidence, and presenting the
 *    former as the latter is how a "cancel this card" verdict ends up being wrong.
 *  - Every verdict inherits the spend profile's coverage. If only a third of spend could be
 *    categorized, the recommendation says so rather than asserting a confident rupee figure.
 */
@Service
@RequiredArgsConstructor
public class CardOptimizerService {

    private final CreditCardRepository cardRepository;
    private final SpendAggregator spendAggregator;
    private final RewardCatalogService rewardCatalog;
    private final RewardProgramResolver programResolver;

    /** Below this coverage, verdicts are advisory only. */
    private static final BigDecimal MIN_TRUSTWORTHY_COVERAGE = new BigDecimal("0.50");
    private static final BigDecimal UNCATEGORISED_WARN_PCT = new BigDecimal("15");
    static final BigDecimal GST = new BigDecimal("0.18");

    public enum Verdict { KEEP, DOWNGRADE, CANCEL, UNDERUSED, UNKNOWN }

    @Data @Builder
    public static class CardVerdict {
        private Long cardId;
        private String cardName;
        /** As saved, before GST. */
        private BigDecimal annualFee;
        /** What the verdict counts: the fee plus 18% GST. */
        private BigDecimal annualFeeWithGst;
        private BigDecimal projectedAnnualRewards;
        private BigDecimal netValue;
        private BigDecimal breakEvenSpend;
        private BigDecimal feeWaiverSpend;
        private BigDecimal feeWaiverProgress;
        private Verdict verdict;
        private String verdictBasis;
        /** ISSUER_EARN_TABLE when valued from the programme's earn rules, CATALOG_RATE otherwise. */
        private String rewardBasis;
        private List<String> notes;
        /** Null when history is shorter than 12 months — a projection is not evidence. */
        private BigDecimal rewardsRealized12m;
    }

    @Data @Builder
    public static class OptimizerResult {
        private LocalDateTime generatedAt;
        private SpendAggregator.SpendProfile spendWindow;
        private List<CardVerdict> portfolio;
        private BigDecimal totalAnnualFees;
        private BigDecimal totalProjectedRewards;
        private BigDecimal totalNetValue;
        private boolean trustworthy;
        private List<String> caveats;
        /** Share of card-addressable spend with no usable category, 0–100. */
        private BigDecimal uncategorisedPct;
        private AllocationPlan allocation;
    }

    /** Which owned card to use for each spend category, and how far that leaves each card from its thresholds. */
    @Data @Builder
    public static class AllocationPlan {
        private List<AllocationRow> rows;
        private List<ThresholdGap> thresholds;
        private BigDecimal annualValue;
        private List<String> notes;
    }

    @Data @Builder
    public static class AllocationRow {
        private String category;
        private BigDecimal annualSpend;
        private Long cardId;
        private String cardName;
        /** Null when no owned card earns anything stated on this category. */
        private BigDecimal annualValue;
        private BigDecimal effectivePct;
        /** ISSUER_EARN_TABLE or CATALOG_RATE. */
        private String basis;
        private String runnerUp;
        private BigDecimal runnerUpValue;
    }

    /** A verified milestone, fee waiver or access gate set against the spend the plan routes to its card. */
    @Data @Builder
    public static class ThresholdGap {
        private Long cardId;
        private String cardName;
        private String milestoneKey;
        private String name;
        /** MilestoneKind: SPEND_REWARD, FEE_WAIVER or ACCESS_GATE. */
        private String kind;
        private String window;
        private BigDecimal threshold;
        /** The plan's spend on this card scaled to the milestone's window. */
        private BigDecimal plannedPerWindow;
        private BigDecimal shortfall;
        private boolean reached;
        private String rewardLabel;
        private BigDecimal rewardInr;
        private String note;
    }

    /** Same net-value verdict, but for a card the user doesn't own yet — "should I get this?"
     *  answered with the same rigor as "should I keep this?", against the user's own spend. */
    @Data @Builder
    public static class ProspectiveResult {
        private LocalDateTime generatedAt;
        private SpendAggregator.SpendProfile spendWindow;
        private CardVerdict verdict;
        private boolean trustworthy;
        private List<String> caveats;
    }

    @Data @Builder
    public static class CatalogRanking {
        private LocalDateTime generatedAt;
        private SpendAggregator.SpendProfile spendWindow;
        private boolean trustworthy;
        private List<String> caveats;
        /** Catalog cards the user doesn't already own, ranked by net value against their
         *  own spend — best acquisition candidates first. */
        private List<CardVerdict> candidates;
    }

    public OptimizerResult analyse(Long userId) {
        SpendAggregator.SpendProfile spend = spendAggregator.aggregate(userId);
        List<CreditCard> cards = cardRepository.findByUserIdOrderByCreatedAtDesc(userId);
        boolean trustworthy = isTrustworthy(spend);
        List<String> caveats = buildCaveats(spend, trustworthy);

        List<CardVerdict> verdicts = new ArrayList<>();
        BigDecimal totalFees = BigDecimal.ZERO;
        BigDecimal totalRewards = BigDecimal.ZERO;
        RewardCatalog catalog = rewardCatalog.load();
        Map<Long, RewardProgramView> programs = new HashMap<>();

        for (CreditCard card : cards) {
            RewardProgramView program = programResolver.resolve(catalog, userId, card)
                .map(RewardProgramResolver.Match::program).orElse(null);
            if (program != null) programs.put(card.getId(), program);
            AnnualEarnEstimator.Estimate earn = Optional.ofNullable(program)
                .filter(RewardProgramView::hasEarnRules)
                .map(p -> AnnualEarnEstimator.estimate(p, catalog.partners(), spend.getByCategory(), LocalDate.now()))
                .orElse(null);
            CardVerdict v = evaluate(card.getId(), card.getName(), card.getAnnualFee(),
                card.getRewardRates(), waiverSpend(card.getName()), earn, spend, trustworthy);
            verdicts.add(v);
            totalFees = totalFees.add(nz(v.getProjectedAnnualRewards()).subtract(nz(v.getNetValue())));
            totalRewards = totalRewards.add(nz(v.getProjectedAnnualRewards()));
        }
        verdicts.sort(Comparator.comparing(
            (CardVerdict v) -> nz(v.getNetValue())).reversed());

        BigDecimal uncategorised = uncategorisedPct(spend);
        if (spend.getObservedSpend() != null && spend.getObservedSpend().signum() > 0
            && uncategorised.compareTo(UNCATEGORISED_WARN_PCT) > 0) {
            caveats.add(0, uncategorised.setScale(0, RoundingMode.HALF_UP) + "% of your card spend has no category, so "
                + "it is left out of every card's rewards below. Categorise it in Expenses to make these figures complete.");
        }

        return OptimizerResult.builder()
            .generatedAt(LocalDateTime.now())
            .spendWindow(spend)
            .portfolio(verdicts)
            .totalAnnualFees(totalFees.setScale(2, RoundingMode.HALF_UP))
            .totalProjectedRewards(totalRewards.setScale(2, RoundingMode.HALF_UP))
            .totalNetValue(totalRewards.subtract(totalFees).setScale(2, RoundingMode.HALF_UP))
            .trustworthy(trustworthy)
            .caveats(caveats)
            .uncategorisedPct(uncategorised)
            .allocation(allocate(cards, programs, catalog, spend))
            .build();
    }

    static BigDecimal uncategorisedPct(SpendAggregator.SpendProfile spend) {
        if (spend.getCoverage() == null) return BigDecimal.ZERO;
        return BigDecimal.ONE.subtract(spend.getCoverage()).max(BigDecimal.ZERO)
            .multiply(BigDecimal.valueOf(100)).setScale(1, RoundingMode.HALF_UP);
    }

    /**
     * For each categorised spend bucket, the owned card that earns the most on it, valued the same way as
     * the verdicts (issuer earn table at the cash floor, else the saved rate). Then each card's verified
     * thresholds are set against the spend the plan sends it. Milestone rewards are not folded into the
     * per-category choice: the gaps are shown so the user can decide whether moving spend is worth it.
     */
    AllocationPlan allocate(List<CreditCard> cards, Map<Long, RewardProgramView> programs, RewardCatalog catalog,
                            SpendAggregator.SpendProfile spend) {
        List<AllocationRow> rows = new ArrayList<>();
        Map<Long, BigDecimal> perCard = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        List<String> notes = new ArrayList<>();
        LocalDate today = LocalDate.now();
        String uncategorisedLabel = com.marketai.expense.entity.ExpenseCategory.UNCATEGORIZED.getLabel();

        for (SpendAggregator.CategorySpend cs : spend.getByCategory()) {
            if (uncategorisedLabel.equals(cs.getCategory()) || nz(cs.getProjectedAnnual()).signum() <= 0) continue;
            CreditCard best = null, second = null;
            BigDecimal bestValue = null, secondValue = null;
            String bestBasis = null;
            for (CreditCard card : cards) {
                RewardProgramView p = programs.get(card.getId());
                BigDecimal value;
                String basis;
                if (p != null && p.hasEarnRules()) {
                    AnnualEarnEstimator.Estimate e = AnnualEarnEstimator.estimate(p, catalog.partners(), List.of(cs), today);
                    value = e.value() == null ? null : e.value().subtract(nz(e.surcharge()));
                    basis = "ISSUER_EARN_TABLE";
                } else {
                    BigDecimal rate = card.getRewardRates() == null ? null : card.getRewardRates().get(cs.getCategory());
                    value = rate == null ? null : cs.getProjectedAnnual().multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                    basis = "CATALOG_RATE";
                }
                if (value == null) continue;
                if (bestValue == null || value.compareTo(bestValue) > 0) {
                    second = best; secondValue = bestValue;
                    best = card; bestValue = value; bestBasis = basis;
                } else if (secondValue == null || value.compareTo(secondValue) > 0) {
                    second = card; secondValue = value;
                }
            }
            BigDecimal annual = cs.getProjectedAnnual();
            rows.add(AllocationRow.builder()
                .category(cs.getCategory()).annualSpend(annual)
                .cardId(best == null ? null : best.getId()).cardName(best == null ? null : best.getName())
                .annualValue(bestValue == null ? null : bestValue.setScale(2, RoundingMode.HALF_UP))
                .effectivePct(bestValue == null ? null : bestValue.multiply(BigDecimal.valueOf(100)).divide(annual, 2, RoundingMode.HALF_UP))
                .basis(bestBasis)
                .runnerUp(second == null ? null : second.getName())
                .runnerUpValue(secondValue == null ? null : secondValue.setScale(2, RoundingMode.HALF_UP))
                .build());
            if (best != null) {
                perCard.merge(best.getId(), annual, BigDecimal::add);
                total = total.add(bestValue);
            } else {
                notes.add("No card you hold has a stated reward for " + cs.getCategory() + "; it is left unassigned.");
            }
        }

        List<ThresholdGap> gaps = new ArrayList<>();
        for (CreditCard card : cards) {
            RewardProgramView p = programs.get(card.getId());
            if (p == null) continue;
            BigDecimal annual = perCard.getOrDefault(card.getId(), BigDecimal.ZERO);
            for (MilestoneView m : p.milestones()) {
                if (m.status() != RewardDataStatus.VERIFIED || m.thresholdInr() == null || !m.effectiveOn(today)) continue;
                if (m.kind() == MilestoneKind.WELCOME) continue;
                Integer perYear = windowsPerYear(m.windowKind());
                if (perYear == null) continue;
                BigDecimal planned = annual.divide(BigDecimal.valueOf(perYear), 2, RoundingMode.HALF_UP);
                BigDecimal shortfall = m.thresholdInr().subtract(planned).max(BigDecimal.ZERO);
                gaps.add(ThresholdGap.builder()
                    .cardId(card.getId()).cardName(card.getName()).milestoneKey(m.milestoneKey()).name(m.name())
                    .kind(m.kind().name()).window(m.windowKind().name()).threshold(m.thresholdInr())
                    .plannedPerWindow(planned).shortfall(shortfall).reached(shortfall.signum() == 0)
                    .rewardLabel(m.rewardLabel()).rewardInr(m.rewardInr())
                    .note(shortfall.signum() == 0 ? "Reached on the plan's spend."
                        : "₹" + shortfall.setScale(0, RoundingMode.HALF_UP).toPlainString() + " short per "
                          + windowWord(m.windowKind()) + "; moving that much from another card would reach it.")
                    .build());
            }
        }
        if (!gaps.isEmpty()) {
            notes.add("Thresholds assume spend is even through the year; a quarter or month can fall short even when the yearly total is enough.");
        }
        return AllocationPlan.builder().rows(rows).thresholds(gaps)
            .annualValue(total.setScale(2, RoundingMode.HALF_UP)).notes(notes).build();
    }

    static Integer windowsPerYear(WindowKind w) {
        return switch (w) {
            case CALENDAR_MONTH, STATEMENT_CYCLE -> 12;
            case CALENDAR_QUARTER, OFFSET_QUARTER -> 4;
            case CARD_YEAR -> 1;
            case DAYS_FROM_ISSUE -> null;
        };
    }

    private static String windowWord(WindowKind w) {
        return switch (w) {
            case CALENDAR_MONTH, STATEMENT_CYCLE -> "month";
            case CALENDAR_QUARTER, OFFSET_QUARTER -> "quarter";
            default -> "year";
        };
    }

    /** Net-value verdict for one specific catalog card the user doesn't own, using the exact
     *  same math as {@link #analyse}. */
    public ProspectiveResult analyseCatalogCard(Long userId, String catalogName) {
        CardCatalog.CatalogCard cat = CardCatalog.byName(catalogName)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown card: " + catalogName));
        SpendAggregator.SpendProfile spend = spendAggregator.aggregate(userId);
        boolean trustworthy = isTrustworthy(spend);
        List<String> caveats = buildCaveats(spend, trustworthy);

        CardVerdict verdict = evaluate(null, cat.name, cat.annualFee, cat.rewardRates, cat.annualFeeWaiverSpend,
            null, spend, trustworthy);
        return ProspectiveResult.builder()
            .generatedAt(LocalDateTime.now())
            .spendWindow(spend)
            .verdict(verdict)
            .trustworthy(trustworthy)
            .caveats(caveats)
            .build();
    }

    /** Ranks every catalog card the user doesn't already own by projected net value against
     *  their own spend — the "which new card is actually worth getting" answer, using the same
     *  rigor as the owned-card KEEP/CANCEL verdicts rather than the cruder headline-rate
     *  fallback in {@code CardService.recommend()} for users with no saved cards. */
    public CatalogRanking analyseAllCatalogCards(Long userId) {
        List<CreditCard> owned = cardRepository.findByUserIdOrderByCreatedAtDesc(userId);
        Set<String> ownedNames = owned.stream()
            .map(c -> c.getName().toLowerCase()).collect(Collectors.toSet());

        SpendAggregator.SpendProfile spend = spendAggregator.aggregate(userId);
        boolean trustworthy = isTrustworthy(spend);
        List<String> caveats = buildCaveats(spend, trustworthy);

        List<CardVerdict> candidates = CardCatalog.CARDS.stream()
            .filter(c -> !ownedNames.contains(c.name.toLowerCase()))
            .map(c -> evaluate(null, c.name, c.annualFee, c.rewardRates, c.annualFeeWaiverSpend, null, spend, trustworthy))
            .sorted(Comparator.comparing((CardVerdict v) -> nz(v.getNetValue())).reversed())
            .collect(Collectors.toList());

        return CatalogRanking.builder()
            .generatedAt(LocalDateTime.now())
            .spendWindow(spend)
            .trustworthy(trustworthy)
            .caveats(caveats)
            .candidates(candidates)
            .build();
    }

    private boolean isTrustworthy(SpendAggregator.SpendProfile spend) {
        return spend.getCoverage().compareTo(MIN_TRUSTWORTHY_COVERAGE) >= 0
            && spend.getObservedSpend().compareTo(BigDecimal.ZERO) > 0;
    }

    private List<String> buildCaveats(SpendAggregator.SpendProfile spend, boolean trustworthy) {
        List<String> caveats = new ArrayList<>();
        caveats.add(spend.getNote());
        if (!trustworthy) {
            caveats.add("Verdicts below are directional only — there isn't enough categorized "
                      + "spend to justify cancelling, keeping, or acquiring a card on these numbers alone.");
        }
        // Reward terms in this app come from a hand-maintained catalog. Indian issuers devalue
        // frequently, so a net-value figure without this caveat would read as more
        // authoritative than its inputs support.
        caveats.add("Reward rates come from a manually maintained catalog; verify against the "
                  + "issuer's current terms before acting on this.");
        return caveats;
    }

    private static BigDecimal waiverSpend(String cardName) {
        return CardCatalog.byName(cardName).map(c -> c.annualFeeWaiverSpend).orElse(null);
    }

    /**
     * @param cardId        null for a prospective (not-yet-owned) catalog card
     * @param feeWaiverSpend annual spend at which the issuer waives the fee; null when there is no waiver
     * @param earn          the year valued through the issuer earn table; null to use catalog rates
     */
    private CardVerdict evaluate(Long cardId, String cardName, BigDecimal annualFee,
                                 Map<String, BigDecimal> rewardRates, BigDecimal feeWaiverSpend,
                                 AnnualEarnEstimator.Estimate earn,
                                 SpendAggregator.SpendProfile spend, boolean trustworthy) {
        // Issuers quote the fee before GST and bill 18% on top of it.
        BigDecimal fee = nz(annualFee).multiply(BigDecimal.ONE.add(GST)).setScale(2, RoundingMode.HALF_UP);
        Map<String, BigDecimal> rates = rewardRates == null
            ? Collections.emptyMap() : rewardRates;
        List<String> notes = new ArrayList<>();

        // Rewards are computed per category against this card's own rate for that category,
        // which is the point: a travel card looks strong only if the user actually travels.
        BigDecimal projected = BigDecimal.ZERO;
        BigDecimal bestRate = BigDecimal.ZERO;
        BigDecimal annualSpend = BigDecimal.ZERO;
        for (SpendAggregator.CategorySpend cs : spend.getByCategory()) {
            annualSpend = annualSpend.add(nz(cs.getProjectedAnnual()));
            BigDecimal rate = rates.get(cs.getCategory());
            if (rate == null) continue;
            projected = projected.add(
                cs.getProjectedAnnual().multiply(rate).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP));
            if (rate.compareTo(bestRate) > 0) bestRate = rate;
        }
        String rewardBasis = "CATALOG_RATE";
        if (earn != null && earn.value() != null) {
            projected = earn.value().subtract(earn.surcharge());
            rewardBasis = "ISSUER_EARN_TABLE";
            notes.addAll(earn.notes());
        } else if (earn != null) {
            notes.addAll(earn.notes());
            notes.add("Rewards below use the card's catalog rates instead.");
        }
        projected = projected.setScale(2, RoundingMode.HALF_UP);

        // The optimizer already assumes all categorized spend goes through the card being judged,
        // so the same spend decides whether the issuer's fee waiver is reached.
        BigDecimal feeCharged = fee;
        BigDecimal waiverProgress = null;
        boolean waived = false;
        if (feeWaiverSpend != null && feeWaiverSpend.signum() > 0 && fee.signum() > 0) {
            waiverProgress = annualSpend.divide(feeWaiverSpend, 4, RoundingMode.HALF_UP).min(BigDecimal.ONE);
            if (annualSpend.compareTo(feeWaiverSpend) >= 0) {
                waived = true;
                feeCharged = BigDecimal.ZERO;
                notes.add(String.format("Your projected spend of %s reaches the %s fee-waiver threshold, so the %s fee (incl. GST) is not counted.",
                    annualSpend.setScale(0, RoundingMode.HALF_UP), feeWaiverSpend.setScale(0, RoundingMode.HALF_UP), fee));
            }
        }
        BigDecimal netValue = projected.subtract(feeCharged).setScale(2, RoundingMode.HALF_UP);

        BigDecimal breakEven = (fee.compareTo(BigDecimal.ZERO) > 0 && bestRate.compareTo(BigDecimal.ZERO) > 0)
            ? fee.multiply(new BigDecimal("100")).divide(bestRate, 2, RoundingMode.HALF_UP)
            : null;

        Verdict verdict;
        String basis;
        if (!trustworthy) {
            verdict = Verdict.UNKNOWN;
            basis = "Not enough categorized spend to judge this card.";
        } else if (fee.compareTo(BigDecimal.ZERO) == 0) {
            verdict = Verdict.KEEP;
            basis = "No annual fee — every reward earned is net gain.";
        } else if (waived) {
            verdict = Verdict.KEEP;
            basis = String.format("Fee waived at your spend level; projected rewards %s are net gain.", projected);
        } else if (netValue.compareTo(BigDecimal.ZERO) > 0) {
            verdict = Verdict.KEEP;
            basis = String.format("Projected rewards %s exceed the %s fee (incl. GST) by %s.", projected, fee, netValue);
        } else if (bestRate.compareTo(BigDecimal.ZERO) == 0 && !"ISSUER_EARN_TABLE".equals(rewardBasis)) {
            verdict = Verdict.CANCEL;
            basis = String.format("Fee of %s (incl. GST) with no reward rate matching your spend categories.", fee);
        } else if (projected.compareTo(BigDecimal.ZERO) == 0) {
            verdict = Verdict.UNDERUSED;
            basis = String.format("Fee of %s (incl. GST) and no spend in this card's rewarded categories.", fee);
        } else {
            verdict = Verdict.DOWNGRADE;
            basis = String.format("Fee %s (incl. GST) exceeds projected rewards %s — %s net negative. "
                + "Ask the issuer about a no-fee variant before cancelling.", fee, projected, netValue.abs());
        }

        return CardVerdict.builder()
            .cardId(cardId)
            .cardName(cardName)
            .annualFee(nz(annualFee))
            .annualFeeWithGst(fee)
            .projectedAnnualRewards(projected)
            .netValue(netValue)
            .breakEvenSpend(breakEven)
            .feeWaiverSpend(feeWaiverSpend)
            .feeWaiverProgress(waiverProgress)
            .verdict(verdict)
            .verdictBasis(basis)
            .rewardBasis(rewardBasis)
            .notes(notes)
            // Null on purpose: the ledger does not yet carry 12 months of per-card reward
            // history, and a projection reported in this field would look like a measurement.
            .rewardsRealized12m(null)
            .build();
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
