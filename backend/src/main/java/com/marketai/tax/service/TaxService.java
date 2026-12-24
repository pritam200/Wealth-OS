package com.marketai.tax.service;

import com.marketai.fundtax.FundTaxRules;
import com.marketai.income.entity.IncomeSource;
import com.marketai.ports.FundTerms;
import com.marketai.income.repository.IncomeRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.tax.dto.CapitalGainsExportRow;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.tax.lot.CapitalGainsRates;
import com.marketai.tax.lot.FyExemptionLedger;
import com.marketai.tax.lot.IncomeTaxSurcharge;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Derives a tax picture for the Indian financial year (Apr–Mar) from recorded
 * income. Exact STCG/LTCG split and slab rates need transaction-level holding
 * periods and total-income context, so figures are clearly framed as estimates.
 */
@Service
@RequiredArgsConstructor
public class TaxService {

    private final IncomeRepository incomeRepo;
    private final MfRedemptionRepository redemptionRepo;
    private final PortfolioService portfolioService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.tax.lot.LotConsumptionRepository lotConsumptionRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FundTerms fundTerms;

    public TaxResponse summary(Long userId, Integer fyStartYearArg) {
        return summary(userId, fyStartYearArg, null, null);
    }

    /**
     * @param totalIncomeArg the user's total income for the year, if they entered it; otherwise
     *                       the surcharge band is judged from income recorded here
     */
    public TaxResponse summary(Long userId, Integer fyStartYearArg, BigDecimal totalIncomeArg,
                               IncomeTaxSurcharge.Regime regime) {
        LocalDate today = LocalDate.now();
        int fyStart = fyStartYearArg != null ? fyStartYearArg
            : (today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1);
        LocalDate from = LocalDate.of(fyStart, 4, 1);
        LocalDate to   = LocalDate.of(fyStart + 1, 3, 31);

        Map<String, BigDecimal> bySource = new HashMap<>();
        for (Object[] row : incomeRepo.sumBySource(userId, from, to)) {
            bySource.merge(IncomeSource.labelOf(row[0]), (BigDecimal) row[1], BigDecimal::add);
        }
        // Capital gains come from the disposals themselves — equity SELLs replayed from the
        // ledger, MF redemptions from MfRedemption — both signed, so a loss offsets a gain.
        // "Capital Gain" income rows are not read: older versions wrote them unsigned (a loss
        // stored as a gain) and skipped them for MF redemptions, so they are neither complete
        // nor correct.
        List<MfRedemption> mfInYear = redemptionRepo.findByUserIdOrderByRedemptionDateDesc(userId).stream()
            .filter(r -> r.getRedemptionDate() != null
                && !r.getRedemptionDate().isBefore(from) && !r.getRedemptionDate().isAfter(to)
                && r.getCapitalGain() != null)
            .toList();
        // Each redemption is taxed by its fund's type: equity-oriented funds like shares; specified
        // and other funds at the slab (short-term) or 12.5% with no exemption (long-term). A fund
        // whose type is not known is priced both ways, which widens the range.
        BigDecimal mfSt = BigDecimal.ZERO, mfLt = BigDecimal.ZERO;
        BigDecimal mfSlab = BigDecimal.ZERO, mfLtNoExemption = BigDecimal.ZERO;
        BigDecimal unknownSt = BigDecimal.ZERO, unknownLt = BigDecimal.ZERO;
        List<String> unknownFunds = new ArrayList<>();
        for (MfRedemption r : mfInYear) {
            MfSplit m = mfSplit(userId, r);
            switch (m.treatment()) {
                case EQUITY_ORIENTED -> { mfSt = mfSt.add(m.st()); mfLt = mfLt.add(m.lt()); }
                case SPECIFIED, OTHER -> { mfSlab = mfSlab.add(m.st()); mfLtNoExemption = mfLtNoExemption.add(m.lt()); }
                default -> {
                    unknownSt = unknownSt.add(m.st()); unknownLt = unknownLt.add(m.lt());
                    String name = r.getFundName() != null ? r.getFundName() : r.getSymbol();
                    if (name != null && !unknownFunds.contains(name)) unknownFunds.add(name);
                }
            }
        }
        PortfolioService.RealisedEquity equity = portfolioService.realisedEquity(userId, from, to);

        SetOff g = setOff(equity.shortTerm().add(mfSt), mfSlab, equity.longTerm().add(mfLt), mfLtNoExemption);
        BigDecimal uSt = unknownSt.max(BigDecimal.ZERO), uLt = unknownLt.max(BigDecimal.ZERO);
        BigDecimal st = g.shortTerm20().add(g.shortTermSlab());
        BigDecimal lt = g.longTerm112A().add(g.longTerm112());
        BigDecimal cg = st.add(lt).add(uSt).add(uLt);

        BigDecimal legacyCg = bySource.getOrDefault(IncomeSource.CAPITAL_GAIN.getLabel(), BigDecimal.ZERO);
        BigDecimal div = bySource.getOrDefault("Dividend", BigDecimal.ZERO);
        BigDecimal intr= bySource.getOrDefault("Interest", BigDecimal.ZERO);
        BigDecimal sal = bySource.getOrDefault("Salary", BigDecimal.ZERO);

        BigDecimal totalInv = cg.add(div).add(intr);

        // Surcharge depends on total income. Entered by the user when known; otherwise only what
        // is recorded here, which can miss rent or business income and so understate the band.
        boolean entered = totalIncomeArg != null && totalIncomeArg.signum() > 0;
        BigDecimal totalIncome = entered ? totalIncomeArg : sal.add(totalInv);
        BigDecimal special = div.add(g.shortTerm20()).add(lt).add(uSt).add(uLt);
        BigDecimal exclSpecial = totalIncome.subtract(special).max(BigDecimal.ZERO);
        IncomeTaxSurcharge.Regime reg = regime != null ? regime : IncomeTaxSurcharge.Regime.NEW;
        IncomeTaxSurcharge.Rates rates = IncomeTaxSurcharge.rates(totalIncome, exclSpecial, reg);
        BigDecimal one = BigDecimal.ONE;

        // Capital gains at special rates are exact given the lots: 20% short-term, 12.5% long-term
        // (above the yearly exemption for equity), the surcharge (capped at 15% on these gains),
        // then the 4% cess. Slab-taxed income (dividends, interest, short-term gains of specified
        // and other funds) is a range — unless other income alone already reaches the 30% slab.
        BigDecimal cgTaxBase = g.shortTerm20().multiply(CapitalGainsRates.STCG_RATE)
            .add(g.longTerm112A().subtract(CapitalGainsRates.LTCG_EXEMPTION).max(BigDecimal.ZERO).multiply(CapitalGainsRates.LTCG_RATE))
            .add(g.longTerm112().multiply(CapitalGainsRates.LTCG_RATE));
        BigDecimal cgTax = CapitalGainsRates.withCess(cgTaxBase.multiply(one.add(rates.specialIncome())));
        BigDecimal otherIncome = totalIncome.subtract(totalInv).max(BigDecimal.ZERO);
        boolean topSlab = otherIncome.compareTo(IncomeTaxSurcharge.topSlabThreshold(reg, fyStart)) > 0;
        BigDecimal thirty = new BigDecimal("0.30");
        BigDecimal lowSlab = topSlab ? thirty : new BigDecimal("0.10");
        BigDecimal slabIncome = intr.add(g.shortTermSlab());
        BigDecimal unknownLow = CapitalGainsRates.withCess(uSt.multiply(CapitalGainsRates.STCG_RATE)
            .add(uLt.multiply(CapitalGainsRates.LTCG_RATE)).multiply(one.add(rates.specialIncome())));
        BigDecimal unknownHigh = CapitalGainsRates.withCess(uSt.add(uLt).multiply(thirty).multiply(one.add(rates.general())));
        BigDecimal low  = cgTax.add(unknownLow).add(slabTax(div, slabIncome, lowSlab, rates));
        BigDecimal high = cgTax.add(unknownHigh).add(slabTax(div, slabIncome, thirty, rates));

        List<String> notes = new ArrayList<>();
        notes.add(String.format("Realised capital gains: short-term ₹%s taxed at %s%%, long-term ₹%s taxed at %s%% above the ₹1.25L exemption, "
            + "plus any surcharge and 4%% health-and-education cess. Equity and MF sales are matched to purchases first-in-first-out; "
            + "losses are set off as the Act allows.",
            strip(g.shortTerm20()), CapitalGainsRates.STCG_RATE.movePointRight(2).stripTrailingZeros().toPlainString(),
            strip(g.longTerm112A()), CapitalGainsRates.LTCG_RATE.movePointRight(2).stripTrailingZeros().toPlainString()));
        if (g.shortTermSlab().signum() > 0 || g.longTerm112().signum() > 0) {
            notes.add("Debt, gold, overseas and other non-equity funds: short-term gains of ₹" + strip(g.shortTermSlab())
                + " are taxed at your slab (units of a specified debt fund bought from April 2023 are always short-term), "
                + "and long-term gains of ₹" + strip(g.longTerm112()) + " at 12.5% with no exemption.");
        }
        if (uSt.add(uLt).signum() > 0) {
            notes.add("₹" + strip(uSt.add(uLt)) + " of gains are from funds whose tax type is not known (" + String.join(", ", unknownFunds)
                + "). The low end taxes them as equity funds and the high end at the 30% slab; set each fund's tax type to narrow this.");
        }
        if (unknownSt.signum() < 0 || unknownLt.signum() < 0) {
            notes.add("Losses on funds whose tax type is not known are not set off until the type is set.");
        }
        if (g.carriedForward().signum() > 0) {
            notes.add("₹" + strip(g.carriedForward()) + " of capital losses are left after set-off and can be carried forward for eight years if the return is filed on time.");
        }
        notes.add(surchargeNote(entered, totalIncome, rates, reg));
        if (topSlab) {
            notes.add("Your other income is above ₹" + strip(IncomeTaxSurcharge.topSlabThreshold(reg, fyStart))
                + ", so dividends and interest are taxed at 30% in the " + reg.name().toLowerCase() + " regime.");
        }
        if (equity.unmatchedUnits().signum() > 0) {
            notes.add("Some recorded sales have no matching purchase in the history (" + strip(equity.unmatchedUnits())
                + " units), so their gain is not included. Add the missing purchase for a complete figure.");
        }
        BigDecimal tds = incomeRepo.sumTds(userId, from, to);
        if (tds == null) tds = BigDecimal.ZERO;
        notes.add("Dividends and FD/RD interest are added to your income at their gross amount and taxed at your slab."
            + (tds.signum() > 0 ? " ₹" + strip(tds) + " of TDS is recorded against them; that part of the tax is already paid."
                : " Any TDS on them is already paid; it is shown here only where the advice stated it."));
        notes.add("Salary shown for context (₹" + strip(sal) + ") — TDS handled by your employer.");
        if (legacyCg.signum() != 0) {
            notes.add("Capital-gain income entries of ₹" + strip(legacyCg) + " from older sales are not counted: "
                + "gains are now taken from the sale records, and those entries did not keep the sign of a loss.");
        }
        notes.add("This is an estimate range, not tax advice. Consult a CA for filing.");

        return TaxResponse.builder()
            .fyLabel("FY " + fyStart + "-" + String.valueOf(fyStart + 1).substring(2))
            .capitalGains(cg).shortTermGains(st).longTermGains(lt).dividendIncome(div).interestIncome(intr).salaryIncome(sal)
            .totalTaxableInvestmentIncome(totalInv)
            .estimatedTaxLow(low.setScale(0, RoundingMode.HALF_UP))
            .estimatedTaxHigh(high.setScale(0, RoundingMode.HALF_UP))
            .tdsDeducted(tds)
            .capitalGainsTax(cgTax)
            .slabTaxedGains(g.shortTermSlab())
            .longTermGainsWithoutExemption(g.longTerm112())
            .unknownTreatmentGains(uSt.add(uLt))
            .taxRegime(reg.name())
            .totalIncomeUsed(totalIncome.setScale(0, RoundingMode.HALF_UP))
            .totalIncomeBasis(entered ? "ENTERED" : "RECORDED")
            .slabRateLow(lowSlab).slabRateHigh(thirty)
            .surchargeRate(rates.general())
            .specialIncomeSurchargeRate(rates.specialIncome())
            .notes(notes)
            .build();
    }

