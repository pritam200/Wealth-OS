package com.marketai.actions.service;

import com.marketai.actions.dto.TodaysActionsResponse;
import com.marketai.actions.dto.TodaysActionsResponse.*;
import com.marketai.decision.model.Horizon;
import com.marketai.decision.model.InvestmentDecision;
import com.marketai.decision.policy.DecisionPolicy;
import com.marketai.decision.service.FundDecisionService;
import com.marketai.decision.service.StockDecisionService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.subscription.dto.SubscriptionResponse;
import com.marketai.subscription.service.SubscriptionDetectionService;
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
 * SAME decision engine the stock, fund and advisor screens use, then bucketing the results. It
 * adds no decision logic of its own — only grouping and cash/concentration sizing for buys — so a
 * holding can never read one way here and another way on its own page.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TodaysActionsService {

    /** Diversified funds have no single-fund limit in the policy; this keeps one fund from becoming the whole book. */
    static final double SINGLE_FUND_GUIDELINE_PCT_OF_MF = 25.0;

    private final PortfolioContextService portfolioContextService;
    private final StockDecisionService stockDecisions;
    private final FundDecisionService fundDecisions;
    private final com.marketai.ledger.repository.CashAccountRepository cashAccountRepository;
    private final com.marketai.redemption.service.RedemptionService redemptionService;
    private final SubscriptionDetectionService subscriptionDetectionService;

    /** Just-crossed the detection threshold — the first day a recurring charge is old/regular
     *  enough to call a subscription at all, so it's worth calling out as new. */
    private static final int NEW_SUBSCRIPTION_OCCURRENCE_COUNT = 3;

    public TodaysActionsResponse build(Long userId) {
        return build(userId, null);
    }

    @Transactional(readOnly = true)
    public TodaysActionsResponse build(Long userId, String horizonParam) {
        PortfolioContext ctx = portfolioContextService.build(userId);
        boolean horizonAssumed = horizonParam == null || horizonParam.isBlank();
        Horizon horizon = Horizon.parse(horizonParam);

        // Cash the advisory may size against. Tracked balances are authoritative; redemption
        // proceeds are an earmark on part of that same cash, never an addition to it.
        BigDecimal trackedCash = nzc(cashAccountRepository.sumBalanceByUser(userId));
        boolean cashTracked = !cashAccountRepository.findByUser_IdAndActiveTrueOrderByNameAsc(userId).isEmpty();
        BigDecimal earmarked = nzc(redemptionService.totalAwaitingRedeployment(userId));
        BigDecimal deployableCash = cashTracked ? trackedCash : null;
        List<Holding> holdings = portfolioContextService.getAllHoldings(userId);

        List<BuyAction> buy = new ArrayList<>();
        List<SellReduceAction> sellReduce = new ArrayList<>();
        List<HoldAction> hold = new ArrayList<>();
        List<WatchAction> watch = new ArrayList<>();
        List<NotAnalysed> notAnalysed = new ArrayList<>();

        // Each holding's decision is independent and spends most of its time waiting on the
        // database, so several run at once; the results are then read in holding order.
        java.util.Map<Holding, java.util.concurrent.Future<InvestmentDecision>> assessed = new java.util.IdentityHashMap<>();
        for (Holding h : holdings) {
            BigDecimal cur = h.getCurrentValue();
            if (cur == null || cur.compareTo(BigDecimal.ZERO) <= 0) continue;
            boolean mf = PortfolioContextService.isMf(h);
            String hp = horizonAssumed ? null : horizon.name();
            assessed.put(h, ASSESSORS.submit(() -> {
                InvestmentDecision[] out = new InvestmentDecision[1];
                com.marketai.common.cache.InSession.run(emf, () -> out[0] = mf ? decideFund(h, userId, hp) : decideStock(h, userId, hp));
                return out[0];
            }));
        }

        for (Holding h : holdings) {
            BigDecimal cur = h.getCurrentValue();
            if (cur == null || cur.compareTo(BigDecimal.ZERO) <= 0) continue;

            boolean isMf = PortfolioContextService.isMf(h);
            InvestmentDecision d = result(assessed.get(h), h.getSymbol());
            String symbol = h.getSymbol();
            String name = h.getName() != null ? h.getName() : symbol;
            String assetType = isMf ? "MF" : "STOCK";
            Double pnlPercent = h.getPnlPercent() != null ? h.getPnlPercent().doubleValue() : null;

            if (d == null || d.getRecommendation() == null) {
                notAnalysed.add(NotAnalysed.builder()
                    .symbol(symbol).name(name).assetType(assetType)
                    .reason("The analysis could not be completed right now, so no recommendation is shown.")
                    .build());
                continue;
            }

            switch (d.getRecommendation()) {
                case INSUFFICIENT_DATA -> notAnalysed.add(NotAnalysed.builder()
                    .decision(d).symbol(symbol).name(name).assetType(assetType)
                    .reason(d.getSummary())
                    .build());
                case STRONG_BUY, BUY -> buy.add(buyAction(d, symbol, name, assetType, cur, isMf, ctx, cashTracked, deployableCash));
                case HOLD -> hold.add(HoldAction.builder()
                    .decision(d).symbol(symbol).name(name).assetType(assetType)
                    .currentValue(cur).pnlPercent(pnlPercent)
                    .why(d.getHoldJustification() != null ? d.getHoldJustification() : d.getSummary())
                    .build());
                case PARTIAL_SELL, SELL -> sellReduce.add(SellReduceAction.builder()
                    .decision(d).symbol(symbol).name(name).assetType(assetType)
                    .currentValue(cur).pnlPercent(pnlPercent)
                    .action(d.getRecommendation() == com.marketai.decision.model.Recommendation.SELL ? "FULL_EXIT" : "REDUCE")
                    .why(firstReason(d))
                    .risk(first(d.getRisks()))
                    .sizing(d.getActionPlan() != null ? d.getActionPlan().getPositionSizing() : null)
                    .taxImpact(d.getActionPlan() != null ? d.getActionPlan().getTaxAndCost() : null)
                    .confidence(d.getConfidence() == null ? null : d.getConfidence().name())
                    .build());
                case AVOID -> watch.add(WatchAction.builder()
                    .decision(d).symbol(symbol).name(name).assetType(assetType)
                    .condition(d.getActionPlan() != null && d.getActionPlan().getReconsiderIf() != null && !d.getActionPlan().getReconsiderIf().isEmpty()
                        ? d.getActionPlan().getReconsiderIf().get(0) : "Re-check when the evidence changes.")
                    .why(d.getSummary())
                    .build());
            }
        }

        // Portfolio-level flags (sector/single-stock/allocation/leverage) aren't tied to any
        // one security's verdict — surface them here so a real concentration risk is visible
        // even when no individual holding's own decision happened to flag it.
        if (ctx.getConcentrationFlags() != null) {
            for (PortfolioContext.Flag f : ctx.getConcentrationFlags()) {
                watch.add(WatchAction.builder()
                    .symbol(null).name(f.getLabel()).assetType("PORTFOLIO")
                    .condition(f.getSeverity() + " — " + f.getPercent() + "%")
                    .why(f.getMessage())
                    .build());
            }
        }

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

        String horizonNote = horizonAssumed
            ? "Decisions assume a " + horizon.label() + " horizon because none was chosen. "
            : "Decisions are for a " + horizon.label() + " horizon. ";
        String scopeNote = horizonNote + (cashTracked
            ? "Covers securities you already hold. Buy amounts are capped by your tracked cash and by the position limit, whichever binds first. "
              + "New buy ideas outside your portfolio are not surfaced here."
            : "Covers securities you already hold. No rupee amounts are suggested because no cash "
              + "account is tracked — add one under Ledger to have positions sized against real "
              + "available cash instead of showing only a concentration ceiling.");

        String cashNote = !cashTracked
            ? "No cash accounts tracked."
            : earmarked.compareTo(BigDecimal.ZERO) > 0
                ? "Of your tracked cash, " + earmarked + " came from mutual-fund redemptions and "
                  + "has not been redeployed yet. This is part of the cash total, not extra cash."
                : "All tracked cash is unallocated.";

        return TodaysActionsResponse.builder()
            .generatedAt(LocalDateTime.now())
            .scopeNote(scopeNote)
            .horizon(horizon.name())
            .horizonAssumed(horizonAssumed)
            .portfolioContext(ctx)
            .cash(TodaysActionsResponse.CashPosition.builder()
                .trackedCash(trackedCash)
                .earmarkedFromRedemptions(earmarked)
                .cashTracked(cashTracked)
                .note(cashNote)
                .build())
            .buy(buy).sellReduce(sellReduce).hold(hold).watch(watch)
            .notAnalysed(notAnalysed)
            .build();
    }

    private BuyAction buyAction(InvestmentDecision d, String symbol, String name, String assetType, BigDecimal cur,
                                boolean isMf, PortfolioContext ctx, boolean cashTracked, BigDecimal deployableCash) {
        // Stocks use the policy's own limit (share of total assets); funds the single-fund guideline.
        BigDecimal base = isMf ? ctx.getMfValue() : ctx.getTotalAssets();
        double limitPct = isMf ? SINGLE_FUND_GUIDELINE_PCT_OF_MF : DecisionPolicy.STOCK_LIMIT_PCT_OF_ASSETS;
        String guideline = strip(BigDecimal.valueOf(limitPct)) + "% of " + (isMf ? "your mutual-fund book" : "total assets");
        BigDecimal maxAdd = null;
        if (base != null && base.compareTo(BigDecimal.ZERO) > 0) {
            maxAdd = base.multiply(BigDecimal.valueOf(limitPct / 100.0)).subtract(cur).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        }
        // Concentration headroom capped by cash that actually exists. Without a tracked cash
        // balance no amount is produced at all — a sized figure with no funding behind it would be invented.
        BigDecimal suggested = null;
        String sizingBasis;
        if (!cashTracked) {
            sizingBasis = "No cash account is tracked, so no rupee amount is suggested — the figure shown is only the concentration headroom.";
        } else if (deployableCash.compareTo(BigDecimal.ZERO) <= 0) {
            sizingBasis = "Tracked cash is zero, so there is nothing to deploy right now.";
        } else if (maxAdd == null) {
            sizingBasis = "Portfolio value is unknown, so no amount is suggested.";
        } else {
            suggested = maxAdd.min(deployableCash);
            sizingBasis = maxAdd.compareTo(deployableCash) <= 0
                ? "Limited by the " + guideline + " position limit."
                : "Limited by available cash of " + deployableCash + ".";
        }
        return BuyAction.builder()
            .decision(d).symbol(symbol).name(name).assetType(assetType)
            .currentValue(cur).currentPercentOfEquity(pctOf(cur, isMf ? ctx.getMfValue() : ctx.getStocksValue()))
            .maxAddWithoutBreachingGuideline(maxAdd)
            .guideline(guideline)
            .suggestedAmount(suggested)
            .sizingBasis(sizingBasis)
            .why(firstReason(d))
            .risk(first(d.getRisks()))
            .confidence(d.getConfidence() == null ? null : d.getConfidence().name())
            .dataAsOf(d.getPriceDate())
            .build();
    }

    private static String firstReason(InvestmentDecision d) {
        String r = first(d.getKeyReasons());
        return r != null ? r : d.getSummary();
    }

    private static String first(List<String> xs) {
        return xs == null || xs.isEmpty() ? null : xs.get(0);
    }

    private static BigDecimal nzc(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private static String strip(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }

    /** Shared by every request: six at a time keeps well inside the database pool. */
    private static final java.util.concurrent.ExecutorService ASSESSORS = java.util.concurrent.Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "todays-actions-assess");
        t.setDaemon(true);
        return t;
    });

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private jakarta.persistence.EntityManagerFactory emf;

    private InvestmentDecision result(java.util.concurrent.Future<InvestmentDecision> f, String symbol) {
        try {
            return f.get(2, java.util.concurrent.TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            log.warn("Today's Actions: decision failed for {}: {}", symbol, e.getMessage());
            return null;
        }
    }

    private InvestmentDecision decideStock(Holding h, Long userId, String horizon) {
        try {
            return stockDecisions.decide(userId, h.getSymbol(), horizon);
        } catch (Exception e) {
            log.warn("Today's Actions: stock decision failed for {}: {}", h.getSymbol(), e.getMessage());
            return null;
        }
    }

    private InvestmentDecision decideFund(Holding h, Long userId, String horizon) {
        try {
            return fundDecisions.decide(userId, new FundDecisionService.FundRequest(h.getSymbol(), h.getName(), h.getAmfiSchemeCode(), horizon));
        } catch (Exception e) {
            log.warn("Today's Actions: fund decision failed for {}: {}", h.getSymbol(), e.getMessage());
            return null;
        }
    }

    private static Double pctOf(BigDecimal value, BigDecimal base) {
        if (base == null || base.compareTo(BigDecimal.ZERO) <= 0) return null;
        return Math.round(value.divide(base, 6, RoundingMode.HALF_UP).doubleValue() * 1000) / 10.0;
    }
}
