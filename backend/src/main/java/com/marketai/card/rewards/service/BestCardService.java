package com.marketai.card.rewards.service;

import com.marketai.card.entity.CreditCard;
import com.marketai.card.repository.CreditCardRepository;
import com.marketai.card.rewards.api.RewardDtos.*;
import com.marketai.card.rewards.domain.ValuationMode;
import com.marketai.card.rewards.spi.*;
import com.marketai.card.rewards.valuation.*;
import com.marketai.card.service.CardCatalog;
import com.marketai.card.service.CardService;
import com.marketai.card.service.RewardLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Ranks a user's cards for one purchase by what the spend is really worth: points earned (category
 * multipliers, exclusions, monthly caps) valued through the chosen redemption mode, plus milestone
 * value and minus surcharges.
 *
 * <p>A card whose reward programme is known is valued from its earn rules and redemption routes.
 * Any other card falls back to the catalog rate it was saved with, so the ranking never drops a card.
 */
@Service
@RequiredArgsConstructor
public class BestCardService {

    /** Points batch used to price redemption fees and minimums when valuing future earn. */
    static final long REFERENCE_BATCH = 10_000;
    private static final int STALE_AFTER_DAYS = 90;

    private final CreditCardRepository cards;
    private final RewardLedgerService ledger;
    private final RewardCatalogService catalogService;
    private final RewardProgramResolver resolver;
    private final MilestoneAssembler milestones;
    private final List<CapUsageProvider> capProviders;

    public BestCardResponse rank(Long userId, BestCardRequest req) {
        return rank(userId, cards.findByUserIdOrderByCreatedAtDesc(userId), req);
    }