    /**
     * Gains after set-off within the year, by how they are taxed.
     *
     * @param shortTerm20   equity short-term (20%)
     * @param shortTermSlab non-equity fund short-term (slab)
     * @param longTerm112A  equity long-term (12.5% above the exemption)
     * @param longTerm112   non-equity fund long-term (12.5%, no exemption)
     */
    record SetOff(BigDecimal shortTerm20, BigDecimal shortTermSlab, BigDecimal longTerm112A,
                  BigDecimal longTerm112, BigDecimal carriedForward) {}

    /**
     * A short-term loss may reduce any capital gain; a long-term loss only long-term gains. Losses
     * go first against the gains taxed hardest (slab, then 20%, then 12.5% without exemption), and
     * last against equity long-term gains, whose first ₹1.25L is exempt anyway.
     */
    static SetOff setOff(BigDecimal st20, BigDecimal stSlab, BigDecimal lt112A, BigDecimal lt112) {
        BigDecimal z = BigDecimal.ZERO;
        BigDecimal stLoss = st20.min(z).negate().add(stSlab.min(z).negate());
        BigDecimal ltLoss = lt112A.min(z).negate().add(lt112.min(z).negate());
        BigDecimal[] g = {stSlab.max(z), st20.max(z), lt112.max(z), lt112A.max(z)};
        for (int i = 0; i < 4 && stLoss.signum() > 0; i++) {
            BigDecimal used = g[i].min(stLoss); g[i] = g[i].subtract(used); stLoss = stLoss.subtract(used);
        }
        for (int i = 2; i < 4 && ltLoss.signum() > 0; i++) {
            BigDecimal used = g[i].min(ltLoss); g[i] = g[i].subtract(used); ltLoss = ltLoss.subtract(used);
        }
        return new SetOff(g[1], g[0], g[3], g[2], stLoss.add(ltLoss));
    }

