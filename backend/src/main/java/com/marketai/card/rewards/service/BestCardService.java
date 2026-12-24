package com.marketai.card.rewards.service;

import com.marketai.card.counter.MarginalValueEngine;
import com.marketai.card.entity.CreditCard;
import com.marketai.card.route.CardNetwork;
import com.marketai.card.route.PaymentRoute;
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
    public static final long REFERENCE_BATCH = 10_000;
    private static final int STALE_AFTER_DAYS = 90;

    private final CreditCardRepository cards;
    private final RewardLedgerService ledger;
    private final RewardCatalogService catalogService;
    private final RewardProgramResolver resolver;
    private final MilestoneAssembler milestones;
    private final List<CapUsageProvider> capProviders;
    private final MarginalValueEngine valueEngine;
    private final CardTermsService terms;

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
        CardTermsService.ForeignSpend foreign = CardTermsService.ForeignSpend.parse(req.getForeignSpend());

        List<CardRanking> rows = new ArrayList<>();
        for (CreditCard card : userCards) {
            rows.add(evaluate(userId, card, ctx, req.getTxnType(), catalog, mode, req.getGoal(), req.getPartnerValues(), foreign));
        }
        rows.sort(Comparator
            .comparing(CardRanking::eligible).reversed()
            .thenComparing(CardRanking::netValue, Comparator.reverseOrder())
            .thenComparing(CardRanking::cashFloorValue, Comparator.reverseOrder()));
        List<CardRanking> ranked = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            CardRanking r = rows.get(i);
            boolean best = i == 0 && r.eligible();
            ranked.add(withRank(r, i + 1, best, best ? why(r, rows.size() > 1 ? rows.get(1) : null) : null));
        }
        List<String> assumptions = assumptions(mode);
        if (foreign != CardTermsService.ForeignSpend.NONE) {
            assumptions.add(foreign == CardTermsService.ForeignSpend.DCC
                ? "Paid in rupees to a foreign merchant (DCC): the card's DCC markup and GST are deducted where stored."
                : "Charged in a foreign currency: the card's forex markup and GST are deducted where stored.");
        }
        return new BestCardResponse(mode.name(), req.getGoal(), req.getAmount(), category, date, ranked,
            assumptions, catalog.partners());
    }

    /** One line on what separates the top card from the next; components are compared, never invented. */
    static String why(CardRanking best, CardRanking next) {
        if (next == null || !next.eligible()) {
            return next == null ? "Your only card." : "The only card that is eligible for this purchase.";
        }
        BigDecimal gap = best.netValue().subtract(next.netValue());
        if (gap.signum() == 0) return "Ties with " + next.cardName() + " at ₹" + money(best.netValue()) + "; either works.";
        List<String> parts = new ArrayList<>();
        BigDecimal rewardGap = best.rewardValue().subtract(next.rewardValue());
        if (rewardGap.signum() > 0) parts.add("₹" + money(rewardGap) + " more in rewards");
        BigDecimal msGap = best.milestoneValue().subtract(next.milestoneValue());
        if (msGap.signum() > 0) parts.add("₹" + money(msGap) + " from completing a milestone");
        BigDecimal feeGap = next.surcharge().add(next.friction()).subtract(best.surcharge().add(best.friction()));
        if (feeGap.signum() > 0) parts.add("₹" + money(feeGap) + " less in fees");
        String because = parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")";
        return "Beats " + next.cardName() + " by ₹" + money(gap) + because + ".";
    }

    private static String money(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString(); }

    private CardRanking evaluate(Long userId, CreditCard card, SpendContext ctx, String txnType, RewardCatalog catalog,
                                 ValuationMode mode, String goal, Map<String, BigDecimal> partnerValues,
                                 CardTermsService.ForeignSpend foreign) {
        String network = card.getNetwork() != null ? card.getNetwork() : "";
        String ineligible = CardService.checkEligibility(network, ctx.category(), ctx.merchant());
        Gate gate = new Gate(CardNetwork.parse(network), route(ctx.category()), ctx.mcc(), txnType, ctx.amount());
        int balance = ledger.getBalance(card.getId(), card.getPointsBalance());
        Optional<RewardProgramResolver.Match> match = resolver.resolve(catalog, userId, card);

        if (match.isEmpty() || (!match.get().program().hasEarnRules() && match.get().program().options().isEmpty())) {
            return catalogFallback(card, ctx, gate, ineligible, balance, List.of(), foreign);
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
            // Estimating points from a rupee rate needs both the rate and the card's point value;
            // with either missing the points are left out and the card says so, never guessed.
            BigDecimal pv = card.getPointValue();
            BigDecimal rate = catalogRate(card, ctx);
            if (rate == null) {
                earn = EarnResult.none("No earn table is stored for this programme and no reward rate is saved for "
                    + ctx.category() + " on this card, so its points here are not counted.");
            } else if (pv == null || pv.signum() <= 0) {
                earn = EarnResult.none("No earn table is stored for this programme and no point value is saved for "
                    + "this card, so its catalog rate cannot be turned into points. Save what a point is worth to include them.");
            } else {
                long pts = ctx.amount().multiply(rate).divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP)
                    .divide(pv, 0, RoundingMode.FLOOR).longValue();
                earn = new EarnResult(pts, pts, null, "Catalog rate " + rate.stripTrailingZeros().toPlainString() + "%",
                    false, null, false, null, BigDecimal.ZERO, List.of(),
                    List.of("No earn table is stored for this programme; points are estimated from the card's catalog rate."));
                pointsEstimated = true;
            }
        }

        PointValuation valuation = PointValuator.value(program, catalog.partners(), partnerValues,
            Math.max(REFERENCE_BATCH, (long) balance + earn.points()), mode, goal, true);

        BigDecimal points = BigDecimal.valueOf(earn.points());
        BigDecimal rewardValue = valueOf(points, valuation.chosen());
        BigDecimal cashFloor = valueOf(points, valuation.cashFloor());
        BigDecimal bestAvail = valueOf(points, valuation.best());
        if (valuation.chosen() == null && earn.points() > 0) {
            BigDecimal pv = card.getPointValue();
            if (pv != null && pv.signum() > 0) {
                rewardValue = points.multiply(pv);
                cashFloor = rewardValue;
                bestAvail = rewardValue;
                caveats.add("No redemption route with a stated value is stored; using the card's saved point value of ₹"
                    + pv.stripTrailingZeros().toPlainString() + ".");
            } else {
                caveats.add("The " + earn.points() + " points this earns are not counted: no redemption route with a stated value "
                    + "is stored and no point value is saved for this card. Save what a point is worth to include them.");
            }
        }
        MilestoneAssembler.Result ms = milestones.assemble(userId, card.getId(), program.programKey(),
            match.get().variantAssumed(), ctx.date(),
            valuation, mode, ctx);
        BigDecimal milestone = ms.countedValue();
        BigDecimal surcharge = earn.surchargeInr() == null ? BigDecimal.ZERO : earn.surchargeInr();
        CardTermsService.Friction friction = terms.friction(program.programKey(), ctx, foreign, surcharge);
        BigDecimal cost = surcharge.add(friction.amount());
        MarginalValueEngine.Valuation chosenValue = gate.value(valueEngine, rewardValue, milestone, cost);
        MarginalValueEngine.Valuation floorValue = gate.value(valueEngine, cashFloor, milestone, cost);
        if (ineligible == null && !chosenValue.eligible()) ineligible = "Not eligible — " + chosenValue.ineligibleReason() + ".";
        BigDecimal net = gate.total(chosenValue, rewardValue, milestone, cost);
        BigDecimal floorNet = gate.total(floorValue, cashFloor, milestone, cost);
        List<String> reminders = terms.reminders(program.programKey(), ctx, ms.milestones());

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
            match.get().variantAssumed(), match.get().alternatives(), balance, dedupe(caveats), ms.milestones(),
            friction.amount(), friction.notes(), reminders, null);
    }

    private CardRanking catalogFallback(CreditCard card, SpendContext ctx, Gate gate, String ineligible, int balance,
                                        List<String> leadCaveats, CardTermsService.ForeignSpend foreign) {
        BigDecimal rate = catalogRate(card, ctx);
        List<String> caveats = new ArrayList<>(leadCaveats);
        BigDecimal reward;
        if (rate == null) {
            reward = BigDecimal.ZERO;
            caveats.add("No reward rate is saved for " + ctx.category() + " on this card, so its reward is not counted. "
                + "Add the rate to rank it properly.");
        } else {
            reward = ctx.amount().multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            caveats.add("This card's reward programme is not in the valuation data, so its saved reward rate of "
                + rate.stripTrailingZeros().toPlainString() + "% is used as is.");
        }
        Optional<CardCatalog.CatalogCard> cat = CardCatalog.byName(card.getName());
        if (cat.isPresent() && cat.get().monthlyCashbackCap != null) {
            BigDecimal headroom = cat.get().monthlyCashbackCap
                .subtract(ledger.earnedValueInMonth(card.getId(), ctx.date())).max(BigDecimal.ZERO);
            if (reward.compareTo(headroom) > 0) {
                reward = headroom;
                caveats.add("Limited by the monthly cap on this card.");
            }
        }
        MarginalValueEngine.Valuation v = gate.value(valueEngine, reward, BigDecimal.ZERO, BigDecimal.ZERO);
        if (ineligible == null && !v.eligible()) ineligible = "Not eligible — " + v.ineligibleReason() + ".";
        BigDecimal net = gate.total(v, reward, BigDecimal.ZERO, BigDecimal.ZERO);
        CardTermsService.Friction friction = CardTermsService.friction(List.of(), ctx, foreign, BigDecimal.ZERO, false);
        return new CardRanking(null, false, card.getId(), card.getName(), card.getIssuer(), card.getNetwork(),
            card.getLastFour(), ineligible == null, ineligible, null, null, null, "CATALOG_RATE", null, false,
            "Saved reward rate", scale(reward), scale(reward), scale(reward), BigDecimal.ZERO, BigDecimal.ZERO,
            net, pct(net, ctx.amount()), pct(net, ctx.amount()), null, null, null,
            false, List.of(), balance, caveats, List.of(), friction.amount(), friction.notes(), List.of(), null);
    }

    static PaymentRoute route(String category) {
        return "UPI".equalsIgnoreCase(category) ? PaymentRoute.UPI_P2M : PaymentRoute.CARD_NUMBER;
    }

    /**
     * The payment as the route gate sees it. An ineligible card keeps its computed value so the
     * user can see what it would have earned; eligibility, not value, puts it at the bottom.
     */
    private record Gate(CardNetwork network, PaymentRoute route, String mcc, String txnType, BigDecimal amount) {
        MarginalValueEngine.Valuation value(MarginalValueEngine engine, BigDecimal reward, BigDecimal milestone,
                                            BigDecimal surcharge) {
            return engine.combine(network, route, mcc, txnType, amount, reward, milestone, BigDecimal.ZERO, surcharge);
        }

        BigDecimal total(MarginalValueEngine.Valuation v, BigDecimal reward, BigDecimal milestone, BigDecimal surcharge) {
            if (v.eligible()) return v.total();
            return reward.add(milestone).subtract(surcharge).setScale(2, RoundingMode.HALF_UP);
        }
    }

    /** Null when the card has no saved rate for this category or for "Other". */
    private BigDecimal catalogRate(CreditCard card, SpendContext ctx) {
        Map<String, BigDecimal> rates = card.getRewardRates() == null ? Map.of() : card.getRewardRates();
        BigDecimal rate = rates.getOrDefault(ctx.category(), rates.get("Other"));
        if (ctx.merchant() != null && !ctx.merchant().isBlank()) {
            Optional<CardCatalog.CatalogCard> cat = CardCatalog.byName(card.getName());
            if (cat.isPresent() && cat.get().merchantBonusRates != null) {
                String ml = ctx.merchant().toLowerCase(Locale.ROOT);
                for (Map.Entry<String, BigDecimal> e : cat.get().merchantBonusRates.entrySet()) {
                    if (ml.contains(e.getKey())) {
                        if (rate == null || e.getValue().compareTo(rate) > 0) rate = e.getValue();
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

    private static CardRanking withRank(CardRanking r, int rank, boolean best, String why) {
        return new CardRanking(rank, best, r.cardId(), r.cardName(), r.issuer(), r.network(), r.lastFour(),
            r.eligible(), r.ineligibilityNote(), r.programKey(), r.programName(), r.currencyName(),
            r.valuationBasis(), r.pointsEarned(), r.pointsEstimated(), r.earnRule(), r.rewardValue(),
            r.cashFloorValue(), r.bestAvailableValue(), r.milestoneValue(), r.surcharge(), r.netValue(),
            r.effectivePct(), r.cashFloorPct(), r.route(), r.cashFloorRoute(), r.bestRoute(), r.variantAssumed(),
            r.alternativeVariants(), r.currentBalance(), r.caveats(), r.milestones(),
            r.friction(), r.frictionNotes(), r.reminders(), why);
    }
}
