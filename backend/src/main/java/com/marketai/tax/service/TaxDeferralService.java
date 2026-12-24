package com.marketai.tax.service;

import com.marketai.fundtax.FundTaxRules;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.ports.FundTerms;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.tax.lot.CapitalGainsRates;
import com.marketai.tax.lot.FifoLedger;
import com.marketai.tax.lot.FyExemptionLedger;
import com.marketai.tax.lot.TaxLot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lots in profit that are still short-term but turn long-term soon: if the holder means to sell,
 * waiting until that date changes the tax. The figures come from the holding's own FIFO lots, its
 * current price, this year's realised gains and the surcharge band — nothing is assumed about a
 * sale that has not been decided, and no sale is recommended.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TaxDeferralService {

    public static final int DEFAULT_WINDOW_DAYS = 90;
    public static final int MAX_WINDOW_DAYS = 365;

    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final TaxService taxService;

    @Autowired(required = false)
    private FundTerms fundTerms;

    /**
     * @param taxNowLow/High the tax if sold today; a range when the gain is slab-taxed
     * @param taxIfWait      the tax if sold on {@code longTermOn}, at today's price
     * @param savingLow/High {@code taxNow − taxIfWait}; savingLow can be negative when a low slab
     *                       would beat the 12.5% long-term rate
     * @param exitLoadAvoided exit load that waiting also avoids; null when none or not entered
     */
    public record Candidate(String symbol, String name, String fundTaxType, BigDecimal units, BigDecimal gain,
                            LocalDate longTermOn, long daysToWait, BigDecimal taxNowLow, BigDecimal taxNowHigh,
                            BigDecimal taxIfWait, BigDecimal savingLow, BigDecimal savingHigh,
                            BigDecimal exitLoadAvoided, String note) {}

    public record Response(LocalDate asOf, int windowDays, List<Candidate> candidates, List<String> notes) {}

    /** This year's figures that decide a sale's tax. */
    record Context(BigDecimal specialSurcharge, BigDecimal generalSurcharge, BigDecimal slabLow, BigDecimal slabHigh,
                   BigDecimal realisedEquityLongTerm, int fyStartYear) {

        static Context of(TaxResponse t, LocalDate today) {
            BigDecimal lt = nz(t.getLongTermGains()).subtract(nz(t.getLongTermGainsWithoutExemption())).max(BigDecimal.ZERO);
            return new Context(nz(t.getSpecialIncomeSurchargeRate()), nz(t.getSurchargeRate()),
                t.getSlabRateLow() != null ? t.getSlabRateLow() : new BigDecimal("0.10"),
                t.getSlabRateHigh() != null ? t.getSlabRateHigh() : new BigDecimal("0.30"),
                lt, FyExemptionLedger.fyStartYearFor(today));
        }

        /** Exemption left on the day the lot turns long-term: this year's balance, or a fresh one next year. */
        BigDecimal exemptionOn(LocalDate date) {
            if (FyExemptionLedger.fyStartYearFor(date) != fyStartYear) return CapitalGainsRates.LTCG_EXEMPTION;
            return CapitalGainsRates.LTCG_EXEMPTION.subtract(realisedEquityLongTerm).max(BigDecimal.ZERO);
        }
    }

    @Transactional(readOnly = true)
    public Response candidates(Long userId, Integer windowDaysArg) {
        int window = windowDaysArg == null ? DEFAULT_WINDOW_DAYS : Math.max(1, Math.min(MAX_WINDOW_DAYS, windowDaysArg));
        LocalDate today = LocalDate.now();
        Context ctx = Context.of(taxService.summary(userId, null), today);

        List<Candidate> out = new ArrayList<>();
        List<String> unknownFunds = new ArrayList<>();
        for (Holding h : holdingRepository.findOpenByUserIdWithPortfolio(userId)) {
            BigDecimal price = h.getCurrentPrice();
            if (price == null || price.signum() <= 0 || h.getId() == null) continue;
            boolean fund = isFund(h);
            FundTaxRules.Treatment treatment = FundTaxRules.Treatment.EQUITY_ORIENTED;
            boolean listed = true;
            FundTerms.ExitLoad exitLoad = null;
            if (fund) {
                FundTerms.Terms terms = terms(userId, h);
                treatment = FundTaxRules.classify(terms.amfiCategory(), terms.taxTreatment(), today).treatment();
                listed = FundTaxRules.listed(terms.amfiCategory());
                exitLoad = terms.exitLoad();
                if (treatment == FundTaxRules.Treatment.UNKNOWN) {
                    unknownFunds.add(h.getName() != null ? h.getName() : h.getSymbol());
                    continue;
                }
            }
            List<Transaction> txns = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
            if (txns.isEmpty()) continue;
            List<TaxLot> lots = FifoLedger.replay(txns.stream().map(FifoLedger.Trade::of).toList()).openLots();
            out.addAll(evaluate(h.getSymbol(), h.getName(), fund ? treatment : null, listed, exitLoad, lots, price, today, window, ctx));
        }
        out.sort(Comparator.comparing(Candidate::savingHigh).reversed());

        List<String> notes = new ArrayList<>();
        notes.add("Only for units you already mean to sell: waiting is not a reason to sell, and the price can move "
            + "by more than the tax saved while you wait. Figures use today's price.");
        notes.add("Each figure assumes this is the only long-term sale using the ₹1.25L exemption on that date; "
            + "₹" + ctx.realisedEquityLongTerm().setScale(0, RoundingMode.HALF_UP).toPlainString()
            + " of equity long-term gains are already realised this financial year. A date in the next financial year gets a fresh exemption.");
        if (ctx.specialSurcharge().signum() > 0) {
            notes.add("Includes a " + ctx.specialSurcharge().movePointRight(2).stripTrailingZeros().toPlainString()
                + "% surcharge on capital gains, from this year's tax summary, plus 4% cess.");
        }
        if (!unknownFunds.isEmpty()) {
            notes.add("Not checked because their tax type is not known: " + String.join(", ", unknownFunds)
                + ". Set each fund's tax type to include it.");
        }
        return new Response(today, window, out, notes);
    }

    /** Candidates in one holding, one per date on which some of its lots turn long-term. */
    static List<Candidate> evaluate(String symbol, String name, FundTaxRules.Treatment fundTreatment, boolean listed,
                                    FundTerms.ExitLoad exitLoad, List<TaxLot> lots, BigDecimal price,
                                    LocalDate today, int window, Context ctx) {
        FundTaxRules.Treatment treatment = fundTreatment != null ? fundTreatment : FundTaxRules.Treatment.EQUITY_ORIENTED;
        record Acc(BigDecimal units, BigDecimal gain, BigDecimal loadAvoided) {}
        Map<LocalDate, Acc> byDate = new TreeMap<>();
        for (TaxLot lot : lots) {
            if (lot.acquisitionDateUnknown() || lot.acquiredOn() == null || lot.units() == null || lot.units().signum() <= 0) continue;
            FundTaxRules.LotRule now = FundTaxRules.lotRule(treatment, listed, lot.acquiredOn(), today);
            if (now == null || now.longTerm()) continue;
            LocalDate longTermOn = longTermOn(treatment, listed, lot.acquiredOn());
            if (longTermOn == null) continue;
            long wait = ChronoUnit.DAYS.between(today, longTermOn);
            if (wait <= 0 || wait > window) continue;
            BigDecimal gain = price.subtract(lot.effectiveCostPerUnit(price)).multiply(lot.units());
            if (gain.signum() <= 0) continue;
            BigDecimal load = BigDecimal.ZERO;
            if (exitLoad != null && exitLoad.applies(ChronoUnit.DAYS.between(lot.acquiredOn(), today))
                    && !exitLoad.applies(ChronoUnit.DAYS.between(lot.acquiredOn(), longTermOn))) {
                load = lot.units().multiply(price).multiply(exitLoad.rate());
            }
            Acc prev = byDate.get(longTermOn);
            byDate.put(longTermOn, prev == null ? new Acc(lot.units(), gain, load)
                : new Acc(prev.units().add(lot.units()), prev.gain().add(gain), prev.loadAvoided().add(load)));
        }

        BigDecimal one = BigDecimal.ONE;
        BigDecimal cess = one.add(CapitalGainsRates.CESS_RATE);
        BigDecimal special = one.add(ctx.specialSurcharge());
        List<Candidate> out = new ArrayList<>();
        for (var e : byDate.entrySet()) {
            LocalDate on = e.getKey();
            BigDecimal gain = e.getValue().gain();
            BigDecimal nowLow, nowHigh, later;
            String note;
            if (treatment == FundTaxRules.Treatment.EQUITY_ORIENTED) {
                nowLow = nowHigh = gain.multiply(CapitalGainsRates.STCG_RATE).multiply(special).multiply(cess);
                BigDecimal exemption = ctx.exemptionOn(on);
                later = gain.subtract(exemption).max(BigDecimal.ZERO).multiply(CapitalGainsRates.LTCG_RATE).multiply(special).multiply(cess);
                note = "From " + on + " this gain is long-term: 12.5% above the ₹1.25L yearly exemption (₹"
                    + exemption.setScale(0, RoundingMode.HALF_UP).toPlainString() + " left then) instead of 20% now.";
            } else {
                BigDecimal general = one.add(ctx.generalSurcharge());
                nowLow = gain.multiply(ctx.slabLow()).multiply(general).multiply(cess);
                nowHigh = gain.multiply(ctx.slabHigh()).multiply(general).multiply(cess);
                later = gain.multiply(CapitalGainsRates.LTCG_RATE).multiply(special).multiply(cess);
                note = "From " + on + " this gain is long-term: 12.5% with no exemption, instead of your slab rate now.";
            }
            BigDecimal savingLow = nowLow.subtract(later), savingHigh = nowHigh.subtract(later);
            BigDecimal load = e.getValue().loadAvoided();
            if (savingHigh.signum() <= 0 && load.signum() <= 0) continue;
            if (savingLow.signum() < 0) note += " At a slab below 12.5% selling now would cost less tax.";
            if (load.signum() > 0) note += " Waiting also passes the exit-load period.";
            out.add(new Candidate(symbol, name, fundTreatment != null ? fundTreatment.name() : null,
                e.getValue().units().stripTrailingZeros(), r0(gain), on, ChronoUnit.DAYS.between(today, on),
                r0(nowLow), r0(nowHigh), r0(later), r0(savingLow), r0(savingHigh),
                load.signum() > 0 ? r0(load) : null, note));
        }
        return out;
    }

    /** The first day a unit bought on {@code acquiredOn} is long-term; null when it never will be. */
    static LocalDate longTermOn(FundTaxRules.Treatment t, boolean listed, LocalDate acquiredOn) {
        return switch (t) {
            case EQUITY_ORIENTED -> acquiredOn.plusMonths(CapitalGainsRates.LONG_TERM_MONTHS).plusDays(1);
            case SPECIFIED -> acquiredOn.isBefore(LocalDate.of(2023, 4, 1)) ? acquiredOn.plusMonths(listed ? 12 : 24).plusDays(1) : null;
            case OTHER -> acquiredOn.plusMonths(listed ? 12 : 24).plusDays(1);
            case UNKNOWN -> null;
        };
    }

    private FundTerms.Terms terms(Long userId, Holding h) {
        if (fundTerms == null) return FundTerms.Terms.unknown(h.getAmfiSchemeCode());
        try {
            return fundTerms.terms(userId, h.getAmfiSchemeCode(), h.getIsin());
        } catch (Exception e) {
            log.debug("Fund terms unavailable for {}: {}", h.getSymbol(), e.getMessage());
            return FundTerms.Terms.unknown(h.getAmfiSchemeCode());
        }
    }

    private static boolean isFund(Holding h) {
        return (h.getAmfiSchemeCode() != null && !h.getAmfiSchemeCode().isBlank())
            || (h.getSymbol() != null && h.getSymbol().toUpperCase().endsWith(".MF"));
    }

    private static BigDecimal r0(BigDecimal v) { return v.setScale(0, RoundingMode.HALF_UP); }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
}