    private record MfSplit(FundTaxRules.Treatment treatment, BigDecimal st, BigDecimal lt) {}

    /**
     * A redemption's gains by how they are taxed. Rows booked without a known fund type had their
     * short/long split made with the equity 12-month rule; if the type is known now, an equity fund
     * keeps that split and any other fund is re-split from its recorded lots. Without lots with
     * dates, the row stays UNKNOWN.
     */
    private MfSplit mfSplit(Long userId, MfRedemption r) {
        BigDecimal st, lt;
        // FIFO-booked rows carry the ST/LT split explicitly (including MIXED). Older rows
        // only have gainType + capitalGain — treat non-LTCG as short-term.
        if (r.getShortTermGain() != null || r.getLongTermGain() != null) {
            st = r.getShortTermGain() != null ? r.getShortTermGain() : BigDecimal.ZERO;
            lt = r.getLongTermGain() != null ? r.getLongTermGain() : BigDecimal.ZERO;
        } else if ("LTCG".equals(r.getGainType())) {
            st = BigDecimal.ZERO; lt = r.getCapitalGain();
        } else {
            st = r.getCapitalGain(); lt = BigDecimal.ZERO;
        }
        FundTaxRules.Treatment stored = FundTaxRules.parse(r.getTaxTreatment());
        if (stored != null && stored != FundTaxRules.Treatment.UNKNOWN) return new MfSplit(stored, st, lt);
        MfSplit unknown = new MfSplit(FundTaxRules.Treatment.UNKNOWN, st, lt);
        if (fundTerms == null) return unknown;
        try {
            FundTerms.Terms terms = fundTerms.terms(userId, null, r.getIsin());
            FundTaxRules.Treatment now = FundTaxRules.classify(terms.amfiCategory(), terms.taxTreatment(), r.getRedemptionDate()).treatment();
            if (now == FundTaxRules.Treatment.EQUITY_ORIENTED) return new MfSplit(now, st, lt);
            if (now == FundTaxRules.Treatment.UNKNOWN) return unknown;
            List<com.marketai.tax.lot.LotConsumption> lots = lotsOf(r);
            if (lots.isEmpty() || lots.stream().anyMatch(c -> c.isAcquisitionDateUnknown() || c.getAcquiredOn() == null)) return unknown;
            boolean listed = FundTaxRules.listed(terms.amfiCategory());
            BigDecimal reSt = BigDecimal.ZERO, reLt = BigDecimal.ZERO;
            for (var c : lots) {
                FundTaxRules.LotRule rule = FundTaxRules.lotRule(now, listed, c.getAcquiredOn(), c.getSoldOn());
                BigDecimal gain = c.getGain() != null ? c.getGain() : BigDecimal.ZERO;
                if (rule != null && rule.longTerm()) reLt = reLt.add(gain); else reSt = reSt.add(gain);
            }
            return new MfSplit(now, reSt, reLt);
        } catch (Exception e) {
            return unknown;
        }
    }

