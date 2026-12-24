package com.marketai.redemption.service;

import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.ledger.repository.CashAccountRepository;
import com.marketai.redemption.dto.DeploymentPlan;
import com.marketai.redemption.dto.PurchaseFunding;
import com.marketai.redemption.entity.ReinvestmentFundingLink;
import com.marketai.redemption.repository.ReinvestmentFundingLinkRepository;
import com.marketai.redemption.entity.MfRedemption;
import com.marketai.redemption.entity.Reinvestment;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.fundtax.FundTaxRules;
import com.marketai.ports.FundTerms;
import com.marketai.tax.lot.CapitalGainsRates;
import com.marketai.tax.lot.FifoLedger;
import com.marketai.tax.lot.FyExemptionLedger;
import com.marketai.technical.service.TechnicalIndicatorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class RedemptionService {

    private static final String NIFTY_SYMBOL = "^NSEI";

    private final MfRedemptionRepository redemptionRepo;
    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final TechnicalIndicatorService technicalIndicatorService;
    private final CashAccountRepository cashAccountRepository;
    private final ReinvestmentFundingLinkRepository fundingLinkRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.tax.lot.LotConsumptionRepository lotConsumptionRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FundTerms fundTerms;

    /** How this fund's gains are taxed on the sale date; UNKNOWN keeps the equity-fund split and rates. */
    private record Fund(FundTaxRules.Treatment treatment, boolean listed) {
        static final Fund UNKNOWN = new Fund(FundTaxRules.Treatment.UNKNOWN, false);
        boolean slabTaxed() { return treatment == FundTaxRules.Treatment.SPECIFIED || treatment == FundTaxRules.Treatment.OTHER; }

        /** Long-term under this fund's rules; the equity 12-month test when the fund or date is unknown. */
        boolean longTerm(LocalDate acquiredOn, LocalDate soldOn, boolean equityAnswer) {
            FundTaxRules.LotRule rule = FundTaxRules.lotRule(treatment, listed, acquiredOn, soldOn);
            return rule != null ? rule.longTerm() : equityAnswer;
        }
    }

    private Fund fund(Long userId, Holding holding, LocalDate soldOn) {
        if (fundTerms == null || holding == null) return Fund.UNKNOWN;
        try {
            FundTerms.Terms t = fundTerms.terms(userId, holding.getAmfiSchemeCode(), holding.getIsin());
            FundTaxRules.Classification c = FundTaxRules.classify(t.amfiCategory(), t.taxTreatment(), soldOn);
            return new Fund(c.treatment(), FundTaxRules.listed(t.amfiCategory()));
        } catch (Exception e) {
            log.warn("Fund tax type unavailable for {}: {}", holding.getSymbol(), e.getMessage());
            return Fund.UNKNOWN;
        }
    }

    @Transactional
    public MfRedemption recordRedemption(Long userId, Holding holding, BigDecimal unitsRedeemed, BigDecimal nav,
                                         BigDecimal costBasisFallback, LocalDate redemptionDate,
                                         Long saleTransactionId) {
        return recordRedemption(userId, holding, unitsRedeemed, nav, costBasisFallback, redemptionDate,
            saleTransactionId, "REDEMPTION", null, null);
    }

    @Transactional
    public MfRedemption recordRedemption(Long userId, Holding holding, BigDecimal unitsRedeemed, BigDecimal nav,
                                         BigDecimal costBasisFallback, LocalDate redemptionDate,
                                         Long saleTransactionId, String redemptionType, String switchGroup,
                                         Long payoutBankAccountId) {
        if (payoutBankAccountId != null && cashAccountRepository.findByIdAndUser_Id(payoutBankAccountId, userId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "The payout bank account was not found on your profile");
        }
        LocalDate today = redemptionDate;
        BigDecimal redeemedAmount = nav.multiply(unitsRedeemed).setScale(2, RoundingMode.HALF_UP);

        Fund fund = fund(userId, holding, today);
        FifoSplit split = fifoSplit(holding, saleTransactionId, unitsRedeemed, nav, costBasisFallback, today, fund);
        BigDecimal gain = split.stGain.add(split.ltGain);
        String gainType = split.gainType();
        BigDecimal tax = estimateTax(userId, split.stGain, split.ltGain, today, fund);

        MfRedemption redemption = MfRedemption.builder()
            .userId(userId).symbol(holding.getSymbol()).fundName(holding.getName())
            .saleTransactionId(saleTransactionId)
            .folio(holding.getFolio()).isin(holding.getIsin())
            .redemptionType(redemptionType != null && !redemptionType.isBlank() ? redemptionType : "REDEMPTION")
            .switchGroup(switchGroup)
            .payoutBankAccountId(payoutBankAccountId)
            .unitsRedeemed(unitsRedeemed).navAtRedemption(nav).redeemedAmount(redeemedAmount)
            .investedValueAtRedemption(split.cost).redemptionDate(today)
            .holdingPeriodDays(split.holdingPeriodDays).gainType(gainType)
            .capitalGain(gain).shortTermGain(split.stGain).longTermGain(split.ltGain)
            .estimatedTax(tax).taxTreatment(fund.treatment().name())
            .reinvestedAmount(BigDecimal.ZERO).status("ACTIVE")
            .build();
        MfRedemption saved = redemptionRepo.save(redemption);
        if (lotConsumptionRepo != null && saleTransactionId != null && saved.getId() != null) {
            List<com.marketai.tax.lot.LotConsumption> rows = lotConsumptionRepo.findBySaleTransactionIdOrderByIdAsc(saleTransactionId);
            if (!rows.isEmpty()) {
                for (var row : rows) row.setRedemptionId(saved.getId());
                lotConsumptionRepo.saveAll(rows);
            }
        }
        return saved;
    }

    /** Compatibility for callers/tests that do not have a sale transaction id. */
    @Transactional
    public MfRedemption recordRedemption(Long userId, Holding holding, BigDecimal unitsRedeemed, BigDecimal nav,
                                         BigDecimal costBasis, LocalDate redemptionDate) {
        return recordRedemption(userId, holding, unitsRedeemed, nav, costBasis, redemptionDate, null);
    }

    /**
     * Marks a newly booked redemption as {@code IN_PROGRESS} (units left the fund on the AMC/RTA
     * request date, bank settlement credit not yet arrived) so its estimated proceeds stay in
     * net worth as a receivable until settled.
     */
    @Transactional
    public MfRedemption markProceedsInProgress(Long saleTransactionId, Long requestEventId, BigDecimal estimatedProceeds) {
        if (saleTransactionId == null) return null;
        MfRedemption r = redemptionRepo.findBySaleTransactionId(saleTransactionId).orElse(null);
        if (r == null) return null;
        r.setProceedsStatus("IN_PROGRESS");
        r.setRequestEventId(requestEventId);
        r.setEstimatedProceeds(estimatedProceeds != null
            ? estimatedProceeds.setScale(2, RoundingMode.HALF_UP) : r.getRedeemedAmount());
        return redemptionRepo.save(r);
    }

    /**
     * Recomputes an {@link MfRedemption} row from its holding's current FIFO ledger — used both
     * when a settlement bank credit trues up an {@code IN_PROGRESS} redemption's actual proceeds
     * and when back-dated SIP purchases are inserted before an existing whole-holding redemption.
     */
    @Transactional
    public MfRedemption recomputeFromLedger(Holding holding, Transaction saleTxn) {
        if (holding == null || saleTxn == null || saleTxn.getId() == null) return null;
        MfRedemption r = redemptionRepo.findBySaleTransactionId(saleTxn.getId()).orElse(null);
        if (r == null) return null;
        BigDecimal units = saleTxn.getQuantity();
        BigDecimal nav = saleTxn.getPrice();
        if (units == null || units.signum() <= 0 || nav == null || nav.signum() <= 0) return r;
        LocalDate date = saleTxn.getTransactionDate() != null ? saleTxn.getTransactionDate() : r.getRedemptionDate();
        BigDecimal redeemedAmount = nav.multiply(units).setScale(2, RoundingMode.HALF_UP);
        Fund fund = fund(r.getUserId(), holding, date);
        FifoSplit split = fifoSplit(holding, saleTxn.getId(), units, nav, r.getInvestedValueAtRedemption(), date, fund);
        BigDecimal gain = split.stGain.add(split.ltGain);
        r.setUnitsRedeemed(units);
        r.setNavAtRedemption(nav);
        r.setRedeemedAmount(redeemedAmount);
        r.setInvestedValueAtRedemption(split.cost);
        r.setHoldingPeriodDays(split.holdingPeriodDays);
        r.setGainType(split.gainType());
        r.setCapitalGain(gain);
        r.setShortTermGain(split.stGain);
        r.setLongTermGain(split.ltGain);
        r.setEstimatedTax(estimateTax(r.getUserId(), split.stGain, split.ltGain, date, fund));
        r.setTaxTreatment(fund.treatment().name());
        MfRedemption saved = redemptionRepo.save(r);
        if (lotConsumptionRepo != null && saved.getId() != null) {
            List<com.marketai.tax.lot.LotConsumption> rows =
                lotConsumptionRepo.findBySaleTransactionIdOrderByIdAsc(saleTxn.getId());
            if (!rows.isEmpty()) {
                for (var row : rows) row.setRedemptionId(saved.getId());
                lotConsumptionRepo.saveAll(rows);
            }
        }
        return saved;
    }

    /**
     * Settles an {@code IN_PROGRESS} redemption receivable when the bank credit arrives: trues up
     * the actual amount, updates the underlying SELL transaction's effective NAV, replays FIFO
     * lots/gains, and marks {@code proceedsStatus = SETTLED}. Idempotent when already settled.
     */
    @Transactional
    public MfRedemption settleProceeds(MfRedemption pending, BigDecimal actualAmount,
                                       LocalDate settlementDate, Long settlementEventId) {
        if (pending == null || actualAmount == null || actualAmount.signum() <= 0) return pending;
        if (!pending.isProceedsPending()) return pending;
        BigDecimal settledAmt = actualAmount.setScale(2, RoundingMode.HALF_UP);
        Transaction saleTxn = pending.getSaleTransactionId() != null
            ? transactionRepository.findById(pending.getSaleTransactionId()).orElse(null)
            : null;
        if (saleTxn != null && saleTxn.getQuantity() != null && saleTxn.getQuantity().signum() > 0) {
            BigDecimal actualNav = settledAmt.divide(saleTxn.getQuantity(), 4, RoundingMode.HALF_UP);
            saleTxn.setPrice(actualNav);
            String note = saleTxn.getNotes() == null ? "" : saleTxn.getNotes();
            if (!note.contains("Settled on ")) {
                saleTxn.setNotes((note.isBlank() ? "" : note + " ")
                    + "Settled on " + (settlementDate != null ? settlementDate : LocalDate.now())
                    + " at actual proceeds ₹" + settledAmt.toPlainString() + ".");
            }
            transactionRepository.save(saleTxn);
            Holding h = saleTxn.getHolding();
            if (h != null && h.getId() != null) {
                recomputeFromLedger(h, saleTxn);
                // Re-fetch after recompute
                pending = redemptionRepo.findById(pending.getId()).orElse(pending);
            }
            // Pin redeemedAmount to exact credited rupees (avoid 1-paisa rounding from 4-dp NAV)
            BigDecimal cost = pending.getInvestedValueAtRedemption() != null
                ? pending.getInvestedValueAtRedemption() : BigDecimal.ZERO;
            BigDecimal exactGain = settledAmt.subtract(cost).setScale(2, RoundingMode.HALF_UP);
            BigDecimal diff = exactGain.subtract(pending.getCapitalGain() != null ? pending.getCapitalGain() : BigDecimal.ZERO);
            pending.setRedeemedAmount(settledAmt);
            pending.setCapitalGain(exactGain);
            if ("LTCG".equals(pending.getGainType()) && pending.getLongTermGain() != null) {
                pending.setLongTermGain(pending.getLongTermGain().add(diff));
            } else if (pending.getShortTermGain() != null) {
                pending.setShortTermGain(pending.getShortTermGain().add(diff));
            }
        } else {
            BigDecimal cost = pending.getInvestedValueAtRedemption() != null
                ? pending.getInvestedValueAtRedemption() : BigDecimal.ZERO;
            pending.setRedeemedAmount(settledAmt);
            pending.setCapitalGain(settledAmt.subtract(cost).setScale(2, RoundingMode.HALF_UP));
        }
        pending.setProceedsStatus("SETTLED");
        pending.setSettlementDate(settlementDate != null ? settlementDate : LocalDate.now());
        pending.setSettlementEventId(settlementEventId);
        return redemptionRepo.save(pending);
    }

    /** Total estimated proceeds receivable for redemptions whose units left the fund before bank credit arrived. */
    public BigDecimal totalPendingProceeds(Long userId) {
        if (userId == null) return BigDecimal.ZERO;
        BigDecimal sum = redemptionRepo.sumPendingProceedsByUser(userId);
        return sum != null ? sum : BigDecimal.ZERO;
    }

    private record FifoSplit(BigDecimal cost, BigDecimal stGain, BigDecimal ltGain, Long holdingPeriodDays) {
        String gainType() {
            boolean st = stGain != null && stGain.signum() != 0;
            boolean lt = ltGain != null && ltGain.signum() != 0;
            if (st && lt) return "MIXED";
            if (lt) return "LTCG";
            return "STCG";
        }
    }

    private FifoSplit fifoSplit(Holding holding, Long saleTransactionId, BigDecimal unitsRedeemed,
                                BigDecimal nav, BigDecimal costBasisFallback, LocalDate redemptionDate, Fund fund) {
        if (holding.getId() == null) {
            return averageCostFallback(holding, unitsRedeemed, nav, costBasisFallback, redemptionDate, fund);
        }
        List<Transaction> ledger = transactionRepository
            .findByHoldingIdOrderByTransactionDateAscIdAsc(holding.getId());
        if (ledger.isEmpty()) {
            return averageCostFallback(holding, unitsRedeemed, nav, costBasisFallback, redemptionDate, fund);
        }
        List<FifoLedger.Trade> trades = ledger.stream().map(FifoLedger.Trade::of).toList();
        FifoLedger.Result r = FifoLedger.replay(trades);

        List<FifoLedger.Disposal> mine = r.disposals().stream()
            .filter(d -> saleTransactionId == null
                ? d.soldOn().equals(redemptionDate)
                : ("TXN-" + saleTransactionId).equals(d.saleId()))
            .toList();
        // Same-day sales without an id: take the last matching unitsRedeemed worth of disposals.
        if (saleTransactionId == null && !mine.isEmpty()) {
            BigDecimal need = unitsRedeemed;
            List<FifoLedger.Disposal> take = new ArrayList<>();
            for (int i = mine.size() - 1; i >= 0 && need.signum() > 0; i--) {
                FifoLedger.Disposal d = mine.get(i);
                take.add(d);
                need = need.subtract(d.units());
            }
            mine = take;
        }
        if (mine.isEmpty() || r.unmatchedUnits().signum() > 0 && saleTransactionId != null
                && mine.stream().map(FifoLedger.Disposal::units).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .compareTo(unitsRedeemed) != 0) {
            // Ledger cannot explain this sale cleanly — do not invent lot ages.
            if (r.unmatchedUnits().signum() > 0) {
                log.warn("MF redemption {} used average-cost fallback: unmatched units {}",
                    holding.getSymbol(), r.unmatchedUnits());
            }
            return averageCostFallback(holding, unitsRedeemed, nav, costBasisFallback, redemptionDate, fund);
        }

        BigDecimal cost = BigDecimal.ZERO, st = BigDecimal.ZERO, lt = BigDecimal.ZERO;
        LocalDate earliest = null;
        for (FifoLedger.Disposal d : mine) {
            cost = cost.add(d.cost());
            boolean longTerm = d.acquisitionDateUnknown() ? d.longTerm()
                : fund.longTerm(d.acquiredOn(), d.soldOn(), d.longTerm());
            if (longTerm) lt = lt.add(d.gain());
            else st = st.add(d.gain());
            if (!d.acquisitionDateUnknown() && d.acquiredOn() != null
                    && (earliest == null || d.acquiredOn().isBefore(earliest))) {
                earliest = d.acquiredOn();
            }
        }
        Long days = earliest != null ? ChronoUnit.DAYS.between(earliest, redemptionDate) : null;
        return new FifoSplit(cost.setScale(2, RoundingMode.HALF_UP),
            st.setScale(2, RoundingMode.HALF_UP), lt.setScale(2, RoundingMode.HALF_UP), days);
    }

    private FifoSplit averageCostFallback(Holding holding, BigDecimal unitsRedeemed, BigDecimal nav,
                                          BigDecimal costBasisFallback, LocalDate redemptionDate, Fund fund) {
        BigDecimal cost = costBasisFallback != null
            ? costBasisFallback.setScale(2, RoundingMode.HALF_UP)
            : holding.getAverageCost().multiply(unitsRedeemed).setScale(2, RoundingMode.HALF_UP);
        BigDecimal proceeds = nav.multiply(unitsRedeemed).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gain = proceeds.subtract(cost);
        boolean longTerm = fund.longTerm(holding.getBuyDate(), redemptionDate,
            CapitalGainsRates.isLongTerm(holding.getBuyDate(), redemptionDate));
        Long days = holding.getBuyDate() != null
            ? ChronoUnit.DAYS.between(holding.getBuyDate(), redemptionDate) : null;
        return longTerm
            ? new FifoSplit(cost, BigDecimal.ZERO.setScale(2), gain.setScale(2, RoundingMode.HALF_UP), days)
            : new FifoSplit(cost, gain.setScale(2, RoundingMode.HALF_UP), BigDecimal.ZERO.setScale(2), days);
    }

    /** The top slab, used to price slab-taxed parcels: the holder's own slab is not known here. */
    static final BigDecimal TOP_SLAB = new BigDecimal("0.30");

    /**
     * Estimated tax on this redemption's gains, including the 4% cess. Short-term and long-term
     * parcels are taxed separately. For an equity-oriented fund the ₹1,25,000 long-term exemption
     * is consumed from a running financial-year balance via {@link FyExemptionLedger}; for a
     * specified or other fund the short-term parcel is priced at the top slab and the long-term
     * parcel at 12.5% with no exemption.
     */
    private BigDecimal estimateTax(Long userId, BigDecimal stGain, BigDecimal ltGain, LocalDate asOf, Fund fund) {
        BigDecimal st = stGain == null ? BigDecimal.ZERO : stGain.max(BigDecimal.ZERO);
        BigDecimal lt = ltGain == null ? BigDecimal.ZERO : ltGain.max(BigDecimal.ZERO);
        if (fund.slabTaxed()) {
            return CapitalGainsRates.withCess(st.multiply(TOP_SLAB).add(lt.multiply(CapitalGainsRates.LTCG_RATE)));
        }
        BigDecimal stTax = st.multiply(CapitalGainsRates.STCG_RATE);

        int fyStartYear = FyExemptionLedger.fyStartYearFor(asOf);
        LocalDate fyStart = LocalDate.of(fyStartYear, 4, 1);
        LocalDate fyEnd = LocalDate.of(fyStartYear + 1, 3, 31);
        BigDecimal alreadyRealised = redemptionRepo.sumLongTermGainsInFy(userId, fyStart, fyEnd);
        FyExemptionLedger ledger = new FyExemptionLedger(fyStartYear,
            alreadyRealised != null ? alreadyRealised : BigDecimal.ZERO);
        BigDecimal taxableLt = lt.subtract(ledger.remainingExemption()).max(BigDecimal.ZERO);
        BigDecimal ltTax = taxableLt.multiply(CapitalGainsRates.LTCG_RATE);

        return CapitalGainsRates.withCess(stTax.add(ltTax));
    }

    /**
     * Total redemption proceeds not yet redeployed, across all open redemptions.
     *
     * IMPORTANT: this is an *earmark on cash the user already holds*, not extra cash. When a
     * fund is redeemed the money lands in a bank account, so it is already counted in
     * CashAccount balances. Adding this figure to tracked cash would double-count it — it
     * answers "how much of my cash came from a redemption and was meant to be reinvested",
     * never "how much cash do I have".
     */
    public BigDecimal totalAwaitingRedeployment(Long userId) {
        BigDecimal total = BigDecimal.ZERO;
        for (MfRedemption r : redemptionRepo.findByUserIdAndStatus(userId, "ACTIVE")) {
            total = total.add(r.getCashRemaining());
        }
        return total;
    }

    public List<MfRedemption> list(Long userId) {
        return redemptionRepo.findByUserIdOrderByRedemptionDateDesc(userId);
    }

    @Transactional
    public MfRedemption recordReinvestment(Long userId, Long redemptionId, BigDecimal amount, LocalDate date, String targetFund, String note) {
        return recordReinvestment(userId, redemptionId, amount, date, targetFund, note, null);
    }

    @Transactional
    public MfRedemption recordReinvestment(Long userId, Long redemptionId, BigDecimal amount, LocalDate date,
                                           String targetFund, String note, Long transactionId) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reinvestment amount must be positive");
        }
        MfRedemption r = redemptionRepo.findById(redemptionId)
            .filter(x -> x.getUserId().equals(userId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Redemption not found"));
        LocalDate effectiveDate = date != null ? date : LocalDate.now();
        if (r.getRedemptionDate() != null && effectiveDate.isBefore(r.getRedemptionDate())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reinvestment date cannot precede redemption date");
        }
        if (transactionId != null && r.getReinvestments().stream().anyMatch(x -> transactionId.equals(x.getTransactionId()))) {
            return r;
        }

        Reinvestment tranche = Reinvestment.builder()
            .redemption(r).amount(amount).date(effectiveDate)
            .targetFund(targetFund).transactionId(transactionId).note(note).build();
        r.getReinvestments().add(tranche);
        r.setReinvestedAmount(r.getReinvestedAmount().add(amount));
        if (r.getReinvestedAmount().compareTo(r.getRedeemedAmount()) >= 0) r.setStatus("COMPLETED");
        recordFunding(userId, r.getId(), transactionId, amount);
        return redemptionRepo.save(r);
    }

    /** Adds the redemption's share of a purchase to the funding record; a second tranche for the same pair adds up. */
    private void recordFunding(Long userId, Long redemptionId, Long transactionId, BigDecimal amount) {
        if (transactionId == null || redemptionId == null) return;
        ReinvestmentFundingLink link = fundingLinkRepo.findByRedemptionIdAndTransactionId(redemptionId, transactionId)
            .orElseGet(() -> ReinvestmentFundingLink.builder()
                .userId(userId).redemptionId(redemptionId).transactionId(transactionId).amount(BigDecimal.ZERO).build());
        link.setAmount(link.getAmount().add(amount));
        fundingLinkRepo.save(link);
    }

    /** Every redemption that paid for one purchase, and how much each paid. Empty when none is recorded. */
    public List<PurchaseFunding> fundingForPurchase(Long userId, Long transactionId) {
        List<ReinvestmentFundingLink> links = fundingLinkRepo.findByUserIdAndTransactionId(userId, transactionId);
        if (links.isEmpty()) return List.of();
        Map<Long, MfRedemption> byId = new HashMap<>();
        for (MfRedemption r : redemptionRepo.findAllById(links.stream().map(ReinvestmentFundingLink::getRedemptionId).toList())) {
            byId.put(r.getId(), r);
        }
        return links.stream()
            .filter(l -> byId.containsKey(l.getRedemptionId()))
            .map(l -> {
                MfRedemption r = byId.get(l.getRedemptionId());
                return new PurchaseFunding(r.getId(), r.getSymbol(), r.getFundName(), r.getRedemptionType(),
                    r.getRedemptionDate(), l.getAmount());
            })
            .sorted(Comparator.comparing(PurchaseFunding::redemptionDate, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
    }

    /**
     * Pairs an incoming MF SWITCH_IN purchase with the corresponding open SWITCH_OUT redemption so
     * switched capital is marked COMPLETED (never double-counted as cash awaiting redeployment).
     */
    @Transactional
    public void linkSwitchIn(Long userId, String switchGroup, LocalDate switchInDate, BigDecimal amount,
                             String targetFund, String targetSymbol, Long buyTransactionId) {
        if (userId == null || amount == null || amount.signum() <= 0 || switchInDate == null) return;
        List<MfRedemption> candidates = redemptionRepo.findByUserIdAndStatusAndRedemptionType(userId, "ACTIVE", "SWITCH_OUT");
        if (candidates.isEmpty()) return;

        MfRedemption match = candidates.stream()
            .filter(r -> r.getRedemptionDate() != null
                && Math.abs(ChronoUnit.DAYS.between(r.getRedemptionDate(), switchInDate)) <= 3)
            .filter(r -> r.getCashRemaining().subtract(amount).abs().compareTo(new BigDecimal("10.00")) <= 0)
            .findFirst()
            .orElse(null);
        if (match == null && switchGroup != null && !switchGroup.isBlank()) {
            match = candidates.stream()
                .filter(r -> switchGroup.equalsIgnoreCase(r.getSwitchGroup()))
                .findFirst().orElse(null);
        }
        if (match == null) return;
        if (buyTransactionId != null && match.getReinvestments().stream().anyMatch(x -> buyTransactionId.equals(x.getTransactionId()))) {
            return;
        }
        if (targetSymbol != null && match.getTargetSymbol() == null) {
            match.setTargetSymbol(targetSymbol);
        }
        LocalDate effDate = match.getRedemptionDate() != null && switchInDate.isBefore(match.getRedemptionDate())
            ? match.getRedemptionDate() : switchInDate;
        Reinvestment tranche = Reinvestment.builder()
            .redemption(match).amount(amount).date(effDate)
            .targetFund(targetFund).transactionId(buyTransactionId).note("Switch in").build();
        match.getReinvestments().add(tranche);
        match.setReinvestedAmount(match.getReinvestedAmount().add(amount));
        if (match.getReinvestedAmount().compareTo(match.getRedeemedAmount()) >= 0
                || match.getCashRemaining().compareTo(new BigDecimal("10.00")) <= 0) {
            match.setStatus("COMPLETED");
        }
        recordFunding(userId, match.getId(), buyTransactionId, amount);
        redemptionRepo.save(match);
    }

    /**
     * Rule-based staged deployment plan for the remaining cash — NOT continuous AI market
     * monitoring (out of scope for this v1; see class-level note in DeploymentPlan). The
     * "after a correction" trigger is a real number derived from Nifty 50's realised
     * volatility ({@link com.marketai.technical.service.PullbackTrigger}), not a vague "wait for a dip".
     */
    public DeploymentPlan getDeploymentPlan(Long userId, Long redemptionId) {
        MfRedemption r = redemptionRepo.findById(redemptionId)
            .filter(x -> x.getUserId().equals(userId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Redemption not found"));
        BigDecimal cash = r.getCashRemaining();

        BigDecimal now = cash.multiply(BigDecimal.valueOf(0.20)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal afterCorrection = cash.multiply(BigDecimal.valueOf(0.30)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal viaSip = cash.subtract(now).subtract(afterCorrection);

        String trigger = "Nifty 50 volatility unavailable — no pullback level is set; deploy this tranche by SIP instead.";
        try {
            String t = com.marketai.technical.service.PullbackTrigger.of(technicalIndicatorService.analyse(NIFTY_SYMBOL), 20);
            if (t != null) trigger = t;
        } catch (Exception e) {
            log.debug("Could not compute pullback trigger: {}", e.getMessage());
        }

        List<DeploymentPlan.Tranche> tranches = new ArrayList<>();
        tranches.add(DeploymentPlan.Tranche.builder().label("Invest now").amount(now).percentOfTotal(20.0).trigger("Immediate").build());
        tranches.add(DeploymentPlan.Tranche.builder().label("After a correction").amount(afterCorrection).percentOfTotal(30.0).trigger(trigger).build());
        tranches.add(DeploymentPlan.Tranche.builder().label("Monthly SIP over 6 months").amount(viaSip).percentOfTotal(50.0).trigger("~" + viaSip.divide(BigDecimal.valueOf(6), 2, RoundingMode.HALF_UP) + "/month for 6 months").build());

        List<String> suitableFunds = suitableFundsFor(userId, r.getSymbol());

        return DeploymentPlan.builder()
            .tranches(tranches)
            .suitableFunds(suitableFunds)
            .basis("Rule-based staged plan (20% now / 30% on a pullback / 50% via SIP) grounded in Nifty 50's own volatility — not continuous live market monitoring. Suitable funds are limited to ones already in your portfolio. Not investment advice.")
            .build();
    }

    /** Simplification, disclosed in the plan's `basis`: no fund-category/metadata database
     *  exists to recommend external funds, so suggestions are limited to the user's own
     *  existing mutual fund holdings (excluding the one just redeemed). */
    private List<String> suitableFundsFor(Long userId, String excludeSymbol) {
        List<String> names = new ArrayList<>();
        try {
            for (Portfolio p : portfolioRepository.findByUserId(userId)) {
                for (Holding h : holdingRepository.findOpenByPortfolioId(p.getId())) {
                    if (h.getSymbol() != null && h.getSymbol().endsWith(".MF") && !h.getSymbol().equals(excludeSymbol)) {
                        names.add(h.getName());
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Could not list existing MF holdings: {}", e.getMessage());
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }
}
