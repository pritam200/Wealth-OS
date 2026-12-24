package com.marketai.rebalancing.service;

import com.marketai.market.entity.Stock;
import com.marketai.market.repository.StockRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.recommendation.dto.PortfolioContext;
import com.marketai.recommendation.service.PortfolioContextService;
import com.marketai.rebalancing.dto.AssetClassExposure;
import com.marketai.rebalancing.dto.RebalancingSuggestionsResponse;
import com.marketai.rebalancing.dto.TaxImpactDto;
import com.marketai.rebalancing.dto.TrimSuggestionDto;
import com.marketai.decision.model.Dimension;
import com.marketai.decision.scoring.StockFundamentals;
import com.marketai.decision.scoring.StockScorer;
import com.marketai.tax.lot.CapitalGainsRates;
import com.marketai.tax.lot.DisposalCalculator;
import com.marketai.tax.lot.FyExemptionLedger;
import com.marketai.tax.lot.TaxLot;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.ports.FundTerms;
import com.marketai.tax.service.TaxService;
import com.marketai.tracking.entity.OtherAsset;
import com.marketai.tracking.repository.OtherAssetRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Read-only concentration-risk report built entirely from real holdings and, where a sell is
 * suggested, real tax-lot history — never an executed trade and never an invented number.
 *
 * <p>The competitor research this feature is scoped from ("Basket/allocation rebalancing
 * suggestions") explicitly warns that a wrong tax-aware sell suggestion is worse than none, and
 * separately that the tax-lot engine must be battle-tested first. This class therefore never
 * computes tax itself — every rupee of tax shown comes from {@link DisposalCalculator} against
 * this holding's own FIFO-replayed lots. Drift from the user's own target mix is
 * {@link TargetAllocationService}'s job. What this adds on top of the concentration flags
 * {@link PortfolioContextService} already computes is: which specific holding to trim (preferring
 * the lower-quality one within a flagged sector, per the decision engine's fundamentals dimension), how much, and what
 * that specific sale would actually cost in tax.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RebalancingService {

    private static final BigDecimal SINGLE_STOCK_PCT_OF_ASSETS_HIGH = new BigDecimal("10.0");
    private static final BigDecimal SINGLE_STOCK_PCT_OF_EQUITY_HIGH = new BigDecimal("25.0");
    private static final BigDecimal SECTOR_PCT_OF_EQUITY_HIGH = new BigDecimal("30.0");

    private final PortfolioContextService portfolioContextService;
    private final StockRepository stockRepository;
    private final TransactionRepository transactionRepository;
    private final OtherAssetRepository otherAssetRepository;
    private final DisposalCalculator disposalCalculator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TaxService taxService;

    /** What this year's tax picture contributes to a sale's tax: exemption already used, and the surcharge. */
    record TaxContext(FyExemptionLedger ledger, BigDecimal surcharge, String note) {}

    TaxContext taxContext(Long userId) {
        LocalDate today = LocalDate.now();
        if (taxService != null) {
            try {
                TaxResponse t = taxService.summary(userId, null);
                BigDecimal realisedLt = nz(t.getLongTermGains());
                BigDecimal surcharge = nz(t.getSpecialIncomeSurchargeRate());
                String basis = "ENTERED".equals(t.getTotalIncomeBasis()) ? "your entered total income"
                    : "income recorded here (income not recorded here would raise it)";
                return new TaxContext(new FyExemptionLedger(FyExemptionLedger.fyStartYearFor(today), realisedLt),
                    surcharge,
                    "Tax figures below count the ₹" + realisedLt.setScale(0, RoundingMode.HALF_UP).toPlainString()
                        + " of long-term gains already realised this financial year against the ₹1.25L exemption, and a "
                        + surcharge.movePointRight(2).stripTrailingZeros().toPlainString()
                        + "% surcharge judged from " + basis + ".");
            } catch (Exception e) {
                log.warn("Rebalancing: tax context unavailable for user {}: {}", userId, e.getMessage());
            }
        }
        return new TaxContext(FyExemptionLedger.empty(today), BigDecimal.ZERO,
            "Tax figures below assume no other long-term equity gains have already been "
                + "realised this financial year and no income-tax surcharge applies — this year's "
                + "tax picture could not be read, so actual tax payable may be higher.");
    }

    @Transactional(readOnly = true)
    public RebalancingSuggestionsResponse build(Long userId) {
        PortfolioContext ctx = portfolioContextService.build(userId);
        List<Holding> holdings = portfolioContextService.getAllHoldings(userId);

        List<String> gaps = new ArrayList<>(ctx.getDataGaps() != null ? ctx.getDataGaps() : List.of());

        List<AssetClassExposure> breakdown = assetClassBreakdown(userId, ctx);

        TaxContext tc = taxContext(userId);
        List<TrimSuggestionDto> suggestions = new ArrayList<>();
        if (ctx.getConcentrationFlags() != null) {
            for (PortfolioContext.Flag flag : ctx.getConcentrationFlags()) {
                try {
                    TrimSuggestionDto s = buildSuggestion(flag, ctx, holdings, tc);
                    if (s != null) suggestions.add(s);
                } catch (Exception e) {
                    log.warn("Rebalancing: could not build a trim suggestion for flag {} ({}): {}",
                        flag.getType(), flag.getLabel(), e.getMessage());
                }
            }
        }

        if (!suggestions.isEmpty()) gaps.add(tc.note());

        return RebalancingSuggestionsResponse.builder()
            .generatedAt(LocalDateTime.now())
            .totalAssets(ctx.getTotalAssets())
            .assetClassBreakdown(breakdown)
            .sectorBreakdown(ctx.getSectorExposures())
            .concentrationFlags(ctx.getConcentrationFlags())
            .trimSuggestions(suggestions)
            .dataGaps(gaps)
            .scopeNote("Shows your current allocation and flags concentration against conventional "
                + "portfolio-construction guidelines. Drift from your own target mix is in the target-mix plan. "
                + "Nothing here is executed; every suggestion is a read-only idea with its real tax cost, never an "
                + "estimate.")
            .build();
    }

    private List<AssetClassExposure> assetClassBreakdown(Long userId, PortfolioContext ctx) {
        BigDecimal totalAssets = nz(ctx.getTotalAssets());
        BigDecimal debtValue = nz(ctx.getFdValue()).add(nz(ctx.getRdValue())).add(nz(ctx.getEpfValue()));
        BigDecimal goldValue = goldValue(userId);
        BigDecimal otherLessGold = nz(ctx.getOtherAssetsValue()).subtract(goldValue).max(BigDecimal.ZERO);

        List<AssetClassExposure> out = new ArrayList<>();
        addIfPositive(out, "Equity (direct stocks)", nz(ctx.getStocksValue()), totalAssets);
        addIfPositive(out, "Mutual funds", nz(ctx.getMfValue()), totalAssets);
        addIfPositive(out, "Debt (FD/RD/EPF)", debtValue, totalAssets);
        addIfPositive(out, "Gold", goldValue, totalAssets);
        addIfPositive(out, "Cash", nz(ctx.getCashValue()), totalAssets);
        addIfPositive(out, "Other", otherLessGold, totalAssets);
        out.sort(Comparator.comparing(AssetClassExposure::getValue, Comparator.reverseOrder()));
        return out;
    }

    private void addIfPositive(List<AssetClassExposure> out, String label, BigDecimal value, BigDecimal totalAssets) {
        if (value.signum() <= 0) return;
        out.add(AssetClassExposure.builder()
            .label(label).value(value.setScale(2, RoundingMode.HALF_UP))
            .percentOfTotalAssets(pct(value, totalAssets))
            .build());
    }

    /** Gold specifically, from {@code other_assets.category = 'gold'} — real recorded data, not an estimate. */
    BigDecimal goldValue(Long userId) {
        return otherAssetRepository.findByUserIdOrderByCreatedAtDesc(userId).stream()
            .filter(a -> a.getCategory() != null && a.getCategory().trim().equalsIgnoreCase("gold"))
            .map(OtherAsset::getValue)
            .filter(v -> v != null)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private TrimSuggestionDto buildSuggestion(PortfolioContext.Flag flag, PortfolioContext ctx, List<Holding> holdings, TaxContext tc) {
        if ("SINGLE_STOCK".equals(flag.getType())) {
            return buildSingleStockSuggestion(flag, ctx, holdings, tc);
        }
        if ("SECTOR".equals(flag.getType())) {
            return buildSectorSuggestion(flag, ctx, holdings, tc);
        }
        return null; // ASSET_ALLOCATION / LEVERAGE aren't tied to one sellable holding
    }

    private TrimSuggestionDto buildSingleStockSuggestion(PortfolioContext.Flag flag, PortfolioContext ctx, List<Holding> holdings, TaxContext tc) {
        Holding h = findByDisplayLabel(flag.getLabel(), holdings);
        if (h == null || h.getCurrentPrice() == null || h.getCurrentPrice().signum() <= 0) return null;

        BigDecimal currentValue = h.getCurrentValue();
        BigDecimal totalAssets = nz(ctx.getTotalAssets());
        BigDecimal equityValue = nz(ctx.getStocksValue()).add(nz(ctx.getMfValue()));

        Double pctOfAssets = pct(currentValue, totalAssets);
        Double pctOfEquity = pct(currentValue, equityValue);

        BigDecimal excessValue;
        String basis;
        Double currentPercent;
        if (pctOfAssets != null && BigDecimal.valueOf(pctOfAssets).compareTo(SINGLE_STOCK_PCT_OF_ASSETS_HIGH) > 0) {
            // Sale proceeds stay in total assets (as cash), so the denominator doesn't move.
            BigDecimal target = totalAssets.multiply(SINGLE_STOCK_PCT_OF_ASSETS_HIGH).divide(BigDecimal.valueOf(100));
            excessValue = currentValue.subtract(target);
            basis = "10% of total assets guideline";
            currentPercent = pctOfAssets;
        } else if (pctOfEquity != null && BigDecimal.valueOf(pctOfEquity).compareTo(SINGLE_STOCK_PCT_OF_EQUITY_HIGH) > 0) {
            // Proceeds leave the equity book, so the book shrinks with the sale.
            excessValue = sellToReachShare(currentValue, equityValue, SINGLE_STOCK_PCT_OF_EQUITY_HIGH);
            basis = "25% of equity-book guideline";
            currentPercent = pctOfEquity;
        } else {
            return null; // flag no longer reproducible against fresh numbers — don't guess
        }

        excessValue = excessValue.min(currentValue).max(BigDecimal.ZERO);
        if (excessValue.signum() <= 0) return null;

        return sizeAndPrice(flag.getType(), flag.getLabel(), h, excessValue, currentValue, currentPercent, basis,
            flag.getMessage(), "Only holding flagged.", tc);
    }

    private TrimSuggestionDto buildSectorSuggestion(PortfolioContext.Flag flag, PortfolioContext ctx, List<Holding> holdings, TaxContext tc) {
        String sector = flag.getLabel();
        PortfolioContext.Exposure sectorExposure = ctx.getSectorExposures() == null ? null
            : ctx.getSectorExposures().stream().filter(e -> sector.equals(e.getLabel())).findFirst().orElse(null);
        if (sectorExposure == null || sectorExposure.getPercentOfEquity() == null
                || sectorExposure.getPercentOfEquity() <= 0) return null;

        // Known-sector equity book, backed out from the flag's own numbers rather than a second
        // recomputation, so this can never disagree with what the flag actually says.
        BigDecimal knownSectorBook = sectorExposure.getValue()
            .multiply(BigDecimal.valueOf(100))
            .divide(BigDecimal.valueOf(sectorExposure.getPercentOfEquity()), 2, RoundingMode.HALF_UP);
        BigDecimal sectorExcess = sellToReachShare(sectorExposure.getValue(), knownSectorBook, SECTOR_PCT_OF_EQUITY_HIGH)
            .max(BigDecimal.ZERO);
        if (sectorExcess.signum() <= 0) return null;

        List<Holding> members = new ArrayList<>();
        for (Holding h : holdings) {
            if (PortfolioContextService.isMf(h)) continue;
            if (h.getSymbol() == null) continue;
            Optional<Stock> s = safeFindStock(h.getSymbol());
            if (s.isPresent() && sector.equals(s.get().getSector())) members.add(h);
        }
        if (members.isEmpty()) return null;

        Holding chosen = pickLowestQuality(members);
        String selectionReason = qualitySelectionReason(members, chosen);

        if (chosen.getCurrentPrice() == null || chosen.getCurrentPrice().signum() <= 0) return null;
        BigDecimal currentValue = chosen.getCurrentValue();
        BigDecimal excessValue = sectorExcess.min(currentValue).max(BigDecimal.ZERO);
        if (excessValue.signum() <= 0) return null;

        String note = excessValue.compareTo(sectorExcess) < 0
            ? " Trimming this alone will not fully resolve the sector concentration — "
              + chosen.getSymbol() + " is worth less than the full excess; consider trimming another "
              + sector + " holding too."
            : "";

        return sizeAndPrice(flag.getType(), sector, chosen, excessValue, currentValue,
            sectorExposure.getPercentOfEquity(), "30% of known-sector equity guideline",
            flag.getMessage() + note, selectionReason, tc);
    }

    /** Among the flagged sector's holdings, the one whose disclosed fundamentals are weakest — so a
     *  correlation-risk trim also improves average holding quality rather than being arbitrary. */
    private Holding pickLowestQuality(List<Holding> members) {
        Holding worst = null;
        double worstScore = Double.POSITIVE_INFINITY;
        for (Holding h : members) {
            Optional<Stock> s = safeFindStock(h.getSymbol());
            if (s.isEmpty()) continue;
            Dimension q = quality(s.get());
            if (!q.usable()) continue;
            if (q.score() < worstScore) {
                worstScore = q.score();
                worst = h;
            }
        }
        if (worst != null) return worst;
        // No usable quality signal for any member — fall back to the largest holding, since
        // trimming it makes the most difference and nothing here is guessed.
        return members.stream().max(Comparator.comparing(Holding::getCurrentValue)).orElse(members.get(0));
    }

    /** The same sector-aware fundamentals score the investment decision uses (ROE, D/E, cash conversion). */
    private static Dimension quality(Stock s) {
        return StockScorer.fundamentals(StockFundamentals.fromStock(s));
    }

    private String qualitySelectionReason(List<Holding> members, Holding chosen) {
        if (members.size() == 1) return "Only " + chosen.getSymbol() + " in this sector is held.";
        Optional<Stock> s = safeFindStock(chosen.getSymbol());
        if (s.isPresent()) {
            Dimension q = quality(s.get());
            if (q.usable()) {
                String why = q.findings().isEmpty() ? "fundamentals score " + q.score() : String.join("; ", q.findings());
                return chosen.getSymbol() + " picked to trim: " + why
                    + " — the weakest quality signal among your " + members.size() + " holdings in this sector.";
            }
        }
        return chosen.getSymbol() + " picked to trim as the largest holding in this sector "
            + "(quality data unavailable for the others to compare).";
    }

    TrimSuggestionDto sizeAndPrice(String triggerType, String triggerLabel, Holding h,
                                           BigDecimal excessValue, BigDecimal currentValue,
                                           Double currentPercent, String basis, String reason,
                                           String selectionReason, TaxContext tc) {
        return sizeAndPrice(triggerType, triggerLabel, h, excessValue, currentValue, currentPercent, basis, reason,
            selectionReason, tc, false, null);
    }

    /**
     * @param fund     an equity-oriented mutual fund: its exit load applies, and an unknown one is said so
     * @param exitLoad the fund's schedule; null when not entered
     */
    TrimSuggestionDto sizeAndPrice(String triggerType, String triggerLabel, Holding h,
                                   BigDecimal excessValue, BigDecimal currentValue,
                                   Double currentPercent, String basis, String reason,
                                   String selectionReason, TaxContext tc, boolean fund, FundTerms.ExitLoad exitLoad) {
        BigDecimal price = h.getCurrentPrice();
        BigDecimal unitsToSell = excessValue.divide(price, 4, RoundingMode.DOWN)
            .min(h.getQuantity()).max(BigDecimal.ZERO);
        if (unitsToSell.signum() <= 0) return null;
        BigDecimal sellValue = unitsToSell.multiply(price).setScale(2, RoundingMode.HALF_UP);

        TrimSuggestionDto.TrimSuggestionDtoBuilder builder = TrimSuggestionDto.builder()
            .triggerType(triggerType).triggerLabel(triggerLabel)
            .symbol(h.getSymbol()).name(h.getName())
            .currentValue(currentValue).currentPercent(currentPercent).basis(basis)
            .suggestedSellUnits(unitsToSell).suggestedSellValue(sellValue)
            .reason(reason).selectionReason(selectionReason);

        List<Transaction> txns = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
        List<TaxLot> openLots = openLotsFifo(txns);
        if (openLots.isEmpty()) {
            builder.taxImpactGap("No purchase-transaction history recorded for this holding, so the "
                + "real tax-lot cost basis is unknown — tax impact is not shown rather than estimated.");
            return builder.build();
        }

        TaxImpactDto tax = computeTaxImpact(openLots, unitsToSell, price, tc, exitLoad);
        if (fund && exitLoad == null) {
            List<String> caveats = new ArrayList<>(tax.getCaveats() != null ? tax.getCaveats() : List.of());
            caveats.add("This fund's exit load is not entered, so none is included; check its scheme documents.");
            tax.setCaveats(caveats);
        }
        builder.taxImpact(tax);
        return builder.build();
    }

    private TaxImpactDto computeTaxImpact(List<TaxLot> openLots, BigDecimal unitsToSell, BigDecimal price, TaxContext tc,
                                          FundTerms.ExitLoad exitLoad) {
        LocalDate today = LocalDate.now();
        DisposalCalculator.DisposalResult r = disposalCalculator.sell(
            openLots, unitsToSell, price, today,
            exitLoad != null && !exitLoad.none() ? exitLoad.rate() : null,
            exitLoad != null ? exitLoad.days() : 0,
            tc.ledger(), tc.surcharge());

        List<String> caveats = new ArrayList<>();
        boolean hasPreGrandfatherLot = openLots.stream()
            .anyMatch(l -> l.acquiredOn() != null && !l.acquiredOn().isAfter(CapitalGainsRates.GRANDFATHER_DATE));
        if (hasPreGrandfatherLot) {
            caveats.add("Some units were acquired on or before 31 Jan 2018 and grandfathering "
                + "(step-up to that date's fair market value) is not applied — the fair market "
                + "value on that date is not recorded, so this may overstate the gain slightly.");
        }

        return TaxImpactDto.builder()
            .unitsSold(r.unitsSold())
            .grossProceeds(r.grossProceeds())
            .exitLoad(r.exitLoad())
            .shortTermGain(r.shortTermGain())
            .longTermGain(r.longTermGain())
            .exemptionUsed(r.exemptionUsed())
            .tax(r.tax())
            .netProceeds(r.netProceeds())
            .deferralAdvice(r.deferralAdvice())
            .caveats(caveats)
            .build();
    }

    /**
     * Replays the FIFO-ordered BUY/SELL ledger to recover the lots that are still open today —
     * FIFO because that is both the statutory default for units and what {@code DisposalCalculator}
     * itself assumes. This never re-derives cost basis math; it only reconstructs which lots exist.
     */
    private List<TaxLot> openLotsFifo(List<Transaction> txns) {
        return com.marketai.tax.lot.FifoLedger.replay(txns.stream().map(com.marketai.tax.lot.FifoLedger.Trade::of).toList()).openLots();
    }

    private Optional<Stock> safeFindStock(String symbol) {
        try {
            return stockRepository.findBySymbol(symbol);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Same stripping convention {@code PortfolioContextService} uses for stock exposure labels. */
    private Holding findByDisplayLabel(String label, List<Holding> holdings) {
        if (label == null) return null;
        for (Holding h : holdings) {
            if (PortfolioContextService.isMf(h) || h.getSymbol() == null) continue;
            String stripped = h.getSymbol().replace(".NS", "").replace(".BO", "");
            if (stripped.equalsIgnoreCase(label)) return h;
        }
        return null;
    }

    /**
     * How much of a position worth {@code value} to sell so it becomes {@code sharePct}% of a book
     * worth {@code book} — when the sold amount leaves the book too. Solving
     * (value − x) / (book − x) = p gives x = (value − p·book) / (1 − p). The simpler
     * value − p·book undersells: a ₹40k stock in a ₹100k book trimmed by ₹15k is still 29% of
     * what remains, so following the suggestion left the flag in place.
     */
    static BigDecimal sellToReachShare(BigDecimal value, BigDecimal book, BigDecimal sharePct) {
        BigDecimal p = sharePct.divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP);
        return value.subtract(p.multiply(book))
            .divide(BigDecimal.ONE.subtract(p), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) { return v != null ? v : BigDecimal.ZERO; }

    private static Double pct(BigDecimal part, BigDecimal whole) {
        if (part == null || whole == null || whole.compareTo(BigDecimal.ZERO) <= 0) return null;
        return part.divide(whole, 6, RoundingMode.HALF_UP).doubleValue() * 100;
    }
}