    private List<com.marketai.tax.lot.LotConsumption> lotsOf(MfRedemption r) {
        if (lotConsumptionRepo == null) return List.of();
        List<com.marketai.tax.lot.LotConsumption> lots = List.of();
        if (r.getId() != null) lots = lotConsumptionRepo.findByRedemptionIdOrderByIdAsc(r.getId());
        if (lots.isEmpty() && r.getSaleTransactionId() != null) {
            lots = lotConsumptionRepo.findBySaleTransactionIdOrderByIdAsc(r.getSaleTransactionId());
        }
        return lots;
    }

    /** Dividends and slab-taxed income at a slab rate, each with its own surcharge, plus the 4% cess. */
    private static BigDecimal slabTax(BigDecimal div, BigDecimal slabIncome, BigDecimal slab, IncomeTaxSurcharge.Rates rates) {
        BigDecimal onDiv = div.multiply(slab).multiply(BigDecimal.ONE.add(rates.specialIncome()));
        BigDecimal onInt = slabIncome.multiply(slab).multiply(BigDecimal.ONE.add(rates.general()));
        BigDecimal base = onDiv.add(onInt);
        return base.signum() <= 0 ? BigDecimal.ZERO : base.multiply(BigDecimal.ONE.add(CapitalGainsRates.CESS_RATE));
    }

