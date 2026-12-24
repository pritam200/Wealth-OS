package com.marketai.rebalancing.service;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.dto.MfCategoryBucket;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.fundtax.FundTaxRules;
import com.marketai.portfolio.entity.Holding;
import com.marketai.ports.FundTerms;
import com.marketai.rebalancing.dto.AllocationPlanResponse;
import com.marketai.rebalancing.dto.TrimSuggestionDto;
import com.marketai.rebalancing.entity.AllocationTarget;
import com.marketai.rebalancing.repository.AllocationTargetRepository;
import com.marketai.rebalancing.service.AllocationPlanner.AssetClass;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Rebalancing against the user's own target mix. Funds are placed in a class from their AMFI
 * category (or the tax type the user entered); hybrid funds and funds whose category does not say
 * what they hold are listed apart rather than guessed into a class.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TargetAllocationService {

    private final AllocationTargetRepository targetRepo;
    private final PortfolioContextService portfolioContextService;
    private final RebalancingService rebalancing;

    @Autowired(required = false)
    private AmfiNavService amfi;
    @Autowired(required = false)
    private FundTerms fundTerms;

    public Map<AssetClass, BigDecimal> targets(Long userId) {
        Map<AssetClass, BigDecimal> out = new EnumMap<>(AssetClass.class);
        for (AllocationTarget t : targetRepo.findByUserId(userId)) {
            try { out.put(AssetClass.valueOf(t.getAssetClass()), t.getTargetPct()); }
            catch (IllegalArgumentException ignored) { /* a class no longer offered */ }
        }
        return out;
    }

    @Transactional
    public Map<AssetClass, BigDecimal> saveTargets(Long userId, Map<String, BigDecimal> body) {
        if (body == null || body.isEmpty()) throw bad("Give a target percentage for at least one asset class.");
        Map<AssetClass, BigDecimal> parsed = new EnumMap<>(AssetClass.class);
        BigDecimal sum = BigDecimal.ZERO;
        for (var e : body.entrySet()) {
            AssetClass c;
            try { c = AssetClass.valueOf(e.getKey().trim().toUpperCase(Locale.ROOT)); }
            catch (Exception ex) { throw bad("Unknown asset class \"" + e.getKey() + "\"; use EQUITY, DEBT, GOLD, CASH or OTHER."); }
            BigDecimal v = e.getValue();
            if (v == null || v.signum() < 0 || v.compareTo(new BigDecimal("100")) > 0) throw bad("Each target must be between 0 and 100.");
            parsed.put(c, v.setScale(2, RoundingMode.HALF_UP));
            sum = sum.add(v);
        }
        if (sum.subtract(new BigDecimal("100")).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw bad("Targets must add up to 100%; these add up to " + sum.stripTrailingZeros().toPlainString() + "%.");
        }
        targetRepo.deleteByUserId(userId);
        targetRepo.flush();
        LocalDateTime now = LocalDateTime.now();
        for (var e : parsed.entrySet()) {
            targetRepo.save(AllocationTarget.builder().userId(userId).assetClass(e.getKey().name())
                .targetPct(e.getValue()).updatedAt(now).build());
        }
        return parsed;
    }

    @Transactional(readOnly = true)
    public AllocationPlanResponse plan(Long userId, BigDecimal newMoney) {
        Map<AssetClass, BigDecimal> targets = targets(userId);
        PortfolioContext ctx = portfolioContextService.build(userId);
        List<Holding> holdings = portfolioContextService.getAllHoldings(userId);

        Map<AssetClass, BigDecimal> values = new EnumMap<>(AssetClass.class);
        Map<AssetClass, List<Holding>> sellable = new EnumMap<>(AssetClass.class);
        Map<Holding, FundInfo> fundInfo = new java.util.IdentityHashMap<>();
        List<AllocationPlanResponse.Unclassified> unclassified = new ArrayList<>();
        LocalDate today = LocalDate.now();

        BigDecimal gold = rebalancing.goldValue(userId);
        add(values, AssetClass.EQUITY, nz(ctx.getStocksValue()));
        add(values, AssetClass.DEBT, nz(ctx.getFdValue()).add(nz(ctx.getRdValue())).add(nz(ctx.getEpfValue())));
        add(values, AssetClass.GOLD, gold);
        add(values, AssetClass.CASH, nz(ctx.getCashValue()));
        add(values, AssetClass.OTHER, nz(ctx.getOtherAssetsValue()).subtract(gold).max(BigDecimal.ZERO));

        for (Holding h : holdings) {
            BigDecimal v = h.getCurrentValue();
            if (v == null || v.signum() <= 0) continue;
            if (!PortfolioContextService.isMf(h)) {
                sellable.computeIfAbsent(AssetClass.EQUITY, k -> new ArrayList<>()).add(h);
                continue;
            }
            FundInfo f = classify(userId, h, today);
            if (f.assetClass() == null) {
                unclassified.add(new AllocationPlanResponse.Unclassified(h.getName() != null ? h.getName() : h.getSymbol(),
                    v.setScale(2, RoundingMode.HALF_UP), f.reason()));
                continue;
            }
            add(values, f.assetClass(), v);
            sellable.computeIfAbsent(f.assetClass(), k -> new ArrayList<>()).add(h);
            fundInfo.put(h, f);
        }

        List<String> notes = new ArrayList<>();
        BigDecimal measured = AllocationPlanner.total(values);
        if (!unclassified.isEmpty()) {
            BigDecimal u = unclassified.stream().map(AllocationPlanResponse.Unclassified::value).reduce(BigDecimal.ZERO, BigDecimal::add);
            notes.add("₹" + u.setScale(0, RoundingMode.HALF_UP).toPlainString() + " in " + unclassified.size()
                + " fund(s) is left out of the mix because its asset class cannot be told from its category. "
                + "Percentages are of the ₹" + measured.setScale(0, RoundingMode.HALF_UP).toPlainString() + " that can be placed.");
        }
        if (targets.isEmpty()) {
            notes.add("No target mix is set. Set one (percentages for equity, debt, gold, cash and other that add up to 100) "
                + "to see drift and a rebalancing plan.");
            return new AllocationPlanResponse(false, targets, measured, AllocationPlanner.drift(values, targets),
                unclassified, null, List.of(), notes);
        }

        List<AllocationPlanner.Drift> drift = AllocationPlanner.drift(values, targets);
        AllocationPlanner.NewMoneyPlan plan = AllocationPlanner.allocate(values, targets, newMoney);
        notes.add("A class is out of band when it is more than 5 percentage points, or 25% of its target, away from "
            + "the target — whichever is smaller. New money is the first remedy: it rebalances without a sale, tax or exit load.");
        if (plan.toReachTarget() != null) {
            notes.add("New money of ₹" + plan.toReachTarget().toPlainString() + ", invested in the underweight classes, would bring "
                + "every class to its target without selling.");
        } else {
            notes.add("Some of what you hold is in a class with a 0% target, so new money alone cannot reach the target mix.");
        }

        List<TrimSuggestionDto> sells = new ArrayList<>();
        boolean anyOut = drift.stream().anyMatch(AllocationPlanner.Drift::outOfBand);
        boolean newMoneyFixes = plan.after().stream().noneMatch(AllocationPlanner.Drift::outOfBand);
        if (anyOut && !(plan.amount().signum() > 0 && newMoneyFixes)) {
            RebalancingService.TaxContext tc = rebalancing.taxContext(userId);
            for (AllocationPlanner.Drift d : drift) {
                if (!d.outOfBand() || d.gap().signum() >= 0) continue;
                sells.addAll(sellsFor(d, sellable.getOrDefault(d.assetClass(), List.of()), fundInfo, tc));
            }
            if (!sells.isEmpty()) notes.add(tc.note());
            if (drift.stream().anyMatch(d -> d.outOfBand() && d.gap().signum() < 0
                    && (d.assetClass() == AssetClass.DEBT || d.assetClass() == AssetClass.CASH || d.assetClass() == AssetClass.OTHER))) {
                notes.add("Deposits, EPF, cash and other assets are not sold here: let deposits mature, or direct cash to the underweight classes.");
            }
        }
        return new AllocationPlanResponse(true, targets, measured, drift, unclassified, plan, sells, notes);
    }

    record FundInfo(AssetClass assetClass, FundTaxRules.Treatment treatment, FundTerms.ExitLoad exitLoad, String reason) {}

    private FundInfo classify(Long userId, Holding h, LocalDate today) {
        String category = null;
        FundTerms.Terms terms = null;
        if (fundTerms != null) {
            try { terms = fundTerms.terms(userId, h.getAmfiSchemeCode(), h.getIsin()); category = terms.amfiCategory(); }
            catch (Exception e) { log.debug("Fund terms unavailable for {}: {}", h.getSymbol(), e.getMessage()); }
        }
        if (category == null && amfi != null) {
            try {
                AmfiNavResult r = h.getAmfiSchemeCode() != null ? amfi.findByCode(h.getAmfiSchemeCode())
                    : h.getIsin() != null ? amfi.findByIsin(h.getIsin()) : null;
                if (r != null) category = r.getCategory();
            } catch (Exception e) { log.debug("AMFI lookup failed for {}: {}", h.getSymbol(), e.getMessage()); }
        }
        FundTaxRules.Treatment treatment = FundTaxRules.classify(category, terms != null ? terms.taxTreatment() : null, today).treatment();
        FundTerms.ExitLoad load = terms != null ? terms.exitLoad() : null;
        AssetClass c = assetClass(category, treatment);
        String reason = category == null ? "AMFI category not known"
            : "\"" + category + "\" can hold equity and debt in varying shares";
        return new FundInfo(c, treatment, load, c == null ? reason : null);
    }

    /** The class a fund belongs to; null when its category does not settle it. */
    static AssetClass assetClass(String category, FundTaxRules.Treatment treatment) {
        MfCategoryBucket b = MfCategoryBucket.from(category);
        return switch (b) {
            case LARGE_CAP, MID_CAP, SMALL_CAP, LARGE_AND_MID_CAP, FLEXI_CAP, MULTI_CAP, ELSS, SECTORAL_THEMATIC, INTERNATIONAL -> AssetClass.EQUITY;
            case DEBT, LIQUID -> AssetClass.DEBT;
            case GOLD_SILVER -> AssetClass.GOLD;
            case HYBRID -> null;
            // Since FY 2025-26 a specified fund is one with more than 65% in debt.
            case INDEX, OTHER -> treatment == FundTaxRules.Treatment.EQUITY_ORIENTED ? AssetClass.EQUITY
                : treatment == FundTaxRules.Treatment.SPECIFIED ? AssetClass.DEBT : null;
        };
    }

    /** Sales covering the class's excess, the holdings with the least tax per rupee first. */
    private List<TrimSuggestionDto> sellsFor(AllocationPlanner.Drift d, List<Holding> holdings,
                                             Map<Holding, FundInfo> fundInfo, RebalancingService.TaxContext tc) {
        BigDecimal excess = d.gap().negate();
        String label = d.assetClass().name();
        String reason = String.format("%s is %s%% of the mix against a %s%% target (band ±%s points).",
            label.charAt(0) + label.substring(1).toLowerCase(Locale.ROOT), d.actualPct().toPlainString(),
            d.targetPct().stripTrailingZeros().toPlainString(), d.bandPts().stripTrailingZeros().toPlainString());
        List<TrimSuggestionDto> priced = new ArrayList<>();
        List<TrimSuggestionDto> unpriced = new ArrayList<>();
        for (Holding h : holdings) {
            if (h.getCurrentPrice() == null || h.getCurrentPrice().signum() <= 0) continue;
            BigDecimal value = h.getCurrentValue();
            BigDecimal sell = excess.min(value);
            FundInfo f = fundInfo.get(h);
            boolean equityPricing = f == null || f.treatment() == FundTaxRules.Treatment.EQUITY_ORIENTED;
            if (!equityPricing) {
                unpriced.add(TrimSuggestionDto.builder().triggerType("ALLOCATION").triggerLabel(label)
                    .symbol(h.getSymbol()).name(h.getName()).currentValue(value).basis("Target mix")
                    .suggestedSellUnits(sell.divide(h.getCurrentPrice(), 4, RoundingMode.DOWN))
                    .suggestedSellValue(sell.setScale(2, RoundingMode.HALF_UP)).reason(reason)
                    .taxImpactGap("Gains on this fund are taxed at your slab (short-term) or 12.5% with no exemption "
                        + "(long-term), so its tax is not priced here.")
                    .build());
                continue;
            }
            TrimSuggestionDto t = rebalancing.sizeAndPrice("ALLOCATION", label, h, sell, value, null, "Target mix",
                reason, null, tc, f != null, f != null ? f.exitLoad() : null);
            if (t != null) priced.add(t);
        }
        priced.sort(Comparator.comparing(TargetAllocationService::taxPerRupee));
        List<TrimSuggestionDto> out = new ArrayList<>();
        BigDecimal left = excess;
        for (TrimSuggestionDto t : concat(priced, unpriced)) {
            if (left.signum() <= 0) break;
            String why = t.getTaxImpact() != null
                ? "Tax of ₹" + t.getTaxImpact().getTax().setScale(0, RoundingMode.HALF_UP).toPlainString() + " on ₹"
                    + t.getSuggestedSellValue().setScale(0, RoundingMode.HALF_UP).toPlainString() + " sold — among the lowest per rupee in this class."
                : null;
            t.setSelectionReason(why);
            out.add(t);
            left = left.subtract(t.getSuggestedSellValue());
        }
        return out;
    }

    private static BigDecimal taxPerRupee(TrimSuggestionDto t) {
        if (t.getTaxImpact() == null || t.getSuggestedSellValue() == null || t.getSuggestedSellValue().signum() <= 0) {
            return new BigDecimal("999");
        }
        BigDecimal drag = t.getTaxImpact().getTax().add(t.getTaxImpact().getExitLoad() != null ? t.getTaxImpact().getExitLoad() : BigDecimal.ZERO);
        return drag.divide(t.getSuggestedSellValue(), 6, RoundingMode.HALF_UP);
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static void add(Map<AssetClass, BigDecimal> m, AssetClass c, BigDecimal v) {
        if (v != null && v.signum() > 0) m.merge(c, v, BigDecimal::add);
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }
}
