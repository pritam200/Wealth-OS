package com.marketai.tax.lot;

import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Transaction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Keeps persisted {@link InvestmentLot} and {@link LotConsumption} rows synchronized with each
 * holding's ordered transaction ledger. Every purchase (BUY, BONUS, SWITCH_IN, OPENING_BALANCE)
 * produces an explicit lot with remaining units, folio, ISIN, AMFI scheme code, stamp duty and
 * acquisition date; every SELL/REDEMPTION records FIFO {@link LotConsumption} rows against those lots.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvestmentLotService {

    private final InvestmentLotRepository lotRepo;
    private final LotConsumptionRepository consumptionRepo;

    @Transactional
    public void removeForHolding(Long holdingId) {
        if (holdingId == null) return;
        consumptionRepo.deleteByHoldingId(holdingId);
        lotRepo.deleteByHoldingId(holdingId);
    }

    @Transactional
    public void syncFromHoldingLedger(Holding holding, List<Transaction> txns) {
        if (holding == null || holding.getId() == null || holding.getPortfolio() == null
                || holding.getPortfolio().getUser() == null) {
            return;
        }
        Long userId = holding.getPortfolio().getUser().getId();
        Long portfolioId = holding.getPortfolio().getId();
        Long holdingId = holding.getId();

        // Preserve redemption links keyed by saleTransactionId across rebuilds
        Map<Long, Long> existingRedemptionLinks = new HashMap<>();
        for (LotConsumption existing : consumptionRepo.findByHoldingIdOrderBySoldOnAscIdAsc(holdingId)) {
            if (existing.getSaleTransactionId() != null && existing.getRedemptionId() != null) {
                existingRedemptionLinks.put(existing.getSaleTransactionId(), existing.getRedemptionId());
            }
        }

        consumptionRepo.deleteByHoldingId(holdingId);
        lotRepo.deleteByHoldingId(holdingId);
        if (txns == null || txns.isEmpty()) return;

        List<Transaction> ordered = txns.stream()
            .filter(Objects::nonNull)
            .sorted(Comparator.comparing(Transaction::getTransactionDate, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(t -> t.getId() != null ? t.getId() : Long.MAX_VALUE))
            .toList();

        boolean isMf = holding.getSymbol() != null && holding.getSymbol().endsWith(".MF");
        List<InvestmentLot> lots = new ArrayList<>();
        List<LotConsumption> consumptions = new ArrayList<>();

        for (Transaction t : ordered) {
            BigDecimal m = t.splitMultiplier();
            if (m != null) {
                for (InvestmentLot lot : lots) {
                    if (lot.getRemainingUnits().signum() <= 0) continue;
                    BigDecimal scaled = lot.getRemainingUnits().multiply(m).setScale(4, RoundingMode.HALF_UP);
                    lot.setOriginalUnits(lot.getOriginalUnits().multiply(m).setScale(4, RoundingMode.HALF_UP));
                    lot.setRemainingUnits(scaled);
                    lot.setCostPerUnit(lot.getCostPerUnit().divide(m, 4, RoundingMode.HALF_UP));
                    if (lot.getFmv20180131() != null) {
                        lot.setFmv20180131(lot.getFmv20180131().divide(m, 4, RoundingMode.HALF_UP));
                    }
                    lot.setUpdatedAt(LocalDateTime.now());
                }
                continue;
            }
            if (t.getType() == Transaction.TransactionType.SPLIT) continue;
            BigDecimal cm = t.costMultiplier();
            if (cm != null) {
                for (InvestmentLot lot : lots) {
                    if (lot.getRemainingUnits().signum() <= 0) continue;
                    lot.setCostPerUnit(lot.getCostPerUnit().multiply(cm).setScale(4, RoundingMode.HALF_UP));
                    if (lot.getFmv20180131() != null) {
                        lot.setFmv20180131(lot.getFmv20180131().multiply(cm).setScale(4, RoundingMode.HALF_UP));
                    }
                    lot.setUpdatedAt(LocalDateTime.now());
                }
                continue;
            }
            if (t.getType() == Transaction.TransactionType.DEMERGER) continue;
            if (t.getTransactionDate() == null || t.getQuantity() == null || t.getPrice() == null
                    || t.getQuantity().signum() <= 0) {
                continue;
            }

            BigDecimal netPx = FifoLedger.netPrice(t);
            if (netPx == null) netPx = t.getPrice();

            if (t.addsUnits()) {
                InvestmentLot.LotType lotType = resolveLotType(t);
                BigDecimal charges = t.getCharges() != null ? t.getCharges().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
                BigDecimal stampDuty = isMf && t.getType() == Transaction.TransactionType.BUY
                    ? charges : BigDecimal.ZERO;
                InvestmentLot savedLot = lotRepo.save(InvestmentLot.builder()
                    .userId(userId)
                    .portfolioId(portfolioId)
                    .holdingId(holdingId)
                    .sourceTransactionId(t.getId())
                    .symbol(holding.getSymbol())
                    .isin(holding.getIsin())
                    .folio(holding.getFolio())
                    .amfiSchemeCode(holding.getAmfiSchemeCode())
                    .lotType(lotType)
                    .purchaseDate(t.isAcquisitionDateUnknown() ? null : t.getTransactionDate())
                    .settlementDate(t.isAcquisitionDateUnknown() ? null : t.getTransactionDate())
                    .acquisitionDateUnknown(t.isAcquisitionDateUnknown())
                    .originalUnits(t.getQuantity().setScale(4, RoundingMode.HALF_UP))
                    .remainingUnits(t.getQuantity().setScale(4, RoundingMode.HALF_UP))
                    .costPerUnit(netPx.setScale(4, RoundingMode.HALF_UP))
                    .stampDuty(stampDuty)
                    .charges(charges)
                    .updatedAt(LocalDateTime.now())
                    .build());
                lots.add(savedLot);
                continue;
            }

            // Sale / Redemption / Transfer Out: consume FIFO
            boolean isTransferOut = t.getType() == Transaction.TransactionType.TRANSFER_OUT;
            BigDecimal toSell = t.getQuantity();
            for (InvestmentLot lot : lots) {
                if (toSell.signum() <= 0) break;
                BigDecimal avail = lot.getRemainingUnits();
                if (avail.signum() <= 0) continue;

                BigDecimal take = avail.min(toSell);
                lot.setRemainingUnits(avail.subtract(take).setScale(4, RoundingMode.HALF_UP));
                lot.setUpdatedAt(LocalDateTime.now());
                toSell = toSell.subtract(take);

                if (isTransferOut) continue;

                BigDecimal proceeds = netPx.multiply(take).setScale(2, RoundingMode.HALF_UP);
                BigDecimal effCostPerUnit = effectiveCost(lot, netPx);
                BigDecimal cost = effCostPerUnit.multiply(take).setScale(2, RoundingMode.HALF_UP);
                BigDecimal gain = proceeds.subtract(cost).setScale(2, RoundingMode.HALF_UP);
                boolean lt = !lot.isAcquisitionDateUnknown()
                    && lot.getPurchaseDate() != null
                    && CapitalGainsRates.isLongTerm(lot.getPurchaseDate(), t.getTransactionDate());
                Long days = (!lot.isAcquisitionDateUnknown() && lot.getPurchaseDate() != null)
                    ? ChronoUnit.DAYS.between(lot.getPurchaseDate(), t.getTransactionDate()) : null;

                consumptions.add(LotConsumption.builder()
                    .userId(userId)
                    .holdingId(holdingId)
                    .investmentLotId(lot.getId())
                    .saleTransactionId(t.getId())
                    .redemptionId(t.getId() != null ? existingRedemptionLinks.get(t.getId()) : null)
                    .acquiredOn(lot.isAcquisitionDateUnknown() ? null : lot.getPurchaseDate())
                    .soldOn(t.getTransactionDate())
                    .acquisitionDateUnknown(lot.isAcquisitionDateUnknown())
                    .unitsConsumed(take.setScale(4, RoundingMode.HALF_UP))
                    .costBasis(cost)
                    .saleProceeds(proceeds)
                    .gain(gain)
                    .longTerm(lt)
                    .holdingPeriodDays(days)
                    .build());
            }
        }

        if (!lots.isEmpty()) lotRepo.saveAll(lots);
        if (!consumptions.isEmpty()) consumptionRepo.saveAll(consumptions);
    }

    private static InvestmentLot.LotType resolveLotType(Transaction t) {
        if (t.getType() == Transaction.TransactionType.BONUS) return InvestmentLot.LotType.BONUS;
        if (t.getType() == Transaction.TransactionType.TRANSFER_IN) return InvestmentLot.LotType.TRANSFER_IN;
        if (t.isAcquisitionDateUnknown()) return InvestmentLot.LotType.OPENING_BALANCE;
        String notes = t.getNotes() != null ? t.getNotes().toLowerCase(Locale.ROOT) : "";
        if (notes.contains("switch in") || notes.contains("switch_in") || notes.contains("switch-in")) {
            return InvestmentLot.LotType.SWITCH_IN;
        }
        return InvestmentLot.LotType.PURCHASE;
    }

    private static BigDecimal effectiveCost(InvestmentLot lot, BigDecimal salePricePerUnit) {
        if (lot.isAcquisitionDateUnknown() || lot.getPurchaseDate() == null
                || !lot.getPurchaseDate().isBefore(CapitalGainsRates.GRANDFATHER_DATE.plusDays(1))
                || lot.getFmv20180131() == null) {
            return lot.getCostPerUnit();
        }
        BigDecimal steppedUp = lot.getCostPerUnit().max(lot.getFmv20180131());
        return salePricePerUnit == null ? steppedUp : steppedUp.min(salePricePerUnit);
    }
}