    private String surchargeNote(boolean entered, BigDecimal totalIncome, IncomeTaxSurcharge.Rates rates,
                                 IncomeTaxSurcharge.Regime reg) {
        String basis = entered
            ? "the total income you entered (₹" + strip(totalIncome.setScale(0, RoundingMode.HALF_UP)) + ")"
            : "income recorded here (₹" + strip(totalIncome.setScale(0, RoundingMode.HALF_UP))
                + ": salary, dividends, interest and realised gains). Income not recorded here, such as rent or "
                + "business income, would raise it; enter your total income for the right band";
        if (rates.general().signum() == 0) {
            return "No surcharge: it starts above ₹50 lakh of total income, and this uses " + basis + ".";
        }
        String s = "Surcharge of " + pct(rates.general()) + "% on slab tax";
        if (rates.specialIncome().compareTo(rates.general()) != 0) {
            s += " and " + pct(rates.specialIncome()) + "% on tax on dividends and capital gains (capped at 15%)";
        }
        return s + ", " + reg.name().toLowerCase() + " regime, from " + basis
            + ". Marginal relief near a band threshold is not computed, so the figure can be slightly high there.";
    }

    private static String pct(BigDecimal rate) { return rate.movePointRight(2).stripTrailingZeros().toPlainString(); }

    private String strip(BigDecimal v) { return v == null ? "0" : v.stripTrailingZeros().toPlainString(); }