    public BestCardResponse rank(Long userId, List<CreditCard> userCards, BestCardRequest req) {
        ValuationMode mode = ValuationMode.parse(req.getMode());
        LocalDate date = req.getDate() != null ? req.getDate() : LocalDate.now();
        String category = resolveCategory(req.getCategory(), req.getMerchant());
        SpendContext ctx = new SpendContext(req.getAmount(), category, req.getMerchant(), req.getMcc(),
            req.getOnline(), date, null);
        RewardCatalog catalog = catalogService.load();

        List<CardRanking> rows = new ArrayList<>();
        for (CreditCard card : userCards) {
            rows.add(evaluate(userId, card, ctx, catalog, mode, req.getGoal(), req.getPartnerValues()));
        }
        rows.sort(Comparator
            .comparing(CardRanking::eligible).reversed()
            .thenComparing(CardRanking::netValue, Comparator.reverseOrder())
            .thenComparing(CardRanking::cashFloorValue, Comparator.reverseOrder()));
        List<CardRanking> ranked = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            CardRanking r = rows.get(i);
            ranked.add(withRank(r, i + 1, i == 0 && r.eligible()));
        }
        return new BestCardResponse(mode.name(), req.getGoal(), req.getAmount(), category, date, ranked,
            assumptions(mode), catalog.partners());
    }

    private CardRanking evaluate(Long userId, CreditCard card, SpendContext ctx, RewardCatalog catalog,
                                 ValuationMode mode, String goal, Map<String, BigDecimal> partnerValues) {
        String network = card.getNetwork() != null ? card.getNetwork() : "";
        String ineligible = CardService.checkEligibility(network, ctx.category(), ctx.merchant());
        int balance = ledger.getBalance(card.getId(), card.getPointsBalance());
        Optional<RewardProgramResolver.Match> match = resolver.resolve(catalog, userId, card);

        if (match.isEmpty() || (!match.get().program().hasEarnRules() && match.get().program().options().isEmpty())) {
            return catalogFallback(card, ctx, ineligible, balance);
        }
        RewardProgramView program = match.get().program();
        List<String> caveats = new ArrayList<>();
        if (match.get().variantAssumed()) {
            caveats.add("Card variant not confirmed: valued as " + program.programName()
                + (match.get().alternatives().isEmpty() ? "" : " (the least valuable of " + String.join(", ", match.get().alternatives()) + ")")
                + ". Confirm your variant to remove this assumption.");
        }

        Map<String, Long> capUsed = capUsage(userId, card, program, ctx.date());
        EarnResult earn;
        boolean pointsEstimated = false;
        if (program.hasEarnRules()) {
            earn = EarnCalculator.compute(program.earnRules(), ctx, capUsed);
        } else {
            BigDecimal pv = card.getPointValue() != null && card.getPointValue().signum() > 0
                ? card.getPointValue() : new BigDecimal("0.25");
            BigDecimal rate = catalogRate(card, ctx);
            long pts = ctx.amount().multiply(rate).divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP)
                .divide(pv, 0, RoundingMode.FLOOR).longValue();
            earn = new EarnResult(pts, pts, null, "Catalog rate " + rate.stripTrailingZeros().toPlainString() + "%",
                false, null, false, null, BigDecimal.ZERO, List.of(),
                List.of("No earn table is stored for this programme; points are estimated from the card's catalog rate."));
            pointsEstimated = true;
        }

        PointValuation valuation = PointValuator.value(program, catalog.partners(), partnerValues,
            Math.max(REFERENCE_BATCH, (long) balance + earn.points()), mode, goal, true);

        BigDecimal points = BigDecimal.valueOf(earn.points());
        BigDecimal rewardValue = valueOf(points, valuation.chosen());
        BigDecimal cashFloor = valueOf(points, valuation.cashFloor());
        BigDecimal bestAvail = valueOf(points, valuation.best());
        if (valuation.chosen() == null && earn.points() > 0) {
            BigDecimal pv = card.getPointValue() != null ? card.getPointValue() : BigDecimal.ZERO;
            rewardValue = points.multiply(pv);
            cashFloor = rewardValue;
            bestAvail = rewardValue;
            caveats.add("No redemption route with a stated value is stored; using the card's saved point value of ₹"
                + pv.stripTrailingZeros().toPlainString() + ".");
        }
        MilestoneAssembler.Result ms = milestones.assemble(userId, card.getId(), program.programKey(),
            match.get().variantAssumed(), ctx.date(),
            valuation, mode, ctx);
        BigDecimal milestone = ms.countedValue();
        BigDecimal surcharge = earn.surchargeInr() == null ? BigDecimal.ZERO : earn.surchargeInr();
        BigDecimal net = rewardValue.add(milestone).subtract(surcharge).setScale(2, RoundingMode.HALF_UP);
        BigDecimal floorNet = cashFloor.add(milestone).subtract(surcharge).setScale(2, RoundingMode.HALF_UP);

        if (earn.excluded()) caveats.add("Earns no points here: " + earn.exclusionReason());
        if (earn.capReached()) caveats.add("The monthly cap on this rule clips the points earned.");
        if (earn.capRemainingAfter() != null && !capsTracked(userId, card, ctx.date())) {
            caveats.add("This rule has a monthly cap and no recent transactions are recorded for this card, so its headroom is assumed untouched.");
        }
        if (surcharge.signum() > 0) caveats.add("A fee of ₹" + surcharge.setScale(2, RoundingMode.HALF_UP).toPlainString() + " (incl. GST) applies to this kind of spend.");
        if (!earn.unverified().isEmpty()) caveats.add("Earn rate not confirmed on an official source: " + String.join(", ", earn.unverified()) + ".");
        caveats.addAll(earn.notes());
        caveats.addAll(valuation.caveats());
        caveats.addAll(ms.caveats());
        if (valuation.chosen() != null && valuation.chosen().status() != null
            && valuation.chosen().status() != com.marketai.card.rewards.domain.RewardDataStatus.VERIFIED) {
            caveats.add(valuation.chosen().label() + " is rated " + valuation.chosen().status().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                + "; the issuer's pages do not fully confirm the rate.");
        }
        if (valuation.chosen() != null && valuation.chosen().fee() != null && valuation.chosen().fee().signum() > 0) {
            caveats.add("Redemption fees are spread over a reference batch of " + REFERENCE_BATCH + " points.");
        }
        staleness(program, caveats);
        if (pointsEstimated) caveats.add("Points are estimated, not computed from the issuer's earn table.");

        BigDecimal amount = ctx.amount();
        return new CardRanking(null, false, card.getId(), card.getName(), card.getIssuer(), card.getNetwork(),
            card.getLastFour(), ineligible == null, ineligible, program.programKey(), program.programName(),
            program.currencyName(), "PROGRAM", earn.points(), pointsEstimated, earn.ruleLabel(),
            scale(rewardValue), scale(cashFloor), scale(bestAvail), scale(milestone), scale(surcharge), net,
            pct(net, amount), pct(floorNet, amount), RouteDescriber.route(valuation.chosen()),
            RouteDescriber.route(valuation.cashFloor()), RouteDescriber.route(valuation.best()),
            match.get().variantAssumed(), match.get().alternatives(), balance, dedupe(caveats), ms.milestones());
    }

    private CardRanking catalogFallback(CreditCard card, SpendContext ctx, String ineligible, int balance) {
        BigDecimal rate = catalogRate(card, ctx);
        BigDecimal reward = ctx.amount().multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        List<String> caveats = new ArrayList<>();
        caveats.add("This card's reward programme is not in the valuation data, so its saved reward rate of "
            + rate.stripTrailingZeros().toPlainString() + "% is used as is.");
        Optional<CardCatalog.CatalogCard> cat = CardCatalog.byName(card.getName());
        if (cat.isPresent() && cat.get().monthlyCashbackCap != null) {
            BigDecimal headroom = cat.get().monthlyCashbackCap
                .subtract(ledger.earnedValueInMonth(card.getId(), ctx.date())).max(BigDecimal.ZERO);
            if (reward.compareTo(headroom) > 0) {
                reward = headroom;
                caveats.add("Limited by the monthly cap on this card.");
            }
        }
        return new CardRanking(null, false, card.getId(), card.getName(), card.getIssuer(), card.getNetwork(),
            card.getLastFour(), ineligible == null, ineligible, null, null, null, "CATALOG_RATE", null, false,
            "Saved reward rate", scale(reward), scale(reward), scale(reward), BigDecimal.ZERO, BigDecimal.ZERO,
            scale(reward), pct(reward, ctx.amount()), pct(reward, ctx.amount()), null, null, null,
            false, List.of(), balance, caveats, List.of());
    }

    private BigDecimal catalogRate(CreditCard card, SpendContext ctx) {
        BigDecimal rate = card.getRewardRates() == null ? BigDecimal.ONE
            : card.getRewardRates().getOrDefault(ctx.category(), card.getRewardRates().getOrDefault("Other", BigDecimal.ONE));
        if (ctx.merchant() != null && !ctx.merchant().isBlank()) {
            Optional<CardCatalog.CatalogCard> cat = CardCatalog.byName(card.getName());
            if (cat.isPresent() && cat.get().merchantBonusRates != null) {
                String ml = ctx.merchant().toLowerCase(Locale.ROOT);
                for (Map.Entry<String, BigDecimal> e : cat.get().merchantBonusRates.entrySet()) {
                    if (ml.contains(e.getKey())) {
                        if (e.getValue().compareTo(rate) > 0) rate = e.getValue();
                        break;
                    }
                }
            }
        }
        return rate;
    }

    private Map<String, Long> capUsage(Long userId, CreditCard card, RewardProgramView program, LocalDate on) {
        Map<String, Long> used = new HashMap<>();
        for (CapUsageProvider p : capProviders) {
            p.pointsUsedThisMonth(userId, card.getId(), program.programKey(), on)
                .forEach((k, v) -> used.merge(k, v, Math::max));
        }
        return used;
    }

    private boolean capsTracked(Long userId, CreditCard card, LocalDate on) {
        for (CapUsageProvider p : capProviders) if (p.tracked(userId, card.getId(), on)) return true;
        return false;
    }

    private static void staleness(RewardProgramView program, List<String> caveats) {
        if (program.lastVerifiedAt() == null) return;
        long days = ChronoUnit.DAYS.between(program.lastVerifiedAt(), LocalDate.now());
        if (days > STALE_AFTER_DAYS) {
            caveats.add("Terms last checked on " + program.lastVerifiedAt() + " (" + days + " days ago); issuers change reward rates often.");
        }
    }

    private static List<String> assumptions(ValuationMode mode) {
        List<String> a = new ArrayList<>();
        a.add(switch (mode) {
            case CASH_FLOOR -> "Cash floor: only routes that pay money against your bill are counted. Nothing here depends on a trip or a purchase.";
            case USER_GOAL -> "Your goal decides the route; where a card has none, its cash value is shown.";
            default -> "Best available: the highest-value route per card, including airline transfers at assumed rupee-per-mile values.";
        });
        a.add("Transfer-partner values are estimates, not issuer figures. Edit them to match what you would actually redeem.");
        a.add("Milestone value is added only when this purchase alone would complete a verified milestone you have not reached yet, and is conditional on claiming the reward.");
        return a;
    }

    private static String resolveCategory(String category, String merchant) {
        String cat = category == null || category.isBlank() ? "Other" : category;
        if (merchant != null && !merchant.isBlank() && "Other".equals(cat)) {
            String inferred = CardCatalog.merchantToCategory(merchant);
            if (inferred != null) cat = inferred;
        }
        return cat;
    }

    private static BigDecimal valueOf(BigDecimal points, RedemptionQuote q) {
        return q == null ? BigDecimal.ZERO : points.multiply(q.netPerPoint());
    }

    private static BigDecimal scale(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP); }

    private static BigDecimal pct(BigDecimal value, BigDecimal amount) {
        if (amount == null || amount.signum() == 0) return BigDecimal.ZERO;
        return value.multiply(BigDecimal.valueOf(100)).divide(amount, 2, RoundingMode.HALF_UP);
    }

    private static List<String> dedupe(List<String> in) {
        return new ArrayList<>(new LinkedHashSet<>(in));
    }

    private static CardRanking withRank(CardRanking r, int rank, boolean best) {
        return new CardRanking(rank, best, r.cardId(), r.cardName(), r.issuer(), r.network(), r.lastFour(),
            r.eligible(), r.ineligibilityNote(), r.programKey(), r.programName(), r.currencyName(),
            r.valuationBasis(), r.pointsEarned(), r.pointsEstimated(), r.earnRule(), r.rewardValue(),
            r.cashFloorValue(), r.bestAvailableValue(), r.milestoneValue(), r.surcharge(), r.netValue(),
            r.effectivePct(), r.cashFloorPct(), r.route(), r.cashFloorRoute(), r.bestRoute(), r.variantAssumed(),
            r.alternativeVariants(), r.currentBalance(), r.caveats(), r.milestones());
    }
}
