package com.marketai.actions.service;

import com.marketai.actions.dto.TodaysActionsResponse;
import com.marketai.actions.dto.TodaysActionsResponse.*;
import com.marketai.analyst.dto.AnalystAssessment;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.MfRecommendationRequest;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.recommendation.service.RecommendationEngine;
import com.marketai.subscription.dto.SubscriptionResponse;
import com.marketai.subscription.service.SubscriptionDetectionService;
import com.marketai.technical.dto.TechnicalAnalysisDto;
import com.marketai.technical.service.TechnicalIndicatorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Answers "what should I do with my money today?" by running every held security through the
 * SAME {@link RecommendationEngine} every other tab uses, then bucketing the results — it adds
 * no new decision logic of its own, only aggregation and reinvestment-plan math for the
 * BOOK_PROFIT bucket. This is deliberate: a second scoring path here would reopen exactly the
 * "same stock, different advice" bug this session already fixed once.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TodaysActionsService {

    private static final String NIFTY_SYMBOL = "^NSEI";

    // Tiered partial-profit-booking percentages, keyed off unrealised gain — larger gains
    // warrant trimming a larger slice, but never a full exit on a profit signal alone (that's
    // what EXIT/rating=SELL-in-loss is for). Same principle the MF engine already applies at
    // its own 20% threshold; stocks get an extra, steeper tier since equity gains compound
    // concentration risk faster than a single MF holding does.
    private static final double PROFIT_TIER_HIGH = 50.0;   // >=50% gain → book 30%
    private static final double PROFIT_TIER_MID  = 30.0;   // >=30% gain → book 20%
    private static final double PROFIT_TIER_LOW  = 20.0;   // >=20% gain → book 15%
    private static final double BOOK_PCT_HIGH = 30.0, BOOK_PCT_MID = 20.0, BOOK_PCT_LOW = 15.0, BOOK_PCT_DEFAULT = 10.0;

    private static final double SINGLE_STOCK_GUIDELINE_PCT = 25.0; // matches PortfolioContextService

    private final PortfolioContextService portfolioContextService;
    private final RecommendationEngine recommendationEngine;
    private final TechnicalIndicatorService technicalIndicatorService;
    private final com.marketai.ledger.repository.CashAccountRepository cashAccountRepository;
    private final com.marketai.redemption.service.RedemptionService redemptionService;
    private final SubscriptionDetectionService subscriptionDetectionService;

    /** Optional so the service still builds where it isn't wired (unit tests): funds then read as lump sums. */
    private com.marketai.recommendation.service.SipDetector sipDetector;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSipDetector(com.marketai.recommendation.service.SipDetector sipDetector) {
        this.sipDetector = sipDetector;
    }

    /** Just-crossed the detection threshold — the first day a recurring charge is old/regular
     *  enough to call a subscription at all, so it's worth calling out as new. */
    private static final int NEW_SUBSCRIPTION_OCCURRENCE_COUNT = 3;

    @Transactional(readOnly = true)
    public TodaysActionsResponse build(Long userId) {
        PortfolioContext ctx = portfolioContextService.build(userId);

        // Cash the advisory may size against. Tracked balances are authoritative; redemption
        // proceeds are an earmark on part of that same cash, never an addition to it.
        BigDecimal trackedCash = nzc(cashAccountRepository.sumBalanceByUser(userId));
        boolean cashTracked = !cashAccountRepository.findByUser_IdAndActiveTrueOrderByNameAsc(userId).isEmpty();
        BigDecimal earmarked = nzc(redemptionService.totalAwaitingRedeployment(userId));
        BigDecimal deployableCash = cashTracked ? trackedCash : null;
        List<Holding> holdings = portfolioContextService.getAllHoldings(userId);

        List<BuyAction> buy = new ArrayList<>();
        List<SellReduceAction> sellReduce = new ArrayList<>();
        List<BookProfitAction> bookProfit = new ArrayList<>();
        List<HoldAction> hold = new ArrayList<>();
        List<WatchAction> watch = new ArrayList<>();
        List<NotAnalysed> notAnalysed = new ArrayList<>();

        // Each holding's assessment is independent and spends most of its time waiting on the
        // database, so several run at once; the results are then read in holding order.
        java.util.Map<Holding, java.util.concurrent.Future<AnalystAssessment>> assessed = new java.util.IdentityHashMap<>();
        for (Holding h : holdings) {
            BigDecimal cur = h.getCurrentValue();
            if (cur == null || cur.compareTo(BigDecimal.ZERO) <= 0) continue;
            boolean mf = PortfolioContextService.isMf(h);
            assessed.put(h, ASSESSORS.submit(() -> {
                AnalystAssessment[] out = new AnalystAssessment[1];
                com.marketai.common.cache.InSession.run(emf, () -> out[0] = mf ? assessMf(h, ctx, userId) : assessStock(h, ctx));
                return out[0];
            }));
        }

        for (Holding h : holdings) {
            BigDecimal cur = h.getCurrentValue();
            if (cur == null || cur.compareTo(BigDecimal.ZERO) <= 0) continue;

            boolean isMf = PortfolioContextService.isMf(h);
            AnalystAssessment a = result(assessed.get(h), h.getSymbol());
            String symbol = h.getSymbol();
            String name = h.getName() != null ? h.getName() : symbol;
            String assetType = isMf ? "MF" : "STOCK";
            Double pnlPercent = h.getPnlPercent() != null ? h.getPnlPercent().doubleValue() : null;

            if (a == null || "INSUFFICIENT_DATA".equals(a.getNextAction()) || "STALE_DATA".equals(a.getNextAction())) {
                notAnalysed.add(NotAnalysed.builder()
                    .symbol(symbol).name(name).assetType(assetType)
                    .reason(a != null && a.getNextActionReason() != null ? a.getNextActionReason() : "Recommendation engine returned no result.")
                    .build());
                continue;
            }

            String action = a.getNextAction();
            switch (action) {
                case "ACCUMULATE":
                case "INCREASE_SIP": {
                    Double pctOfEquity = pctOfEquity(cur, isMf, ctx);
                    BigDecimal equityBase = isMf ? ctx.getMfValue() : ctx.getStocksValue();
                    BigDecimal maxAdd = null;
                    if (equityBase != null && equityBase.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal ceiling = equityBase.multiply(BigDecimal.valueOf(SINGLE_STOCK_GUIDELINE_PCT / 100.0));
                        maxAdd = ceiling.subtract(cur).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
                    }
                    // Concentration headroom capped by cash that actually exists. Without a
                    // tracked cash balance no amount is produced at all — a sized figure with
                    // no funding behind it would be invented.
                    BigDecimal suggested = null;
                    String sizingBasis;
                    if (!cashTracked) {
                        sizingBasis = "No cash account is tracked, so no rupee amount is suggested — "
                            + "the figure shown is only the concentration headroom.";
                    } else if (deployableCash.compareTo(BigDecimal.ZERO) <= 0) {
                        sizingBasis = "Tracked cash is zero, so there is nothing to deploy right now.";
                    } else if (maxAdd == null) {
                        suggested = deployableCash;
                        sizingBasis = "Limited by available cash of " + deployableCash
                            + "; no concentration ceiling applies yet.";
                    } else {
                        suggested = maxAdd.min(deployableCash);
                        sizingBasis = maxAdd.compareTo(deployableCash) <= 0
                            ? "Limited by the " + SINGLE_STOCK_GUIDELINE_PCT + "% single-position guideline."
                            : "Limited by available cash of " + deployableCash + ".";
                    }

                    buy.add(BuyAction.builder()
                        .symbol(symbol).name(name).assetType(assetType).detail(a)
                        .currentValue(cur).currentPercentOfEquity(pctOfEquity)
                        .maxAddWithoutBreachingGuideline(maxAdd)
                        .suggestedAmount(suggested)
                        .sizingBasis(sizingBasis)
                        .why(a.getNextActionReason())
                        .risk(topRisk(a))
                        .confidence(a.getConfidenceScore())
                        // The session the analysis was computed from, not the request time.
                        .dataTimestamp(a.getPriceDate() != null ? a.getPriceDate().atTime(15, 30) : null)
                        .expectedOutcome(expectedOutcome(a))
                        .build());
                    break;
                }
                case "BOOK_PROFIT":
                case "PARTIAL_PROFIT_BOOKING": {
                    bookProfit.add(buildBookProfit(h, a, symbol, name, assetType, cur, pnlPercent));
                    break;
                }
                case "EXIT":
                case "SWITCH_FUND":
                case "FULL_REDEMPTION": {
                    sellReduce.add(SellReduceAction.builder()
                        .symbol(symbol).name(name).assetType(assetType).detail(a)
                        .currentValue(cur).pnlPercent(pnlPercent)
                        .action("EXIT".equals(action) ? "FULL_EXIT" : "SWITCH_FUND".equals(action) ? "SWITCH" : "FULL_EXIT")
                        .why(a.getNextActionReason())
                        .riskReward(topRisk(a))
                        .taxImpact(a.getTaxImpact())
                        .build());
                    break;
                }
                case "CONTINUE":
                case "CONTINUE_SIP":
                case "TOP_UP":
                case "NO_ACTIONABLE_SIGNAL":
                case "HOLD": {
                    hold.add(HoldAction.builder()
                        .symbol(symbol).name(name).assetType(assetType).detail(a)
                        .currentValue(cur).pnlPercent(pnlPercent)
                        .why(a.getNextActionReason())
                        .build());
                    break;
                }
                case "REVIEW":
                case "AVOID":
                case "PAUSE_SIP":
                case "REDIRECT_SIP":
                case "REBALANCE": {
                    watch.add(WatchAction.builder()
                        .symbol(symbol).name(name).assetType(assetType).detail(a)
                        .condition(watchCondition(action, a))
                        .why(a.getNextActionReason())
                        .build());
                    break;
                }
                default: {
                    log.warn("Today's Actions: unmapped nextAction '{}' for {} — routing to Watch so it isn't silently dropped.", action, symbol);
                    watch.add(WatchAction.builder()
                        .symbol(symbol).name(name).assetType(assetType).detail(a)
                        .condition("Unrecognised action '" + action + "' — review manually.")
                        .why(a.getNextActionReason())
                        .build());
                }
            }
        }

        // Portfolio-level flags (sector/single-stock/allocation/leverage) aren't tied to any
        // one security's engine verdict — surface them here so a real concentration risk is
        // visible even when no individual holding's own rating happened to flag it.
        if (ctx.getConcentrationFlags() != null) {
            for (PortfolioContext.Flag f : ctx.getConcentrationFlags()) {
                watch.add(WatchAction.builder()
                    .symbol(null).name(f.getLabel()).assetType("PORTFOLIO")
                    .condition(f.getSeverity() + " — " + f.getPercent() + "%")
                    .why(f.getMessage())
                    .build());
            }
        }

        // Not tied to any held security either, same reasoning as the concentration flags
        // above — surfaced here so a new recurring charge or a price bump on an existing one
        // is visible without a separate nudge surface to check.
        for (SubscriptionResponse sub : subscriptionDetectionService.detectSubscriptions(userId)) {
            if (sub.isPriceIncreased()) {
                watch.add(WatchAction.builder()
                    .symbol(null).name(sub.getMerchant()).assetType("SUBSCRIPTION")
                    .condition("Price change on a recurring charge")
                    .why(sub.getMerchant() + " changed from " + strip(sub.getPreviousAmount())
                        + " to " + strip(sub.getCurrentAmount()) + " per " + sub.getCadence().name().toLowerCase() + " cycle.")
                    .build());
            } else if (sub.getOccurrenceCount() == NEW_SUBSCRIPTION_OCCURRENCE_COUNT) {
                watch.add(WatchAction.builder()
                    .symbol(null).name(sub.getMerchant()).assetType("SUBSCRIPTION")
                    .condition("New subscription detected")
                    .why(sub.getMerchant() + " recurring " + sub.getCadence().name().toLowerCase()
                        + " at " + strip(sub.getCurrentAmount()) + ".")
                    .build());
            }
        }

        String scopeNote = cashTracked
            ? "Covers securities you already hold. Buy amounts are sized against your tracked cash "
              + "balance and the " + SINGLE_STOCK_GUIDELINE_PCT + "% single-position guideline, whichever binds first. "
              + "New-buy ideas outside your portfolio are still not surfaced here."
            : "Covers securities you already hold. No rupee amounts are suggested because no cash "
              + "account is tracked — add one under Ledger to have positions sized against real "
              + "available cash instead of showing only a concentration ceiling.";

        String cashNote = !cashTracked
            ? "No cash accounts tracked."
            : earmarked.compareTo(BigDecimal.ZERO) > 0
                ? "Of your tracked cash, " + earmarked + " came from mutual-fund redemptions and "
                  + "has not been redeployed yet. This is part of the cash total, not extra cash."
                : "All tracked cash is unallocated.";

        return TodaysActionsResponse.builder()
            .generatedAt(LocalDateTime.now())
            .scopeNote(scopeNote)
            .portfolioContext(ctx)
            .cash(TodaysActionsResponse.CashPosition.builder()
                .trackedCash(trackedCash)
                .earmarkedFromRedemptions(earmarked)
                .cashTracked(cashTracked)
                .note(cashNote)
                .build())
            .buy(buy).sellReduce(sellReduce).bookProfit(bookProfit).hold(hold).watch(watch)
            .notAnalysed(notAnalysed)
            .build();
    }


    private static BigDecimal nzc(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private static String strip(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }

    /**
     * A plain statement of what the engine's rating implies, so an action isn't just a verb.
     * Deliberately qualitative — projecting a rupee or percentage outcome would be inventing a
     * forecast the model does not produce.
     */
    private String expectedOutcome(AnalystAssessment a) {
        if (a == null || a.getRating() == null) return null;
        String rating = a.getRating().toUpperCase();
        if (rating.equals("BUY")) {
            return "Adding here raises exposure to a holding whose BUY signal has beaten the base rate on its own history; "
                 + "past hit rates are not a guarantee, and the stated risk is what would invalidate the view.";
        }
        if (rating.equals("SELL")) {
            return "Trimming reduces exposure to a holding whose SELL signal has beaten the base rate on its own history, and frees cash to redeploy.";
        }
        return "No change expected in the near term — the position is held pending a clearer signal.";
    }

    /** Shared by every request: six at a time keeps well inside the database pool. */
    private static final java.util.concurrent.ExecutorService ASSESSORS = java.util.concurrent.Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "todays-actions-assess");
        t.setDaemon(true);
        return t;
    });

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private jakarta.persistence.EntityManagerFactory emf;

    private AnalystAssessment result(java.util.concurrent.Future<AnalystAssessment> f, String symbol) {
        try {
            return f.get(2, java.util.concurrent.TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.warn("Today's Actions: assessment failed for {}: {}", symbol, e.getMessage());
            return null;
        }
    }

    private AnalystAssessment assessStock(Holding h, PortfolioContext ctx) {
        try {
            Double pnlPercent = h.getPnlPercent() != null ? h.getPnlPercent().doubleValue() : null;
            Double holdingValue = h.getCurrentValue() != null ? h.getCurrentValue().doubleValue() : null;
            Double totalStockValue = ctx.getStocksValue() != null ? ctx.getStocksValue().doubleValue() : null;
            return recommendationEngine.recommend(h.getSymbol(), h.getName(), pnlPercent, holdingValue, totalStockValue);
        } catch (Exception e) {
            log.warn("Today's Actions: recommend() failed for stock {}: {}", h.getSymbol(), e.getMessage());
            return null;
        }
    }

    private AnalystAssessment assessMf(Holding h, PortfolioContext ctx, Long userId) {
        try {
            MfRecommendationRequest req = new MfRecommendationRequest();
            req.setSymbol(h.getSymbol());
            req.setFundName(h.getName());
            req.setSchemeCode(h.getAmfiSchemeCode());
            req.setBuyDate(h.getBuyDate());
            // The ledger-derived XIRR every portfolio screen shows, not the statement's copy.
            // Without a purchase date the ledger's dates are placeholders, so an XIRR from them means nothing.
            req.setXirr(h.getBuyDate() != null ? portfolioContextService.holdingXirr(h) : null);
            req.setInvestedValue(h.getInvestedValue());
            req.setCurrentValue(h.getCurrentValue());
            req.setQuantity(h.getQuantity());
            req.setTotalMfPortfolioValue(ctx.getMfValue());
            req.setUserId(userId);
            if (sipDetector != null) {
                var sip = sipDetector.detect(userId, h.getSymbol());
                req.setSipStatus(sip.status());
                req.setSipAmount(sip.amount());
            }
            return recommendationEngine.recommendMf(req);
        } catch (Exception e) {
            log.warn("Today's Actions: recommendMf() failed for {}: {}", h.getSymbol(), e.getMessage());
            return null;
        }
    }

    private Double pctOfEquity(BigDecimal value, boolean isMf, PortfolioContext ctx) {
        BigDecimal base = isMf ? ctx.getMfValue() : ctx.getStocksValue();
        if (base == null || base.compareTo(BigDecimal.ZERO) <= 0) return null;
        return Math.round(value.divide(base, 6, RoundingMode.HALF_UP).doubleValue() * 1000) / 10.0;
    }

    private String topRisk(AnalystAssessment a) {
        if (a.getRisks() != null && !a.getRisks().isEmpty()) return a.getRisks().get(0);
        return "See reasoning.";
    }

    private String watchCondition(String action, AnalystAssessment a) {
        switch (action) {
            case "REVIEW": return a.getSymbol() != null && a.getSymbol().endsWith(".MF")
                    ? "Compare the fund with its category before adding more or switching — a loss alone is not a reason to sell."
                    : "CONFLICTING_EVIDENCE".equals(a.getResearchActionability())
                    ? "Research found conflicting evidence — read it on the stock page before acting."
                    : "Re-check the original thesis against the validated signal, or set a stop-loss now.";
            case "PAUSE_SIP": return "Resume once the fund's XIRR/trend improves — see reasoning.";
            case "REDIRECT_SIP": return "Point the next SIP instalment at a stronger fund in the same category; keep the units already held.";
            case "REBALANCE": return "Trim toward the 25% single-fund guideline on the next rebalance.";
            default: return a.getNextActionReason();
        }
    }

    private BookProfitAction buildBookProfit(Holding h, AnalystAssessment a, String symbol, String name,
                                              String assetType, BigDecimal currentValue, Double pnlPercent) {
        double pnl = pnlPercent != null ? pnlPercent : 0;
        double bookPct = pnl >= PROFIT_TIER_HIGH ? BOOK_PCT_HIGH
            : pnl >= PROFIT_TIER_MID ? BOOK_PCT_MID
            : pnl >= PROFIT_TIER_LOW ? BOOK_PCT_LOW
            : BOOK_PCT_DEFAULT;

        BigDecimal invested = h.getInvestedValue();
        BigDecimal profitAmount = invested != null ? currentValue.subtract(invested).max(BigDecimal.ZERO) : null;
        BigDecimal bookAmount = currentValue.multiply(BigDecimal.valueOf(bookPct / 100.0)).setScale(2, RoundingMode.HALF_UP);

        return BookProfitAction.builder()
            .symbol(symbol).name(name).assetType(assetType).detail(a)
            .currentValue(currentValue).pnlPercent(pnlPercent)
            .currentProfitAmount(profitAmount != null ? profitAmount.setScale(2, RoundingMode.HALF_UP) : null)
            .suggestedBookPercent(bookPct)
            .suggestedBookAmount(bookAmount)
            .why(a.getNextActionReason())
            .taxImpact(a.getTaxImpact())
            .reinvestmentPlan(buildReinvestmentPlan(bookAmount))
            .build();
    }

    /**
     * Same staged-deployment principle as {@code RedemptionService.getDeploymentPlan} (20%
     * now / 30% after a correction / 50% via monthly SIP), computed ahead of an actual
     * redemption rather than after one. The "after a correction" trigger is Nifty 50's own
     * realised-volatility one-σ 20-session move — a real, current number — never a guessed market bottom.
     */
    private ReinvestmentPlan buildReinvestmentPlan(BigDecimal totalToRedeploy) {
        BigDecimal now = totalToRedeploy.multiply(BigDecimal.valueOf(0.20)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal afterCorrection = totalToRedeploy.multiply(BigDecimal.valueOf(0.30)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal viaSip = totalToRedeploy.subtract(now).subtract(afterCorrection);

        String trigger = "Nifty 50 volatility unavailable — no pullback level is set; deploy this tranche by SIP instead.";
        try {
            String t = com.marketai.forecast.model.VolatilityModel.pullbackTrigger(technicalIndicatorService.analyse(NIFTY_SYMBOL), 20);
            if (t != null) trigger = t;
        } catch (Exception e) {
            log.debug("Could not compute pullback trigger: {}", e.getMessage());
        }

        List<ReinvestmentPlan.Tranche> tranches = new ArrayList<>();
        tranches.add(ReinvestmentPlan.Tranche.builder().label("Invest now").amount(now).percentOfTotal(20.0).condition("Immediate").build());
        tranches.add(ReinvestmentPlan.Tranche.builder().label("After a correction").amount(afterCorrection).percentOfTotal(30.0).condition(trigger).build());
        tranches.add(ReinvestmentPlan.Tranche.builder().label("Monthly SIP over 6 months").amount(viaSip).percentOfTotal(50.0)
            .condition("~" + viaSip.divide(BigDecimal.valueOf(6), 2, RoundingMode.HALF_UP) + "/month for 6 months").build());

        return ReinvestmentPlan.builder()
            .totalToRedeploy(totalToRedeploy)
            .tranches(tranches)
            .basis("Rule-based staged plan (20% now / 30% on a pullback / 50% via SIP), not continuous market monitoring or a predicted bottom. Not investment advice.")
            .build();
    }
}