    /**
     * Flat, per-disposal rows for an ITR-filing tool import (ClearTax/Quicko-style).
     *
     * <p>Mutual fund redemptions carry their split in {@code MfRedemption}. Equity sales are
     * matched first-in-first-out against their purchase lots, one row per lot consumed, so each
     * row has a real acquisition date and gain type.
     *
     * <p>Exemption applied is recomputed row-by-row via {@link FyExemptionLedger}, in
     * redemption order, mirroring the same running-balance rule {@code RedemptionService} uses
     * when it books each redemption's tax — the ₹1,25,000 relief is a per-FY aggregate, not a
     * fresh allowance per sale.
     */
    public List<CapitalGainsExportRow> capitalGainsExport(Long userId, Integer fyStartYearArg) {
        LocalDate today = LocalDate.now();
        int fyStart = fyStartYearArg != null ? fyStartYearArg : FyExemptionLedger.fyStartYearFor(today);
        LocalDate from = LocalDate.of(fyStart, 4, 1);
        LocalDate to = LocalDate.of(fyStart + 1, 3, 31);

        List<MfRedemption> redemptions = redemptionRepo.findByUserIdOrderByRedemptionDateDesc(userId).stream()
            .filter(r -> r.getRedemptionDate() != null
                && !r.getRedemptionDate().isBefore(from) && !r.getRedemptionDate().isAfter(to))
            .sorted(Comparator.comparing(MfRedemption::getRedemptionDate))
            .toList();

        // Equity sales, one row per purchase lot each sale consumed, merged with MF redemptions
        // in date order so the exemption is used up in the order the gains were realised.
        record Pending(LocalDate date, CapitalGainsExportRow row, boolean lt, BigDecimal gain) {}
        List<Pending> pending = new ArrayList<>();
        for (PortfolioService.EquityDisposal e : portfolioService.realisedEquity(userId, from, to).disposals()) {
            var d = e.disposal();
            pending.add(new Pending(d.soldOn(), new CapitalGainsExportRow(e.symbol(), e.name(), e.isin(),
                d.acquisitionDateUnknown() ? null : d.acquiredOn(), d.soldOn(), d.units(),
                d.cost().setScale(2, RoundingMode.HALF_UP), d.proceeds().setScale(2, RoundingMode.HALF_UP),
                d.longTerm() ? "LTCG" : "STCG", d.gain().setScale(2, RoundingMode.HALF_UP), BigDecimal.ZERO),
                d.longTerm(), d.gain()));
        }

        for (MfRedemption r : redemptions) {
            List<com.marketai.tax.lot.LotConsumption> lots = lotsOf(r);
            FundTaxRules.Treatment treatment = mfSplit(userId, r).treatment();
            boolean equityFund = treatment == FundTaxRules.Treatment.EQUITY_ORIENTED || treatment == FundTaxRules.Treatment.UNKNOWN;
            boolean listed = !equityFund && fundTerms != null && FundTaxRules.listed(fundTerms.terms(userId, null, r.getIsin()).amfiCategory());
            if (!lots.isEmpty()) {
                for (var c : lots) {
                    boolean longTerm = c.isLongTerm();
                    if (!equityFund && !c.isAcquisitionDateUnknown()) {
                        FundTaxRules.LotRule rule = FundTaxRules.lotRule(treatment, listed, c.getAcquiredOn(), c.getSoldOn());
                        if (rule != null) longTerm = rule.longTerm();
                    }
                    pending.add(new Pending(c.getSoldOn(), new CapitalGainsExportRow(
                        r.getSymbol(), r.getFundName(), r.getIsin(),
                        c.isAcquisitionDateUnknown() ? null : c.getAcquiredOn(),
                        c.getSoldOn(), c.getUnitsConsumed(), c.getCostBasis(), c.getSaleProceeds(),
                        longTerm ? "LTCG" : "STCG", c.getGain(), BigDecimal.ZERO),
                        longTerm && equityFund, c.getGain()));
                }
                continue;
            }
            LocalDate acquiredOn = r.getHoldingPeriodDays() != null
                ? r.getRedemptionDate().minusDays(r.getHoldingPeriodDays()) : null;
            // MIXED fallback without persisted LotConsumption rows: avoid duplicating total units
            // or emitting null acquisition/sale values on both rows.
            if (r.getShortTermGain() != null || r.getLongTermGain() != null) {
                BigDecimal st = r.getShortTermGain() != null ? r.getShortTermGain() : BigDecimal.ZERO;
                BigDecimal lt = r.getLongTermGain() != null ? r.getLongTermGain() : BigDecimal.ZERO;
                boolean hasSt = st.signum() != 0;
                boolean hasLt = lt.signum() != 0;
                if (hasSt && hasLt) {
                    BigDecimal totalAbs = st.abs().add(lt.abs());
                    BigDecimal ltShare = totalAbs.signum() > 0
                        ? lt.abs().divide(totalAbs, 6, RoundingMode.HALF_UP)
                        : new BigDecimal("0.5");
                    BigDecimal qty = r.getUnitsRedeemed();
                    BigDecimal cost = r.getInvestedValueAtRedemption();
                    BigDecimal proceeds = r.getRedeemedAmount();
                    BigDecimal ltQty = qty != null ? qty.multiply(ltShare).setScale(4, RoundingMode.HALF_UP) : null;
                    BigDecimal stQty = qty != null ? qty.subtract(ltQty) : null;
                    BigDecimal ltCost = cost != null ? cost.multiply(ltShare).setScale(2, RoundingMode.HALF_UP) : null;
                    BigDecimal stCost = cost != null ? cost.subtract(ltCost) : null;
                    BigDecimal ltProc = proceeds != null ? proceeds.multiply(ltShare).setScale(2, RoundingMode.HALF_UP) : null;
                    BigDecimal stProc = proceeds != null ? proceeds.subtract(ltProc) : null;
                    pending.add(new Pending(r.getRedemptionDate(), new CapitalGainsExportRow(
                        r.getSymbol(), r.getFundName(), r.getIsin(), null, r.getRedemptionDate(),
                        stQty, stCost, stProc, "STCG", st, BigDecimal.ZERO), false, st));
                    pending.add(new Pending(r.getRedemptionDate(), new CapitalGainsExportRow(
                        r.getSymbol(), r.getFundName(), r.getIsin(), acquiredOn, r.getRedemptionDate(),
                        ltQty, ltCost, ltProc, "LTCG", lt, BigDecimal.ZERO), equityFund, lt));
                } else if (hasSt) {
                    pending.add(new Pending(r.getRedemptionDate(), new CapitalGainsExportRow(
                        r.getSymbol(), r.getFundName(), r.getIsin(), acquiredOn, r.getRedemptionDate(),
                        r.getUnitsRedeemed(), r.getInvestedValueAtRedemption(), r.getRedeemedAmount(),
                        "STCG", st, BigDecimal.ZERO), false, st));
                } else if (hasLt) {
                    pending.add(new Pending(r.getRedemptionDate(), new CapitalGainsExportRow(
                        r.getSymbol(), r.getFundName(), r.getIsin(), acquiredOn, r.getRedemptionDate(),
                        r.getUnitsRedeemed(), r.getInvestedValueAtRedemption(), r.getRedeemedAmount(),
                        "LTCG", lt, BigDecimal.ZERO), equityFund, lt));
                }
            } else {
                BigDecimal gain = r.getCapitalGain() == null ? BigDecimal.ZERO : r.getCapitalGain();
                pending.add(new Pending(r.getRedemptionDate(), new CapitalGainsExportRow(
                    r.getSymbol(), r.getFundName(), r.getIsin(),
                    acquiredOn, r.getRedemptionDate(),
                    r.getUnitsRedeemed(), r.getInvestedValueAtRedemption(), r.getRedeemedAmount(),
                    r.getGainType(), gain, BigDecimal.ZERO), "LTCG".equals(r.getGainType()) && equityFund, gain));
            }
        }

        FyExemptionLedger ledger = FyExemptionLedger.empty(from);
        pending.sort(Comparator.comparing(Pending::date)); // stable: same-day rows keep their order
        List<CapitalGainsExportRow> out = new ArrayList<>();
        for (Pending p : pending) {
            BigDecimal exemptionUsed = BigDecimal.ZERO;
            if (p.lt() && p.gain().signum() > 0) {
                exemptionUsed = p.gain().min(ledger.remainingExemption());
                ledger = ledger.plus(p.gain());
            }
            CapitalGainsExportRow r = p.row();
            out.add(new CapitalGainsExportRow(r.assetSymbol(), r.assetName(), r.isin(), r.acquisitionDate(),
                r.saleDate(), r.quantity(), r.acquisitionValue(), r.saleValue(), r.gainType(), r.gainOrLoss(),
                exemptionUsed.setScale(2, RoundingMode.HALF_UP)));
        }
        return out;
    }
}
