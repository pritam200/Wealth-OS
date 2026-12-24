package com.marketai.portfolio.service;

import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.common.exception.ResourceNotFoundException;
import com.marketai.market.dto.QuoteDto;
import com.marketai.market.service.MarketDataService;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.util.XirrCalculator;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.redemption.service.RedemptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class PortfolioService {

    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;
    private final MarketDataService marketDataService;
    private final RedemptionService redemptionService;
    private final com.marketai.mf.service.MfNavHistoryService mfNavHistoryService;
    private final com.marketai.market.repository.PriceHistoryRepository priceHistoryRepository;

    private org.springframework.transaction.support.TransactionTemplate txTemplate;
    private org.springframework.transaction.PlatformTransactionManager txManager;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.tax.lot.InvestmentLotService investmentLotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.income.repository.IncomeRepository incomeRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.redemption.repository.MfRedemptionRepository mfRedemptionRepository;

    void setMfRedemptionRepository(com.marketai.redemption.repository.MfRedemptionRepository repo) {
        this.mfRedemptionRepository = repo;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionManager(org.springframework.transaction.PlatformTransactionManager tm) {
        this.txManager = tm;
        this.txTemplate = tm != null ? new org.springframework.transaction.support.TransactionTemplate(tm) : null;
    }

    /**
     * Reads IN_PROGRESS MF redemptions in an isolated REQUIRES_NEW read-only transaction when not
     * inside an outer uncommitted write transaction, so a schema lag or query error cannot poison
     * the enclosing summary transaction.
     */
    private List<com.marketai.redemption.entity.MfRedemption> readPendingRedemptionsIsolated(Long userId) {
        if (mfRedemptionRepository == null || userId == null) return List.of();
        try {
            boolean inWriteTx = org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                && !org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly();
            List<com.marketai.redemption.entity.MfRedemption> res;
            if (txManager != null && !inWriteTx) {
                var tt = new org.springframework.transaction.support.TransactionTemplate(txManager);
                tt.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                tt.setReadOnly(true);
                res = tt.execute(status -> mfRedemptionRepository.findByUserIdAndProceedsStatus(userId, "IN_PROGRESS"));
            } else {
                res = mfRedemptionRepository.findByUserIdAndProceedsStatus(userId, "IN_PROGRESS");
            }
            return res != null ? res : List.of();
        } catch (Exception e) {
            log.warn("Pending MF redemption proceeds unavailable for user {}: {}", userId, e.getMessage());
            return List.of();
        }
    }

    @Transactional
    public Portfolio createPortfolio(Long userId, String name, String description) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        Portfolio portfolio = Portfolio.builder()
                .user(user)
                .name(name)
                .description(description)
                .build();

        return portfolioRepository.save(portfolio);
    }

    public List<Portfolio> getUserPortfolios(Long userId) {
        return portfolioRepository.findByUserIdOrderByIdAsc(userId);
    }

    public Long findHoldingId(Long portfolioId, String symbol) {
        if (portfolioId == null || symbol == null) return null;
        return holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase())
            .map(Holding::getId).orElse(null);
    }

    /** A holding a sale can be booked against, and the portfolio it is in. */
    public record SellTarget(Long portfolioId, Long holdingId) {}

    /**
     * The holding a sale from {@code broker} reduces. In the broker's own portfolio, by symbol
     * and then by ISIN. Failing that, the one open holding of the same security (ISIN, else
     * symbol) elsewhere that isn't at another broker — one entered by hand or loaded from a
     * statement into a general portfolio. With none, or more than one, there's no safe choice and
     * the caller records the sale unmatched. A holding at a different broker is never reduced:
     * the same stock at two brokers is two positions.
     */
    public Optional<SellTarget> findSellTarget(Long userId, Long portfolioId, String symbol, String isin, String broker,
                                               java.util.function.Predicate<String> namedAfterABroker) {
        Long here = findHoldingId(portfolioId, symbol);
        if (here != null) return Optional.of(new SellTarget(portfolioId, here));
        if (isin != null && !isin.isBlank()) {
            List<Holding> byIsin = holdingRepository.findByPortfolioIdAndIsinIgnoreCase(portfolioId, isin.trim()).stream()
                .filter(h -> h.getQuantity() != null && h.getQuantity().signum() > 0).toList();
            if (byIsin.size() == 1) return Optional.of(new SellTarget(portfolioId, byIsin.get(0).getId()));
        }
        List<SellTarget> found = new ArrayList<>();
        for (Portfolio p : getUserPortfolios(userId)) {
            if (p.getId().equals(portfolioId)) continue;
            if (broker != null && !sameBroker(p.getName(), broker) && namedAfterABroker.test(p.getName())) continue;
            for (Holding h : holdingRepository.findByPortfolioId(p.getId())) {
                if (h.getQuantity() == null || h.getQuantity().signum() <= 0) continue;
                if (broker != null && h.getBroker() != null && !h.getBroker().isBlank() && !sameBroker(h.getBroker(), broker)) continue;
                boolean same = isin != null && !isin.isBlank() && h.getIsin() != null
                    ? h.getIsin().equalsIgnoreCase(isin.trim())
                    : symbol != null && symbol.equalsIgnoreCase(h.getSymbol());
                if (same) found.add(new SellTarget(p.getId(), h.getId()));
            }
        }
        return found.size() == 1 ? Optional.of(found.get(0)) : Optional.empty();
    }

    public boolean isDuplicateTrade(Long portfolioId, String symbol, LocalDate date, BigDecimal quantity, BigDecimal price) {
        if (portfolioId == null || symbol == null || date == null || quantity == null || price == null) return false;
        Optional<Holding> holding = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase());
        if (!holding.isPresent()) return false;
        return transactionRepository.existsByHoldingIdAndTransactionDateAndQuantityAndPrice(
            holding.get().getId(), date, quantity, price);
    }

    /**
     * Same check, using the broker's trade number when the source states one. Two fills of the
     * same size at the same price on one day are two trades if their trade numbers differ —
     * the date/quantity/price check alone merged them into one. A recorded trade with no
     * number (older imports, hand entries) still counts as the same trade.
     */
    public boolean isDuplicateTrade(Long portfolioId, String symbol, LocalDate date, BigDecimal quantity,
                                    BigDecimal price, String tradeReference) {
        return isDuplicateTrade(portfolioId, symbol, date, quantity, price, tradeReference, 0);
    }

    /**
     * Same check for the {@code occurrence}-th (from 0) of several identical fills in one source —
     * one trade number, same size, same price, which m.Stock prints for an order filled in parts.
     * It is a duplicate only when that many such fills are already recorded.
     */
    public boolean isDuplicateTrade(Long portfolioId, String symbol, LocalDate date, BigDecimal quantity,
                                    BigDecimal price, String tradeReference, int occurrence) {
        return isDuplicateTrade(portfolioId, symbol, date, quantity, price, tradeReference, occurrence, null);
    }

    /**
     * Same check with {@code sourceEmailId}: two partial fills in the same contract note carrying
     * distinct exchange trade numbers are always separate fills, never collapsed by the fuzzy
     * LLM order-number fallback.
     */
    public boolean isDuplicateTrade(Long portfolioId, String symbol, LocalDate date, BigDecimal quantity,
                                    BigDecimal price, String tradeReference, int occurrence, String sourceEmailId) {
        if (tradeReference == null || tradeReference.isBlank()) {
            if (occurrence <= 0) return isDuplicateTrade(portfolioId, symbol, date, quantity, price);
            // Several identical fills in one source and no trade number: the n-th is a duplicate
            // only when at least n+1 identical fills are already recorded.
            if (portfolioId == null || symbol == null || date == null || quantity == null || price == null) return false;
            Optional<Holding> h0 = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase());
            if (h0.isEmpty()) return false;
            long same = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h0.get().getId()).stream()
                .filter(t -> date.equals(t.getTransactionDate()) && t.getQuantity() != null && t.getPrice() != null
                    && t.getQuantity().compareTo(quantity) == 0 && t.getPrice().compareTo(price) == 0)
                .count();
            return same > occurrence;
        }
        if (portfolioId == null || symbol == null || date == null || quantity == null || price == null) return false;
        Optional<Holding> holding = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase());
        if (holding.isEmpty()) return false;
        String ref = tradeReference.trim();
        int sameFills = 0;
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holding.get().getId())) {
            String theirs = t.getProvenance() != null ? t.getProvenance().getSourceReference() : null;
            // m.Stock prints one trade number on two fills of different sizes; only the same
            // number for the same quantity is the same trade.
            boolean sameFigures = date.equals(t.getTransactionDate()) && t.getQuantity() != null
                && t.getQuantity().compareTo(quantity) == 0 && t.getPrice() != null && t.getPrice().compareTo(price) == 0;
            boolean sameRef = theirs != null && theirs.equalsIgnoreCase(ref)
                && (t.getQuantity() == null || t.getQuantity().compareTo(quantity) == 0);
            boolean sameSourceDifferentRef = sourceEmailId != null && t.getProvenance() != null
                && sourceEmailId.equals(t.getProvenance().getSourceEmailId())
                && theirs != null && !theirs.isBlank() && !theirs.equalsIgnoreCase(ref);
            if (sameSourceDifferentRef) continue;
            // The model sometimes took the order number for the trade number, so a fill it booked
            // carries a reference no other read will quote; its figures are what identify it.
            // Two distinct short trade numbers (partial fills of an order on the same day) must
            // NOT be collapsed by this fallback.
            boolean modelRead = t.getProvenance() != null && t.getProvenance().getExtractionMethod() != null
                && t.getProvenance().getExtractionMethod().endsWith("_LLM");
            boolean orderNumberFallback = modelRead && (theirs == null || theirs.isBlank()
                || theirs.length() >= 12 || theirs.endsWith(ref) || ref.endsWith(theirs));
            if ((sameRef || sameFigures && orderNumberFallback) && ++sameFills > occurrence) return true;
            if (sameFigures && theirs == null) return true;
        }
        return false;
    }

    /**
     * Cross-source trade deduplication across different emails/documents:
     * catches the same buy or sell reported by two distinct sources (e.g. a broker summary email
     * on trade date T and a contract note PDF or settlement alert on T+1/T+2, OR one source
     * quoting gross-of-charges price and the other quoting net price + separate charges).
     *
     * <p>Never merges fills inside the same document, never merges opposite sides (BUY vs SELL),
     * and never merges two fills that carry distinct non-blank trade references.
     */
    public boolean isCrossSourceDuplicateTrade(Long portfolioId, String symbol, boolean sell,
                                               LocalDate date, BigDecimal quantity, BigDecimal price,
                                               BigDecimal charges, String tradeReference, String sourceEmailId) {
        if (portfolioId == null || symbol == null || date == null || quantity == null || price == null) return false;
        Optional<Holding> holding = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase());
        if (holding.isEmpty()) return false;
        Transaction.TransactionType expectedType = sell ? Transaction.TransactionType.SELL : Transaction.TransactionType.BUY;
        BigDecimal qtyTol = quantity.abs().multiply(new BigDecimal("0.001")).max(new BigDecimal("0.001"));
        BigDecimal candCharges = charges != null && charges.signum() > 0 ? charges : BigDecimal.ZERO;
        BigDecimal candBase = quantity.multiply(price);
        BigDecimal candTotal = sell ? candBase.subtract(candCharges) : candBase.add(candCharges);
        BigDecimal valueTol = candBase.abs().multiply(new BigDecimal("0.015")).max(new BigDecimal("50"));
        String cleanRef = tradeReference != null && !tradeReference.isBlank() ? tradeReference.trim() : null;

        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holding.get().getId())) {
            if (t.getType() != expectedType || t.getTransactionDate() == null
                    || t.getQuantity() == null || t.getPrice() == null) continue;
            if (t.getNotes() != null && t.getNotes().toLowerCase(java.util.Locale.ROOT).contains(OPENING_LOT_MARKER)) continue;
            String existingEmailId = t.getProvenance() != null ? t.getProvenance().getSourceEmailId() : null;
            if (sourceEmailId != null && sourceEmailId.equals(existingEmailId)) continue;
            String existingRef = t.getProvenance() != null ? t.getProvenance().getSourceReference() : null;
            if (cleanRef != null && existingRef != null && !existingRef.isBlank()
                    && !cleanRef.equalsIgnoreCase(existingRef.trim())) {
                continue;
            }
            if (Math.abs(ChronoUnit.DAYS.between(t.getTransactionDate(), date)) > 2) continue;
            if (t.getQuantity().subtract(quantity).abs().compareTo(qtyTol) > 0) continue;

            BigDecimal txnCharges = t.getCharges() != null && t.getCharges().signum() > 0 ? t.getCharges() : BigDecimal.ZERO;
            BigDecimal txnBase = t.getQuantity().multiply(t.getPrice());
            BigDecimal txnTotal = sell ? txnBase.subtract(txnCharges) : txnBase.add(txnCharges);

            boolean closeValue = candBase.subtract(txnBase).abs().compareTo(valueTol) <= 0
                || candTotal.subtract(txnTotal).abs().compareTo(valueTol) <= 0
                || candTotal.subtract(txnBase).abs().compareTo(valueTol) <= 0
                || candBase.subtract(txnTotal).abs().compareTo(valueTol) <= 0;
            if (closeValue) return true;
        }
        return false;
    }

    /**
     * One fund purchase reported by two emails — an SIP-instalment intimation and the purchase
     * confirmation, or an email and a CAS — rarely matches exactly: one gives the debit date and
     * the other the allotment date, one rounds units to 3 places and the other to 4. Exact
     * date/units/NAV matching booked both. Same fund, within a few days, and the same units (to
     * rounding) or the same rupee amount is the same purchase.
     */
    public boolean isDuplicateFundPurchase(Long portfolioId, String symbol, LocalDate date, BigDecimal units, BigDecimal nav) {
        return isDuplicateFundActivity(portfolioId, symbol, date, units, nav, false);
    }

    /**
     * Cross-source MF redemption dedup (request email vs CAMS/KFintech allotment confirmation,
     * T vs T+1/T+2 date, 3dp vs 4dp unit rounding).
     */
    public boolean isDuplicateFundRedemption(Long portfolioId, String symbol, LocalDate date, BigDecimal units, BigDecimal nav) {
        return isDuplicateFundActivity(portfolioId, symbol, date, units, nav, true);
    }

    private boolean isDuplicateFundActivity(Long portfolioId, String symbol, LocalDate date, BigDecimal units, BigDecimal nav, boolean redemption) {
        if (portfolioId == null || symbol == null || date == null || units == null || nav == null) return false;
        Optional<Holding> holding = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase());
        if (holding.isEmpty()) return false;
        BigDecimal amount = units.multiply(nav);
        BigDecimal unitTolerance = units.abs().multiply(new BigDecimal("0.002")).max(new BigDecimal("0.005"));
        BigDecimal amountTolerance = amount.abs().multiply(new BigDecimal("0.0002")).max(new BigDecimal("2"));
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holding.get().getId())) {
            boolean matchesType = redemption
                ? (t.getType() == Transaction.TransactionType.SELL)
                : (t.getType() == Transaction.TransactionType.BUY);
            if (!matchesType || t.getTransactionDate() == null || t.getQuantity() == null) continue;
            if (t.getNotes() != null && t.getNotes().toLowerCase(java.util.Locale.ROOT).contains(OPENING_LOT_MARKER)) continue;
            if (Math.abs(ChronoUnit.DAYS.between(t.getTransactionDate(), date)) > 4) continue;
            // Consecutive daily SIPs share the same amount within 4 days, but have distinct
            // allotment dates and distinct exact NAVs; only collapse across dates when the NAV
            // matches (same allotment reported a day apart) or the stored row was an estimated order.
            boolean estimated = t.getNotes() != null && t.getNotes().toLowerCase(java.util.Locale.ROOT).contains("estimated");
            boolean bothExactNav = t.getPrice() != null
                && t.getPrice().stripTrailingZeros().scale() >= 3
                && nav.stripTrailingZeros().scale() >= 3;
            BigDecimal navTol = bothExactNav ? new BigDecimal("0.0005") : new BigDecimal("0.01");
            if (!date.equals(t.getTransactionDate()) && !estimated && t.getPrice() != null
                    && t.getPrice().subtract(nav).abs().compareTo(navTol) > 0) {
                continue;
            }
            boolean sameUnits = t.getQuantity().subtract(units).abs().compareTo(unitTolerance) <= 0;
            boolean sameAmount = t.getPrice() != null
                && t.getQuantity().multiply(t.getPrice()).subtract(amount).abs().compareTo(amountTolerance) <= 0;
            if (sameUnits || sameAmount) return true;
        }
        return false;
    }

    /** What a corporate-action booking did — or why it could not be booked. */
    public record CorporateActionResult(boolean booked, boolean duplicate, String detail) {
        static CorporateActionResult ok(String d) { return new CorporateActionResult(true, false, d); }
        static CorporateActionResult dup(String d) { return new CorporateActionResult(false, true, d); }
    }

    /**
     * A split: every share held on the record date becomes {@code to/from} shares. Lots keep
     * their purchase dates and total cost; the price per share divides. Booked once per holding
     * per date.
     *
     * @throws IllegalArgumentException when the stock is not held or the ratio is unusable
     */
    @Transactional
    public CorporateActionResult recordSplit(Long portfolioId, String symbol, BigDecimal from, BigDecimal to,
                                             LocalDate recordDate, com.marketai.common.ledger.Provenance provenance) {
        Holding h = requireHeld(portfolioId, symbol, "split");
        requireRatio(from, to, "split");
        if (hasAction(h, Transaction.TransactionType.SPLIT, recordDate)) {
            return CorporateActionResult.dup("The " + from.stripTrailingZeros().toPlainString() + ":"
                + to.stripTrailingZeros().toPlainString() + " split of " + h.getSymbol() + " on " + recordDate + " is already recorded.");
        }
        transactionRepository.save(Transaction.builder().holding(h).type(Transaction.TransactionType.SPLIT)
            .quantity(BigDecimal.ZERO).price(BigDecimal.ZERO).ratioFrom(from).ratioTo(to)
            .transactionDate(recordDate).notes("Split " + from.stripTrailingZeros().toPlainString() + ":" + to.stripTrailingZeros().toPlainString())
            .provenance(provenance).build());
        if (h.getCurrentPrice() != null && h.getCurrentPrice().signum() > 0) {
            h.setCurrentPrice(h.getCurrentPrice().multiply(from).divide(to, 4, RoundingMode.HALF_UP));
        }
        h.setPriceAsOf(null);
        recomputeFromLedger(h);
        return CorporateActionResult.ok("Split " + from.stripTrailingZeros().toPlainString() + ":"
            + to.stripTrailingZeros().toPlainString() + " recorded for " + h.getSymbol());
    }

    /**
     * Bonus shares: {@code to} new shares for every {@code from} held on the record date, or
     * the number stated as credited. They cost nil and are acquired on the allotment date,
     * which is how they are taxed. Fractional entitlements are paid in cash, not shares, so the
     * computed number is rounded down.
     */
    @Transactional
    public CorporateActionResult recordBonus(Long portfolioId, String symbol, BigDecimal from, BigDecimal to,
                                             BigDecimal statedUnits, LocalDate allotmentDate,
                                             com.marketai.common.ledger.Provenance provenance) {
        Holding h = requireHeld(portfolioId, symbol, "bonus issue");
        if (hasAction(h, Transaction.TransactionType.BONUS, allotmentDate)) {
            return CorporateActionResult.dup("The bonus issue of " + h.getSymbol() + " on " + allotmentDate + " is already recorded.");
        }
        BigDecimal heldBefore = unitsHeldOn(h, allotmentDate);
        BigDecimal units = statedUnits;
        if (units == null || units.signum() <= 0) {
            requireRatio(from, to, "bonus issue");
            units = heldBefore.multiply(to).divide(from, 0, RoundingMode.FLOOR);
        }
        if (units.signum() <= 0) {
            throw new IllegalArgumentException("No bonus shares of " + h.getSymbol() + " are due on " + allotmentDate
                + " — nothing was held on that date according to the recorded trades.");
        }
        transactionRepository.save(Transaction.builder().holding(h).type(Transaction.TransactionType.BONUS)
            .quantity(units).price(BigDecimal.ZERO).ratioFrom(from).ratioTo(to)
            .transactionDate(allotmentDate).notes("Bonus shares").provenance(provenance).build());
        if (h.getCurrentPrice() != null && h.getCurrentPrice().signum() > 0) {
            if (heldBefore.signum() > 0) {
                h.setCurrentPrice(h.getCurrentPrice().multiply(heldBefore)
                    .divide(heldBefore.add(units), 4, RoundingMode.HALF_UP));
            } else if (from != null && to != null && from.signum() > 0 && to.signum() > 0) {
                h.setCurrentPrice(h.getCurrentPrice().multiply(from)
                    .divide(from.add(to), 4, RoundingMode.HALF_UP));
            } else {
                h.setCurrentPrice(null);
            }
        }
        h.setPriceAsOf(null);
        recomputeFromLedger(h);
        return CorporateActionResult.ok(units.stripTrailingZeros().toPlainString() + " bonus share(s) of " + h.getSymbol() + " recorded");
    }

    /**
     * An amalgamation: shares of the merged company are exchanged for shares of the surviving
     * one at a ratio, tax-neutrally — the new shares keep the old purchase dates and cost. Booked
     * as a split by the exchange ratio plus a change of symbol. When the surviving company is
     * already held, the two positions' lots would have to be combined, which is left to the user
     * rather than done by rewriting trades.
     */
    @Transactional
    public CorporateActionResult recordMerger(Long portfolioId, String symbol, String newSymbol, BigDecimal from,
                                              BigDecimal to, LocalDate effectiveDate,
                                              com.marketai.common.ledger.Provenance provenance) {
        Holding h = requireHeld(portfolioId, symbol, "merger");
        requireRatio(from, to, "merger");
        if (newSymbol == null || newSymbol.isBlank()) {
            throw new IllegalArgumentException("The merger of " + h.getSymbol() + " does not name the company whose shares replace it.");
        }
        String target = newSymbol.toUpperCase();
        if (holdingRepository.findByPortfolioIdAndSymbol(portfolioId, target).isPresent()) {
            throw new IllegalArgumentException(h.getSymbol() + " was merged into " + target + ", which you already hold. "
                + "Combine the two positions by hand so each purchase keeps its own date and cost.");
        }
        if (hasAction(h, Transaction.TransactionType.SPLIT, effectiveDate)) {
            return CorporateActionResult.dup("The merger of " + h.getSymbol() + " on " + effectiveDate + " is already recorded.");
        }
        String old = h.getSymbol();
        transactionRepository.save(Transaction.builder().holding(h).type(Transaction.TransactionType.SPLIT)
            .quantity(BigDecimal.ZERO).price(BigDecimal.ZERO).ratioFrom(from).ratioTo(to)
            .transactionDate(effectiveDate).notes("Merged from " + old + " into " + target)
            .provenance(provenance).build());
        h.setSymbol(target);
        h.setName(target.replace(".NS", "").replace(".BO", ""));
        h.setIsin(null);                 // the old company's ISIN no longer identifies this position
        h.setCurrentPrice(null);         // the old company's price is not the new one's
        h.setPriceAsOf(null);
        h.setUpdatedAt(LocalDateTime.now());
        holdingRepository.save(h);
        recomputeFromLedger(h);
        return CorporateActionResult.ok(old + " merged into " + target + " at " + from.stripTrailingZeros().toPlainString()
            + ":" + to.stripTrailingZeros().toPlainString());
    }

    /**
     * A tax-neutral demerger (Income Tax Act s.49(2C)/(2D) & s.2(42A)): the parent position retains
     * {@code (1 - costApportionmentShare)} of its historical cost basis, while the resulting company
     * receives {@code floor(held * ratioTo / ratioFrom)} shares via {@code TRANSFER_IN} carrying
     * {@code costApportionmentShare} of each open parent lot's cost and preserving the original
     * purchase dates for long-term/short-term holding period determination.
     */
    @Transactional
    public CorporateActionResult recordDemerger(Long portfolioId, String symbol, String newSymbol,
                                              BigDecimal ratioFrom, BigDecimal ratioTo,
                                              BigDecimal costApportionmentShare, LocalDate effectiveDate,
                                              com.marketai.common.ledger.Provenance provenance) {
        Holding parent = requireHeld(portfolioId, symbol, "demerger");
        requireRatio(ratioFrom, ratioTo, "demerger");
        if (costApportionmentShare == null || costApportionmentShare.signum() <= 0
                || costApportionmentShare.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("Demerger cost apportionment share must be strictly between 0 and 1.");
        }
        if (newSymbol == null || newSymbol.isBlank()) {
            throw new IllegalArgumentException("The demerger of " + parent.getSymbol() + " does not name the resulting company.");
        }
        LocalDate date = effectiveDate != null ? effectiveDate : LocalDate.now();
        if (hasAction(parent, Transaction.TransactionType.DEMERGER, date)) {
            return CorporateActionResult.dup("The demerger of " + parent.getSymbol() + " on " + date + " is already recorded.");
        }

        List<Transaction> parentLedger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(parent.getId());
        List<Transaction> upToDate = parentLedger.stream()
            .filter(t -> t.getTransactionDate() != null && !t.getTransactionDate().isAfter(date))
            .toList();
        BigDecimal held = unitsHeldOn(parent, date);
        if (held.signum() <= 0) {
            throw new IllegalArgumentException("No shares of " + parent.getSymbol() + " were held on " + date + " for demerger.");
        }

        BigDecimal newUnitsTotal = held.multiply(ratioTo).divide(ratioFrom, 0, RoundingMode.FLOOR);
        BigDecimal parentRemainingShare = BigDecimal.ONE.subtract(costApportionmentShare);
        LedgerPosition posBefore = upToDate.isEmpty()
            ? new LedgerPosition(held, parent.getAverageCost() != null ? parent.getAverageCost() : BigDecimal.ZERO)
            : replayPosition(upToDate);
        BigDecimal totalParentCost = posBefore.quantity().multiply(posBefore.averageCost());

        transactionRepository.save(Transaction.builder()
            .holding(parent)
            .type(Transaction.TransactionType.DEMERGER)
            .quantity(BigDecimal.ZERO)
            .price(BigDecimal.ZERO)
            .ratioFrom(BigDecimal.ONE)
            .ratioTo(parentRemainingShare)
            .transactionDate(date)
            .notes("Demerger of " + newSymbol.trim().toUpperCase()
                + " (parent retains " + parentRemainingShare.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "% cost)")
            .provenance(provenance)
            .build());
        parent.setPriceAsOf(null);
        recomputeFromLedger(parent);

        if (newUnitsTotal.signum() > 0) {
            Portfolio pf = parent.getPortfolio();
            String targetSym = newSymbol.trim().toUpperCase();
            Holding resulting = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, targetSym)
                .orElseGet(() -> holdingRepository.save(Holding.builder()
                    .portfolio(pf)
                    .symbol(targetSym)
                    .name(targetSym.replace(".NS", "").replace(".BO", ""))
                    .broker(parent.getBroker())
                    .dpId(parent.getDpId())
                    .clientId(parent.getClientId())
                    .quantity(BigDecimal.ZERO)
                    .averageCost(BigDecimal.ZERO)
                    .build()));

            List<com.marketai.tax.lot.FifoLedger.Trade> trades = upToDate.stream()
                .map(t -> com.marketai.tax.lot.FifoLedger.Trade.of(t, grandfatherFmv(parent.getSymbol(), t)))
                .toList();
            List<com.marketai.tax.lot.TaxLot> openLots = com.marketai.tax.lot.FifoLedger.replay(trades).openLots();

            BigDecimal costToTransfer = totalParentCost.multiply(costApportionmentShare).setScale(4, RoundingMode.HALF_UP);
            if (openLots.isEmpty()) {
                LocalDate acqDate = parent.getBuyDate() != null ? parent.getBuyDate() : date;
                BigDecimal perUnit = costToTransfer.divide(newUnitsTotal, 4, RoundingMode.HALF_UP);
                transactionRepository.save(Transaction.builder()
                    .holding(resulting)
                    .type(Transaction.TransactionType.TRANSFER_IN)
                    .quantity(newUnitsTotal)
                    .price(perUnit)
                    .charges(BigDecimal.ZERO)
                    .transactionDate(acqDate)
                    .acquisitionDateUnknown(parent.getBuyDate() == null)
                    .notes("Demerger allotment from " + parent.getSymbol() + " (effective " + date + ")")
                    .provenance(provenance)
                    .build());
                if (resulting.getBuyDate() == null || acqDate.isBefore(resulting.getBuyDate())) {
                    resulting.setBuyDate(acqDate);
                }
            } else {
                BigDecimal openQtySum = openLots.stream()
                    .map(com.marketai.tax.lot.TaxLot::units)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal unitsAssigned = BigDecimal.ZERO;
                BigDecimal costAssigned = BigDecimal.ZERO;
                for (int i = 0; i < openLots.size(); i++) {
                    var lot = openLots.get(i);
                    boolean last = (i == openLots.size() - 1);
                    BigDecimal lotNewUnits = last
                        ? newUnitsTotal.subtract(unitsAssigned)
                        : newUnitsTotal.multiply(lot.units()).divide(openQtySum, 0, RoundingMode.FLOOR);
                    if (lotNewUnits.signum() <= 0 && !last) continue;
                    if (lotNewUnits.signum() <= 0) break;
                    BigDecimal lotCost = last
                        ? costToTransfer.subtract(costAssigned).max(BigDecimal.ZERO)
                        : lot.units().multiply(lot.costPerUnit()).multiply(costApportionmentShare).setScale(4, RoundingMode.HALF_UP);
                    unitsAssigned = unitsAssigned.add(lotNewUnits);
                    costAssigned = costAssigned.add(lotCost);
                    BigDecimal perUnit = lotCost.divide(lotNewUnits, 4, RoundingMode.HALF_UP);
                    LocalDate acqDate = lot.acquiredOn() != null ? lot.acquiredOn() : date;
                    transactionRepository.save(Transaction.builder()
                        .holding(resulting)
                        .type(Transaction.TransactionType.TRANSFER_IN)
                        .quantity(lotNewUnits)
                        .price(perUnit)
                        .charges(BigDecimal.ZERO)
                        .transactionDate(acqDate)
                        .acquisitionDateUnknown(lot.acquisitionDateUnknown())
                        .notes("Demerger allotment from " + parent.getSymbol() + " (effective " + date + ")")
                        .provenance(provenance)
                        .build());
                    if (resulting.getBuyDate() == null || acqDate.isBefore(resulting.getBuyDate())) {
                        resulting.setBuyDate(acqDate);
                    }
                }
            }
            recomputeFromLedger(resulting);
        }
        return CorporateActionResult.ok(parent.getSymbol() + " demerged into " + newSymbol.trim().toUpperCase()
            + " (" + newUnitsTotal.stripTrailingZeros().toPlainString() + " share(s))");
    }

    /**
     * Tax-neutral transfer of {@code qty} units between two portfolios owned by the same user
     * (e.g., broker-to-broker demat transfer). Uses {@code TRANSFER_OUT} / {@code TRANSFER_IN} so
     * no capital-gains disposal or {@code MfRedemption} is emitted, while preserving each transferred
     * FIFO lot's original cost basis and purchase date.
     */
    @Transactional
    public Holding transferHolding(Long fromPortfolioId, Long toPortfolioId, Long holdingId, Long userId,
                                   BigDecimal qty, LocalDate transferDate,
                                   com.marketai.common.ledger.Provenance provenance) {
        if (fromPortfolioId.equals(toPortfolioId)) {
            throw new IllegalArgumentException("Source and destination portfolios must be different.");
        }
        portfolioRepository.findByIdAndUserId(fromPortfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", fromPortfolioId));
        Portfolio targetPortfolio = portfolioRepository.findByIdAndUserId(toPortfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", toPortfolioId));
        Holding source = holdingRepository.findByIdAndPortfolioId(holdingId, fromPortfolioId)
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));

        if (qty == null || qty.signum() <= 0) {
            throw new IllegalArgumentException("Transfer quantity must be greater than zero.");
        }
        BigDecimal held = source.getQuantity() == null ? BigDecimal.ZERO : source.getQuantity();
        if (qty.compareTo(held) > 0) {
            throw new IllegalArgumentException("Cannot transfer " + qty.stripTrailingZeros().toPlainString()
                + " units of " + source.getSymbol() + ": only " + held.stripTrailingZeros().toPlainString() + " are held.");
        }
        LocalDate date = transferDate != null ? transferDate : LocalDate.now();
        if (date.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Transfer date " + date + " is in the future.");
        }

        List<Transaction> ledger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(source.getId());
        if (ledger.isEmpty() && held.signum() > 0) {
            Transaction opening = transactionRepository.save(Transaction.builder()
                .holding(source)
                .type(Transaction.TransactionType.BUY)
                .quantity(held)
                .price(source.getAverageCost() != null ? source.getAverageCost() : BigDecimal.ZERO)
                .charges(BigDecimal.ZERO)
                .transactionDate(source.getBuyDate() != null ? source.getBuyDate() : date)
                .acquisitionDateUnknown(source.getBuyDate() == null)
                .notes("Opening balance recorded before portfolio transfer")
                .build());
            ledger = List.of(opening);
        }

        List<Transaction> withOut = new ArrayList<>(ledger);
        withOut.add(Transaction.builder().type(Transaction.TransactionType.TRANSFER_OUT).quantity(qty)
            .price(BigDecimal.ZERO).transactionDate(date).build());
        withOut.sort(Comparator.comparing(Transaction::getTransactionDate, Comparator.nullsFirst(Comparator.naturalOrder())));
        String shortfall = firstOversell(withOut);
        if (shortfall != null) {
            throw new IllegalArgumentException("Cannot transfer " + source.getSymbol() + ": " + shortfall);
        }

        // Determine the exact FIFO lots that leave source on `date` via a synthetic probe sale.
        List<Transaction> upToDate = ledger.stream()
            .filter(t -> t.getTransactionDate() != null && !t.getTransactionDate().isAfter(date))
            .toList();
        List<com.marketai.tax.lot.FifoLedger.Trade> probeTrades = new ArrayList<>();
        for (Transaction t : upToDate) {
            probeTrades.add(com.marketai.tax.lot.FifoLedger.Trade.of(t, grandfatherFmv(source.getSymbol(), t)));
        }
        probeTrades.add(new com.marketai.tax.lot.FifoLedger.Trade("TRANSFER-PROBE", date, false, qty, BigDecimal.ZERO));
        List<com.marketai.tax.lot.FifoLedger.Disposal> movedLots = com.marketai.tax.lot.FifoLedger.replay(probeTrades).disposals().stream()
            .filter(d -> "TRANSFER-PROBE".equals(d.saleId()))
            .toList();

        BigDecimal totalMovedCost = movedLots.stream()
            .map(com.marketai.tax.lot.FifoLedger.Disposal::cost)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal weightedUnitCost = totalMovedCost.signum() > 0
            ? totalMovedCost.divide(qty, 4, RoundingMode.HALF_UP)
            : (source.getAverageCost() != null ? source.getAverageCost() : BigDecimal.ZERO);

        transactionRepository.save(Transaction.builder()
            .holding(source)
            .type(Transaction.TransactionType.TRANSFER_OUT)
            .quantity(qty)
            .price(weightedUnitCost)
            .charges(BigDecimal.ZERO)
            .transactionDate(date)
            .notes("Transferred to portfolio #" + toPortfolioId)
            .provenance(provenance)
            .build());
        recomputeFromLedger(source);

        Optional<Holding> existingTarget = holdingRepository.findByPortfolioIdAndSymbol(toPortfolioId, source.getSymbol().toUpperCase());
        if (existingTarget.isEmpty() && source.getIsin() != null && !source.getIsin().isBlank()) {
            existingTarget = holdingRepository.findByPortfolioIdAndIsinIgnoreCase(toPortfolioId, source.getIsin().trim()).stream().findFirst();
        }
        Holding target = existingTarget.orElseGet(() -> holdingRepository.save(Holding.builder()
            .portfolio(targetPortfolio)
            .symbol(source.getSymbol().toUpperCase())
            .name(source.getName())
            .isin(source.getIsin())
            .amfiSchemeCode(source.getAmfiSchemeCode())
            .folio(source.getFolio())
            .dpId(source.getDpId())
            .clientId(source.getClientId())
            .currentPrice(source.getCurrentPrice())
            .priceAsOf(source.getPriceAsOf())
            .quantity(BigDecimal.ZERO)
            .averageCost(BigDecimal.ZERO)
            .build()));

        if (movedLots.isEmpty()) {
            LocalDate acqDate = source.getBuyDate() != null ? source.getBuyDate() : date;
            transactionRepository.save(Transaction.builder()
                .holding(target)
                .type(Transaction.TransactionType.TRANSFER_IN)
                .quantity(qty)
                .price(weightedUnitCost)
                .charges(BigDecimal.ZERO)
                .transactionDate(acqDate)
                .acquisitionDateUnknown(source.getBuyDate() == null)
                .notes("Transferred from portfolio #" + fromPortfolioId + " on " + date)
                .provenance(provenance)
                .build());
            if (target.getBuyDate() == null || acqDate.isBefore(target.getBuyDate())) {
                target.setBuyDate(acqDate);
            }
        } else {
            for (var d : movedLots) {
                LocalDate acqDate = d.acquiredOn() != null ? d.acquiredOn() : date;
                BigDecimal unitCost = d.units().signum() > 0
                    ? d.cost().divide(d.units(), 4, RoundingMode.HALF_UP)
                    : weightedUnitCost;
                transactionRepository.save(Transaction.builder()
                    .holding(target)
                    .type(Transaction.TransactionType.TRANSFER_IN)
                    .quantity(d.units())
                    .price(unitCost)
                    .charges(BigDecimal.ZERO)
                    .transactionDate(acqDate)
                    .acquisitionDateUnknown(d.acquisitionDateUnknown())
                    .notes("Transferred from portfolio #" + fromPortfolioId + " on " + date)
                    .provenance(provenance)
                    .build());
                if (target.getBuyDate() == null || acqDate.isBefore(target.getBuyDate())) {
                    target.setBuyDate(acqDate);
                }
            }
        }
        return recomputeFromLedger(target);
    }

    /** Matches an equity or MF dividend against one of the user's tracked holdings by ISIN, symbol, or company name. */
    @Transactional(readOnly = true)
    public Optional<Holding> findDividendTarget(Long userId, String companyOrSymbol, String isin) {
        if (userId == null) return Optional.empty();
        List<Holding> all = new ArrayList<>();
        for (Portfolio p : getUserPortfolios(userId)) {
            all.addAll(holdingRepository.findByPortfolioId(p.getId()));
        }
        if (all.isEmpty()) return Optional.empty();

        if (isin != null && !isin.isBlank()) {
            String cleanIsin = isin.trim();
            List<Holding> byIsin = all.stream()
                .filter(h -> cleanIsin.equalsIgnoreCase(h.getIsin()))
                .toList();
            if (!byIsin.isEmpty()) {
                return Optional.of(byIsin.stream()
                    .filter(h -> h.getQuantity() != null && h.getQuantity().signum() > 0)
                    .findFirst().orElse(byIsin.get(0)));
            }
        }
        if (companyOrSymbol == null || companyOrSymbol.isBlank()) return Optional.empty();
        String norm = companyOrSymbol.trim().toUpperCase(java.util.Locale.ROOT);
        String bare = norm.replace(".NS", "").replace(".BO", "");

        for (Holding h : all) {
            if (h.getSymbol() == null) continue;
            String hs = h.getSymbol().toUpperCase(java.util.Locale.ROOT);
            if (hs.equals(norm) || nseBase(hs).equals(bare)) {
                return Optional.of(h);
            }
        }
        String alphaTarget = companyOrSymbol.toLowerCase(java.util.Locale.ROOT)
            .replaceAll("\\b(limited|ltd|industries|corp|corporation|india|private|pvt)\\b", "")
            .replaceAll("[^a-z0-9]", "");
        if (alphaTarget.length() >= 4) {
            List<Holding> nameMatches = all.stream().filter(h -> {
                if (h.getName() == null) return false;
                String hn = h.getName().toLowerCase(java.util.Locale.ROOT)
                    .replaceAll("\\b(limited|ltd|industries|corp|corporation|india|private|pvt)\\b", "")
                    .replaceAll("[^a-z0-9]", "");
                return hn.equals(alphaTarget) || (hn.length() >= 4 && (hn.contains(alphaTarget) || alphaTarget.contains(hn)));
            }).toList();
            if (nameMatches.size() == 1) return Optional.of(nameMatches.get(0));
        }
        return Optional.empty();
    }

    private Holding requireHeld(Long portfolioId, String symbol, String what) {
        if (symbol == null) throw new IllegalArgumentException("The " + what + " does not name a stock.");
        return holdingRepository.findByPortfolioIdAndSymbol(portfolioId, symbol.toUpperCase())
            .orElseThrow(() -> new IllegalArgumentException("A " + what + " of " + symbol
                + " was found, but " + symbol + " is not held — import its purchases first."));
    }

    private static void requireRatio(BigDecimal from, BigDecimal to, String what) {
        if (from == null || to == null || from.signum() <= 0 || to.signum() <= 0) {
            throw new IllegalArgumentException("The " + what + " ratio could not be read.");
        }
    }

    private boolean hasAction(Holding h, Transaction.TransactionType type, LocalDate date) {
        return transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()).stream()
            .anyMatch(t -> t.getType() == type && date != null && date.equals(t.getTransactionDate()));
    }

    /** Units held at the end of {@code date} by the recorded trades. */
    private BigDecimal unitsHeldOn(Holding h, LocalDate date) {
        BigDecimal qty = BigDecimal.ZERO;
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())) {
            if (t.getTransactionDate() == null || t.getTransactionDate().isAfter(date)) continue;
            if (t.getType() == Transaction.TransactionType.DEMERGER) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null) qty = qty.multiply(m);
            } else if (t.addsUnits()) {
                qty = qty.add(t.getQuantity());
            } else {
                qty = qty.subtract(t.getQuantity()).max(BigDecimal.ZERO);
            }
        }
        return qty;
    }

    /**
     * The portfolio already holding this fund, by ISIN, else by its name-derived symbol: an
     * emailed purchase belongs with the units a CAS loaded, which need not be in the first
     * portfolio. Booked into the first instead, each SIP instalment the CAS already counted
     * became a second holding of the same fund. Of several, one carrying an ISIN is preferred.
     */
    @Transactional(readOnly = true)
    public Optional<Portfolio> portfolioHoldingFund(Long userId, String nameSymbol, String isin) {
        List<Portfolio> portfolios = getUserPortfolios(userId);
        if (isin != null && !isin.isBlank()) {
            for (Portfolio p : portfolios) {
                if (!holdingRepository.findByPortfolioIdAndIsinIgnoreCase(p.getId(), isin.trim()).isEmpty()) return Optional.of(p);
            }
        }
        Portfolio withoutIsin = null;
        for (Portfolio p : portfolios) {
            Optional<Holding> h = holdingRepository.findByPortfolioIdAndSymbol(p.getId(), nameSymbol.toUpperCase());
            if (h.isEmpty()) continue;
            if (h.get().getIsin() != null && !h.get().getIsin().isBlank()) return Optional.of(p);
            if (withoutIsin == null) withoutIsin = p;
        }
        return Optional.ofNullable(withoutIsin);
    }

    /**
     * The symbol a fund transaction belongs under, given the name-derived symbol and the ISIN
     * (if the source stated one):
     * <ul>
     *   <li>a holding already carrying this ISIN — its symbol, whatever it is called;</li>
     *   <li>otherwise the name-derived symbol, unless a holding under it carries a
     *       <i>different</i> ISIN — then it is another plan or option of a similarly named
     *       fund, and this one gets its own symbol, suffixed with its ISIN.</li>
     * </ul>
     * Without an ISIN the name-derived symbol is used as before.
     */
    @Transactional(readOnly = true)
    public String resolveFundSymbol(Long portfolioId, String nameSymbol, String isin) {
        if (isin == null || isin.isBlank()) return nameSymbol;
        String id = isin.trim().toUpperCase();
        List<Holding> byIsin = holdingRepository.findByPortfolioIdAndIsinIgnoreCase(portfolioId, id);
        if (!byIsin.isEmpty()) return byIsin.get(0).getSymbol();
        Optional<Holding> byName = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, nameSymbol.toUpperCase());
        if (byName.isPresent() && byName.get().getIsin() != null && !byName.get().getIsin().isBlank()
                && !byName.get().getIsin().trim().equalsIgnoreCase(id)) {
            String base = nameSymbol.toUpperCase().endsWith(".MF")
                ? nameSymbol.substring(0, nameSymbol.length() - 3) : nameSymbol;
            return base + "-" + id + ".MF";
        }
        return nameSymbol;
    }

    /** Marks the single BUY a holdings summary was loaded as: the units and cost the statement
     *  stated, dated the day of import because the statement gave no purchase dates. */
    static final String OPENING_LOT_MARKER = "buy date unknown";

    private Optional<Transaction> openingLot(Long holdingId) {
        return transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null
                && t.getNotes().toLowerCase(java.util.Locale.ROOT).contains(OPENING_LOT_MARKER)
                && !t.getNotes().contains(ASSUMED_OPENING_NOTE)
                && t.getQuantity() != null && t.getQuantity().signum() > 0)
            .findFirst();
    }

    /**
     * Finds the placeholder or summary opening lot that a newly booked dated purchase replaces:
     * prefers an {@link #ASSUMED_OPENING_NOTE} placeholder dated on or after {@code purchaseDate}
     * (so real contract-note buys replace assumed shortfalls even when an earlier broker statement
     * opening lot exists), else falls back to the earliest statement-summary opening lot on or
     * after {@code purchaseDate}.
     */
    private Optional<Transaction> openingLotForCarve(Long holdingId, LocalDate purchaseDate) {
        List<Transaction> txns = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId);
        Optional<Transaction> assumed = txns.stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null
                && t.getNotes().contains(ASSUMED_OPENING_NOTE)
                && t.getTransactionDate() != null && !purchaseDate.isAfter(t.getTransactionDate())
                && t.getQuantity() != null && t.getQuantity().signum() > 0)
            .findFirst();
        if (assumed.isPresent()) return assumed;
        return txns.stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null
                && t.getNotes().toLowerCase(java.util.Locale.ROOT).contains(OPENING_LOT_MARKER)
                && t.getTransactionDate() != null && !purchaseDate.isAfter(t.getTransactionDate())
                && t.getQuantity() != null && t.getQuantity().signum() > 0)
            .findFirst();
    }

    /**
     * True when this holding was loaded from a summary dated on or after {@code date}: whatever
     * happened to it that day is already inside the summary's units.
     */
    public boolean predatesOpeningLot(Long holdingId, LocalDate date) {
        if (holdingId == null || date == null) return false;
        return openingLot(holdingId).map(t -> !date.isAfter(t.getTransactionDate())).orElse(false);
    }

    /**
     * A purchase dated before the summary or assumed-opening placeholder a holding carries is
     * already counted in those units. Adding it as well double-counted it: every SIP instalment
     * or replayed partial fill grew the holding by units it never had. Instead the purchase is
     * carved out of the opening/assumed lot — that lot shrinks (or is deleted when exhausted) so
     * total units stay accurate while the holding gains its real purchase date and true cost basis.
     */
    private void carveFromOpeningLot(Holding holding, AddHoldingRequest req) {
        if (req.getTransactionDate() == null || req.getQuantity() == null || req.getPrice() == null) return;
        Transaction lot = openingLotForCarve(holding.getId(), req.getTransactionDate()).orElse(null);
        if (lot == null || req.getTransactionDate().isAfter(lot.getTransactionDate())) return;
        BigDecimal units = req.getQuantity();
        // Allow for the summary rounding units to 3 decimals.
        BigDecimal tolerance = new BigDecimal("0.01");
        if (lot.getQuantity().add(tolerance).compareTo(units) < 0) return; // not covered by the lot
        BigDecimal remaining = lot.getQuantity().subtract(units);
        boolean isAssumed = lot.getNotes() != null && lot.getNotes().contains(ASSUMED_OPENING_NOTE);
        if (remaining.compareTo(tolerance) <= 0) {
            transactionRepository.delete(lot);
            log.info("{} of {} fully replaced by dated purchases",
                isAssumed ? "Assumed opening lot" : "Opening lot", holding.getSymbol());
            return;
        }
        lot.setQuantity(remaining);
        // For a statement-summary lot, subtract the carved purchase's cost; for an assumed
        // placeholder lot, keep the assumed sale price on the remaining unreplaced units.
        if (!isAssumed) {
            BigDecimal lotCost = remaining.add(units).multiply(lot.getPrice());
            BigDecimal restCost = lotCost.subtract(units.multiply(req.getPrice()));
            if (restCost.signum() > 0) lot.setPrice(restCost.divide(remaining, 4, RoundingMode.HALF_UP));
        }
        transactionRepository.save(lot);
    }

    @Transactional
    public Holding addHolding(Long portfolioId, Long userId, AddHoldingRequest req) {
        Portfolio portfolio = portfolioRepository.findByIdAndUserId(portfolioId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));

        Optional<Holding> existing = holdingRepository
                .findByPortfolioIdAndSymbol(portfolioId, req.getSymbol().toUpperCase());
        // A fund's symbol is derived from its name, and two statements spell a name differently.
        // The ISIN is the identity: the same ISIN is the same holding whatever it is called.
        if (existing.isPresent() && req.getIsin() != null && !req.getIsin().isBlank()
                && existing.get().getIsin() != null && !existing.get().getIsin().isBlank()
                && !existing.get().getIsin().trim().equalsIgnoreCase(req.getIsin().trim())) {
            // Same symbol, different security — never pool two funds' units.
            throw new IllegalArgumentException("A holding named " + req.getSymbol() + " already exists for ISIN "
                + existing.get().getIsin() + ", but this purchase is for ISIN " + req.getIsin() + ".");
        }
        if (existing.isEmpty() && req.getIsin() != null && !req.getIsin().isBlank()) {
            String reqTail = folioTailOf(req.getFolio());
            existing = holdingRepository.findByPortfolioIdAndIsinIgnoreCase(portfolioId, req.getIsin().trim())
                    .stream()
                    .filter(h -> {
                        // Never merge a folio-specified MF purchase/assumed opening into a holding
                        // belonging to a different folio (lots must remain strictly folio-scoped).
                        String hTail = folioTailOf(h.getFolio());
                        return reqTail.isEmpty() || hTail.isEmpty() || reqTail.equalsIgnoreCase(hTail);
                    })
                    .findFirst();
        }

        Holding holding;
        if (existing.isPresent()) {
            holding = existing.get();
            // Fill broker/folio only if not already set
            if (holding.getBroker() == null && req.getBroker() != null) {
                holding.setBroker(req.getBroker());
            }
            if (holding.getFolio() == null && req.getFolio() != null) {
                holding.setFolio(req.getFolio());
            }
            if (holding.getIsin() == null && req.getIsin() != null) {
                holding.setIsin(req.getIsin());
            }
            if (holding.getDpId() == null && req.getDpId() != null) {
                holding.setDpId(req.getDpId());
            }
            if (holding.getClientId() == null && req.getClientId() != null) {
                holding.setClientId(req.getClientId());
            }
            // Update buyDate if the new transaction is earlier
            if (req.getTransactionDate() != null) {
                if (holding.getBuyDate() == null || req.getTransactionDate().isBefore(holding.getBuyDate())) {
                    holding.setBuyDate(req.getTransactionDate());
                }
            }
        } else {
            holding = Holding.builder()
                    .portfolio(portfolio)
                    .symbol(req.getSymbol().toUpperCase())
                    .name(req.getName())
                    .quantity(req.getQuantity())
                    .averageCost(req.getPrice())
                    .build();
            if (req.getBroker() != null) {
                holding.setBroker(req.getBroker());
            }
            if (req.getFolio() != null) {
                holding.setFolio(req.getFolio());
            }
            if (req.getIsin() != null) {
                holding.setIsin(req.getIsin());
            }
            if (req.getDpId() != null) {
                holding.setDpId(req.getDpId());
            }
            if (req.getClientId() != null) {
                holding.setClientId(req.getClientId());
            }
            holding.setBuyDate(req.getTransactionDate());
        }

        holding = holdingRepository.save(holding);
        if (existing.isPresent()) carveFromOpeningLot(holding, req);

        BigDecimal charges = req.getCharges() != null ? req.getCharges() : BigDecimal.ZERO;
        if (charges.signum() == 0 && req.getStampDuty() != null && req.getStampDuty().signum() > 0) {
            charges = req.getStampDuty();
        }
        Transaction txn = Transaction.builder()
                .holding(holding)
                .type(Transaction.TransactionType.BUY)
                .quantity(req.getQuantity())
                .price(req.getPrice())
                .charges(charges)
                .transactionDate(req.getTransactionDate())
                .notes(req.getNotes())
                .provenance(req.getProvenance() != null ? req.getProvenance() : com.marketai.common.ledger.Provenance.manual())
                .build();
        transactionRepository.save(txn);

        // A BUY only ever increases net quantity, so this never returns null (never deletes).
        Holding saved = recomputeFromLedger(holding);
        if (req.getNotes() != null && req.getNotes().toUpperCase().contains("SWITCH")
                && redemptionService != null && saved != null) {
            redemptionService.linkSwitchIn(userId, req.getNotes(), req.getTransactionDate(),
                req.getPrice().multiply(req.getQuantity()), saved.getName(), saved.getSymbol(), txn.getId());
        }
        return saved;
    }

    /**
     * Refreshes every priceable holding and reports how many actually got a price.
     *
     * <p>External HTTP quote/NAV fetches run outside any database transaction so slow network calls
     * never pin a HikariCP connection; only the resulting price writes run inside short transactions.
     */
    public RefreshOutcome refreshAllPrices(Long userId) {
        List<Portfolio> portfolios = portfolioRepository.findByUserId(userId);
        List<Holding> allHoldings = new ArrayList<>();
        for (Portfolio portfolio : portfolios) {
            allHoldings.addAll(holdingRepository.findOpenByPortfolioId(portfolio.getId()));
        }

        int attempted = 0, updated = 0;
        java.util.Set<String> syncedSchemes = new java.util.HashSet<>();
        java.util.Map<Long, QuoteDto> fetchedQuotes = new java.util.LinkedHashMap<>();

        for (Holding h : allHoldings) {
            String sym = h.getSymbol();
            if (sym == null) continue;
            if (sym.endsWith(".MF")) {
                String schemeCode = h.getAmfiSchemeCode();
                if (schemeCode == null) continue;
                attempted++;
                if (syncedSchemes.add(schemeCode)) {
                    try {
                        if (mfNavHistoryService.syncHoldingValuations(schemeCode) > 0) updated++;
                    } catch (Exception e) {
                        log.warn("NAV refresh failed for {}: {}", sym, e.getMessage());
                    }
                }
                continue;
            }
            attempted++;
            try {
                QuoteDto quote = marketDataService.getQuote(sym);
                if (quote != null && quote.getCurrentPrice() != null
                        && quote.getCurrentPrice().signum() > 0) {
                    fetchedQuotes.put(h.getId(), quote);
                }
            } catch (Exception e) {
                log.warn("Price refresh failed for {}: {}", sym, e.getMessage());
            }
        }

        if (!fetchedQuotes.isEmpty()) {
            updated += persistRefreshedQuotes(allHoldings, fetchedQuotes);
        }
        if (attempted > 0 && updated == 0) {
            log.warn("Price refresh for user {}: none of {} symbol(s) returned a usable quote", userId, attempted);
        }
        return new RefreshOutcome(attempted, updated);
    }

    private int persistRefreshedQuotes(List<Holding> holdings, Map<Long, QuoteDto> fetchedQuotes) {
        java.util.function.Supplier<Integer> work = () -> {
            int count = 0;
            for (Holding h : holdings) {
                QuoteDto quote = fetchedQuotes.get(h.getId());
                if (quote == null) continue;
                Holding target = h.getId() != null
                    ? holdingRepository.findById(h.getId()).orElse(h)
                    : h;
                target.applyPrice(quote.getCurrentPrice(), quoteDate(quote));
                target.setUpdatedAt(LocalDateTime.now());
                holdingRepository.save(target);
                count++;
            }
            return count;
        };
        if (txTemplate == null) return work.get();
        Integer res = txTemplate.execute(status -> work.get());
        return res != null ? res : 0;
    }

    /** The day a quote is for; a quote without a timestamp is taken as today's. */
    private static LocalDate quoteDate(QuoteDto quote) {
        return quote.getLastUpdated() != null ? quote.getLastUpdated().toLocalDate() : LocalDate.now();
    }

    /** @param attempted priceable (non-MF) holdings tried; @param updated those that got a price */
    public record RefreshOutcome(int attempted, int updated) {
        public boolean completelyFailed() { return attempted > 0 && updated == 0; }
    }

    /**
     * The work list for the nightly reconciliation pass — every user whose holdings should be
     * replayed against their transaction ledger.
     *
     * <p>The per-user loop deliberately lives in {@code HoldingReconciliationScheduler} rather than
     * here. When this class looped and called {@link #rebuildHoldingsFromTransactions} on
     * {@code this}, the call never crossed the Spring proxy, so that method's
     * {@code @Transactional} had no effect and the whole sweep ran on auto-commit: a failure
     * partway through left a portfolio half-rebuilt, with an already-committed delete of a
     * fully-sold holding and nothing to roll back. Iterating from the scheduler means each user's
     * rebuild is a real transaction.
     */
    public List<Long> allUserIdsForReconciliation() {
        return userRepository.findAll().stream().map(User::getId).toList();
    }

    /**
     * Re-derives every holding's units and average cost from its ledger. Derived figures only:
     * no transaction is touched, and a holding already matching its ledger is not rewritten.
     * Holdings with no ledger rows at all are left as they are — their figures are the only
     * record there is.
     *
     * @return how many holdings changed
     */
    @Transactional
    public int rebuildHoldingsFromTransactions(Long userId) {
        int fixed = 0;
        for (Portfolio portfolio : portfolioRepository.findByUserId(userId)) {
            // Loaded once per holding and passed down, so the replay does not re-query them.
            for (Holding h : holdingRepository.findByPortfolioId(portfolio.getId())) {
                List<Transaction> txns = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
                if (txns.isEmpty()) continue;
                LedgerPosition pos = replayPosition(txns);
                if (sameFigure(h.getQuantity(), pos.quantity()) && sameFigure(h.getAverageCost(), pos.averageCost())) continue;
                recomputeFromLedger(h, txns);
                fixed++;
                log.info("Rebuilt holding {} from its ledger: qty={}, avgCost={}", h.getSymbol(), pos.quantity(), pos.averageCost());
            }
        }
        return fixed;
    }


    /**
     * The single place quantity/averageCost is ever derived — always by replaying the full
     * BUY/SELL transaction ledger for this holding, never by hand-rolling weighted-average
     * math inline (that pattern used to be duplicated across addHolding/sellHolding/merge,
     * and could silently drift from what the ledger actually implies). Returns null if the ledger nets to zero or negative quantity (fully sold), leaving the
     * holding closed at zero units with its history intact.
     */
    private Holding recomputeFromLedger(Holding h) {
        return recomputeFromLedger(h, transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()));
    }

    /** What the ledger says a position is: units held and their weighted-average cost. */
    public record LedgerPosition(BigDecimal quantity, BigDecimal averageCost) {}

    /** The replay itself, with no side effects — the data audit compares stored holdings to it. */
    public static LedgerPosition replayPosition(List<Transaction> txns) {
        BigDecimal netQty = BigDecimal.ZERO;
        BigDecimal totalCost = BigDecimal.ZERO;
        for (Transaction t : txns) {
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                // More shares, the same total cost.
                BigDecimal m = t.splitMultiplier();
                if (m != null) netQty = netQty.multiply(m);
                continue;
            }
            if (t.getType() == Transaction.TransactionType.DEMERGER) {
                // Tax-neutral demerger: parent retains costMultiplier() of its historical cost basis.
                BigDecimal cm = t.costMultiplier();
                if (cm != null && cm.signum() > 0) totalCost = totalCost.multiply(cm);
                continue;
            }
            if (t.getQuantity() == null || t.getPrice() == null) continue;
            if (t.addsUnits()) {
                // A bonus adds shares at nil cost; buys & transfers include non-STT brokerage/charges.
                BigDecimal tradeCost = t.getPrice().multiply(t.getQuantity());
                if (t.getType() != Transaction.TransactionType.BONUS
                        && t.getCharges() != null && t.getCharges().signum() > 0) {
                    tradeCost = tradeCost.add(t.getCharges());
                }
                totalCost = totalCost.add(tradeCost);
                netQty = netQty.add(t.getQuantity());
            } else {
                BigDecimal sellQty = t.getQuantity().min(netQty);
                if (netQty.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal avgCostAtSale = totalCost.divide(netQty, 4, RoundingMode.HALF_UP);
                    totalCost = totalCost.subtract(avgCostAtSale.multiply(sellQty));
                }
                netQty = netQty.subtract(sellQty);
                if (netQty.compareTo(BigDecimal.ZERO) < 0) netQty = BigDecimal.ZERO;
                if (totalCost.compareTo(BigDecimal.ZERO) < 0) totalCost = BigDecimal.ZERO;
            }
        }
        if (netQty.compareTo(BigDecimal.ZERO) <= 0) return new LedgerPosition(BigDecimal.ZERO, BigDecimal.ZERO);
        return new LedgerPosition(netQty, totalCost.divide(netQty, 4, RoundingMode.HALF_UP));
    }

    /** Same replay against transactions the caller already holds, to avoid re-querying them. */
    private Holding recomputeFromLedger(Holding h, List<Transaction> txns) {
        if (investmentLotService != null && h.getId() != null) {
            investmentLotService.syncFromHoldingLedger(h, txns);
        }
        LedgerPosition pos = replayPosition(txns);
        if (pos.quantity().signum() <= 0) {
            // Fully sold: the position is closed, not erased. Deleting the holding used to
            // cascade to its whole BUY/SELL history, taking the realized-gain and tax record
            // with it. A closed holding stays at zero units and is left out of open-position
            // reads (HoldingRepository.findOpenByPortfolioId); a later buy reopens it.
            h.setQuantity(BigDecimal.ZERO);
            h.setAverageCost(BigDecimal.ZERO);
            h.setUpdatedAt(LocalDateTime.now());
            holdingRepository.save(h);
            return null;
        }
        h.setQuantity(pos.quantity());
        h.setAverageCost(pos.averageCost());
        h.setUpdatedAt(LocalDateTime.now());
        return holdingRepository.save(h);
    }

    /**
     * The first sale, in date order, that sells more units than were held at that point, or null.
     * A stable sort keeps same-day rows in ledger order, so a same-day buy recorded first covers
     * the sale.
     */
    static String firstOversell(List<Transaction> txns) {
        BigDecimal held = BigDecimal.ZERO;
        for (Transaction t : txns) {
            if (t.getType() == Transaction.TransactionType.DEMERGER) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null) held = held.multiply(m);
                continue;
            }
            if (t.getQuantity() == null) continue;
            if (t.addsUnits()) {
                held = held.add(t.getQuantity());
            } else if (t.getType() == Transaction.TransactionType.SELL
                    || t.getType() == Transaction.TransactionType.TRANSFER_OUT) {
                if (t.getQuantity().subtract(held).compareTo(new BigDecimal("0.0001")) > 0) {
                    return "on " + t.getTransactionDate() + " only " + held.stripTrailingZeros().toPlainString()
                        + " units were held, but " + t.getQuantity().stripTrailingZeros().toPlainString() + " would be sold.";
                }
                held = held.subtract(t.getQuantity());
            }
        }
        return null;
    }

    public static boolean sameFigure(BigDecimal a, BigDecimal b) {
        BigDecimal x = a == null ? BigDecimal.ZERO : a;
        BigDecimal y = b == null ? BigDecimal.ZERO : b;
        return x.subtract(y).abs().compareTo(new BigDecimal("0.0001")) <= 0;
    }

    @Transactional(readOnly = true)
    public PortfolioSummaryDto getPortfolioSummary(Long portfolioId, Long userId) {
        Portfolio portfolio = portfolioRepository.findByIdAndUserId(portfolioId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));

        List<Holding> holdings = holdingRepository.findOpenByPortfolioId(portfolioId);
        return summarise(userId, portfolioId, portfolio.getName(), holdings);
    }

    /**
     * One summary over every portfolio the user owns. A user can hold several portfolio rows
     * (each import path used to resolve "the portfolio" on its own), and the screens used to
     * fetch each summary and add them up in the browser — a second, client-side calculation of
     * the same totals. This does the aggregation once, here, with the same arithmetic.
     */
    @Transactional(readOnly = true)
    public PortfolioSummaryDto getCombinedSummary(Long userId) {
        List<Portfolio> portfolios = portfolioRepository.findByUserIdOrderByIdAsc(userId);
        List<Holding> holdings = new ArrayList<>();
        for (Portfolio p : portfolios) holdings.addAll(holdingRepository.findOpenByPortfolioId(p.getId()));
        Portfolio first = portfolios.isEmpty() ? null : portfolios.get(0);
        return summarise(userId, first != null ? first.getId() : null, first != null ? first.getName() : null, holdings);
    }

    private PortfolioSummaryDto summarise(Long userId, Long portfolioId, String portfolioName, List<Holding> holdings) {
        // Fetch live prices. Mutual funds have no Yahoo feed (always 404) and carry a
        // manually-set NAV, so skip them. Never overwrite a good price with a failed/zero quote.
        Map<String, QuoteDto> quotesBySymbol = new java.util.HashMap<>();
        for (Holding h : holdings) {
            String sym = h.getSymbol();
            if (sym == null || sym.endsWith(".MF")) continue;   // MF NAV is stored, not live
            // If we already have a price (e.g. imported from a broker sheet), skip the slow
            // live fetch — 60+ blocking Yahoo calls per load made the summary time out, which
            // left equity showing as ₹0 in the Risk Matrix / net worth. Use "Refresh" to re-fetch.
            if (h.getCurrentPrice() != null && h.getCurrentPrice().signum() > 0) continue;
            try {
                QuoteDto quote = marketDataService.getQuote(sym);
                if (quote != null && quote.getCurrentPrice() != null
                        && quote.getCurrentPrice().signum() > 0) {
                    h.applyPrice(quote.getCurrentPrice(), quoteDate(quote));
                    quotesBySymbol.put(sym.toUpperCase(), quote);
                }
            } catch (Exception e) {
                log.debug("No live price for {} — keeping stored price", sym);
            }
        }

        BigDecimal totalInvested = holdings.stream()
                .map(Holding::getInvestedValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal currentValue = holdings.stream()
                .map(Holding::getCurrentValue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        BigDecimal totalPnl = currentValue.subtract(totalInvested);
        BigDecimal totalPnlPct = totalInvested.compareTo(BigDecimal.ZERO) != 0
                ? totalPnl.divide(totalInvested, 4, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(100))
                : BigDecimal.ZERO;

        // One query for every holding's transactions, grouped in memory, instead of one query per
        // holding inside the mapping below.
        Map<Long, List<Transaction>> txnsByHolding = holdings.isEmpty()
                ? Map.of()
                : transactionRepository
                    .findByHoldingIdInOrderByTransactionDateAscIdAsc(holdings.stream().map(Holding::getId).toList())
                    .stream()
                    .collect(Collectors.groupingBy(t -> t.getHolding().getId()));

        Map<Long, BigDecimal> divByHolding = new java.util.HashMap<>();
        Map<String, BigDecimal> divBySymbol = new java.util.HashMap<>();
        if (incomeRepository != null && userId != null && !holdings.isEmpty()) {
            for (Object[] row : incomeRepository.sumDividendsByHoldingIdForUser(userId)) {
                if (row[0] instanceof Number n && row[1] instanceof BigDecimal b) {
                    divByHolding.merge(n.longValue(), b, BigDecimal::add);
                }
            }
            for (Object[] row : incomeRepository.sumUnlinkedDividendsBySymbolForUser(userId)) {
                if (row[0] != null && row[1] instanceof BigDecimal b) {
                    divBySymbol.merge(row[0].toString().toUpperCase(), b, BigDecimal::add);
                }
            }
        }

        List<PortfolioSummaryDto.HoldingDto> holdingDtos = holdings.stream()
                .map(h -> {
                    BigDecimal weight = currentValue.compareTo(BigDecimal.ZERO) != 0
                            ? h.getCurrentValue().divide(currentValue, 4, RoundingMode.HALF_UP)
                                    .multiply(BigDecimal.valueOf(100))
                            : BigDecimal.ZERO;
                    BigDecimal div = divByHolding.getOrDefault(h.getId(), BigDecimal.ZERO);
                    if (div.signum() == 0 && h.getSymbol() != null) {
                        div = divBySymbol.getOrDefault(h.getSymbol().toUpperCase(), BigDecimal.ZERO);
                    }
                    XirrCalculator.ReturnFigure ret = XirrCalculator.holdingReturn(
                            h, txnsByHolding.getOrDefault(h.getId(), List.of()), LocalDate.now());
                    return PortfolioSummaryDto.HoldingDto.builder()
                            .id(h.getId())
                            .portfolioId(h.getPortfolio() != null ? h.getPortfolio().getId() : portfolioId)
                            .symbol(h.getSymbol())
                            .name(h.getName())
                            .quantity(h.getQuantity())
                            .averageCost(h.getAverageCost())
                            .currentPrice(h.getCurrentPrice())
                            .investedValue(h.getInvestedValue())
                            .currentValue(h.getCurrentValue())
                            .pnl(h.getPnl())
                            .pnlPercent(h.getPnlPercent())
                            .weightPercent(weight)
                            .broker(h.getBroker())
                            .folio(h.getFolio())
                            .isin(h.getIsin())
                            .amfiSchemeCode(h.getAmfiSchemeCode())
                            .dpId(h.getDpId())
                            .clientId(h.getClientId())
                            .buyDate(h.getBuyDate())
                            .xirr(XirrCalculator.BASIS_XIRR.equals(ret.basis()) ? ret.valuePercent() : null)
                            .returnBasis(ret.basis())
                            .returnPercent(ret.valuePercent())
                            .returnNote(ret.note())
                            .dividendsReceived(div.signum() > 0 ? div : null)
                            .priceAsOf(h.getPriceAsOf())
                            .valuationBasis(h.getValuationBasis().name())
                            .build();
                })
                .collect(Collectors.toList());

        // Group by display name (not raw symbol) so the chart shows "ICICI Bank" / "Mirae
        // Asset Large Cap Fund" instead of mangled internal symbols like "ICICIBANK.NS" or
        // an auto-generated MF symbol. Also aggregates any holdings that legitimately share
        // a display name (e.g. re-imported under a slightly different symbol) into one slice.
        java.util.Map<String, BigDecimal> valueByLabel = new java.util.LinkedHashMap<>();
        for (PortfolioSummaryDto.HoldingDto h : holdingDtos) {
            String label = displayLabel(h.getName(), h.getSymbol());
            valueByLabel.merge(label, h.getCurrentValue(), BigDecimal::add);
        }
        List<PortfolioSummaryDto.AllocationDto> allocation = valueByLabel.entrySet().stream()
                .map(e -> PortfolioSummaryDto.AllocationDto.builder()
                        .label(e.getKey())
                        .value(e.getValue())
                        .percent(currentValue.compareTo(BigDecimal.ZERO) != 0
                                ? e.getValue().divide(currentValue, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100))
                                : BigDecimal.ZERO)
                        .build())
                .sorted(Comparator.comparing(PortfolioSummaryDto.AllocationDto::getValue).reversed())
                .collect(Collectors.toList());

        // Single batched PriceHistory query across all equity symbols + ^NSEI for risk metrics & day change.
        Map<String, List<com.marketai.market.entity.PriceHistory>> dailyBarsBySymbol = new java.util.HashMap<>();
        List<com.marketai.market.entity.PriceHistory> niftyBars = List.of();
        if (priceHistoryRepository != null && !holdings.isEmpty()) {
            java.util.Set<String> querySymbols = new java.util.LinkedHashSet<>();
            for (Holding h : holdings) {
                String sym = h.getSymbol();
                if (sym == null || sym.toUpperCase().endsWith(".MF")) continue;
                String upper = sym.toUpperCase();
                querySymbols.add(upper);
                if (upper.endsWith(".NS")) querySymbols.add(upper.substring(0, upper.length() - 3));
                else if (!upper.contains(".")) querySymbols.add(upper + ".NS");
            }
            if (!querySymbols.isEmpty()) {
                querySymbols.add("^NSEI");
                LocalDate today = LocalDate.now();
                List<com.marketai.market.entity.PriceHistory> allBars = priceHistoryRepository
                    .findDailyBySymbolsAndDateBetween(querySymbols, today.minusYears(1), today);
                Map<String, java.util.TreeMap<LocalDate, com.marketai.market.entity.PriceHistory>> grouped = new java.util.HashMap<>();
                for (var bar : allBars) {
                    if (bar == null || bar.getSymbol() == null || bar.getDate() == null) continue;
                    grouped.computeIfAbsent(bar.getSymbol().toUpperCase(), k -> new java.util.TreeMap<>())
                        .put(bar.getDate(), bar);
                }
                for (var entry : grouped.entrySet()) {
                    if ("^NSEI".equals(entry.getKey())) {
                        niftyBars = new ArrayList<>(entry.getValue().values());
                    } else {
                        dailyBarsBySymbol.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
                    }
                }
            }
        }

        if (mfNavHistoryService != null) {
            LocalDate today = LocalDate.now();
            for (Holding h : holdings) {
                if (h.getAmfiSchemeCode() == null || h.getSymbol() == null) continue;
                String key = h.getSymbol().toUpperCase();
                if (dailyBarsBySymbol.containsKey(key)) continue;
                List<com.marketai.market.entity.PriceHistory> navBars = new ArrayList<>();
                for (var n : mfNavHistoryService.storedSeries(h.getAmfiSchemeCode(), today.minusYears(1), today)) {
                    if (n.getNav() == null || n.getDate() == null) continue;
                    navBars.add(com.marketai.market.entity.PriceHistory.builder()
                        .symbol(key).date(n.getDate()).close(n.getNav()).build());
                }
                if (!navBars.isEmpty()) dailyBarsBySymbol.put(key, navBars);
            }
        }

        com.marketai.portfolio.util.PortfolioRiskCalculator.Metrics risk =
            com.marketai.portfolio.util.PortfolioRiskCalculator.compute(
                holdings, txnsByHolding, quotesBySymbol, dailyBarsBySymbol, niftyBars, totalInvested, currentValue);

        BigDecimal pendingRedemptionProceeds = BigDecimal.ZERO;
        int pendingRedemptionsCount = 0;
        if (mfRedemptionRepository != null && userId != null) {
            List<com.marketai.redemption.entity.MfRedemption> pending = readPendingRedemptionsIsolated(userId);
            pendingRedemptionsCount = pending.size();
            for (var r : pending) {
                pendingRedemptionProceeds = pendingRedemptionProceeds.add(r.getPendingReceivableAmount());
            }
        }

        return PortfolioSummaryDto.builder()
                .portfolioId(portfolioId)
                .name(portfolioName)
                .totalInvested(totalInvested)
                .currentValue(currentValue)
                .totalPnl(totalPnl)
                .totalPnlPercent(totalPnlPct)
                .dayChange(risk.dayChange())
                .dayChangePercent(risk.dayChangePercent())
                .beta(risk.beta())
                .sharpeRatio(risk.sharpeRatio())
                .volatility(risk.volatility())
                .maxDrawdown(risk.maxDrawdown())
                .xirr(risk.xirr())
                .returnBasis(risk.portfolioReturn() == null ? null : risk.portfolioReturn().basis())
                .returnPercent(risk.portfolioReturn() == null ? null : risk.portfolioReturn().valuePercent())
                .returnNote(risk.portfolioReturn() == null ? null : risk.portfolioReturn().note())
                .riskCoverage(risk.riskCoverage())
                .cagr(risk.cagr())
                .stocksInvested(sumWhere(holdings, false, Holding::getInvestedValue))
                .stocksCurrentValue(sumWhere(holdings, false, Holding::getCurrentValue))
                .mfInvested(sumWhere(holdings, true, Holding::getInvestedValue))
                .mfCurrentValue(sumWhere(holdings, true, Holding::getCurrentValue))
                .redemptionProceedsPending(pendingRedemptionProceeds.setScale(2, RoundingMode.HALF_UP))
                .pendingRedemptionsCount(pendingRedemptionsCount)
                .holdingsAtCost((int) holdings.stream().filter(h -> h.getValuationBasis() == Holding.ValuationBasis.COST).count())
                .valueAtCost(valueWithBasis(holdings, Holding.ValuationBasis.COST))
                .holdingsStale((int) holdings.stream().filter(h -> h.getValuationBasis() == Holding.ValuationBasis.STALE).count())
                .valueStale(valueWithBasis(holdings, Holding.ValuationBasis.STALE))
                .holdings(holdingDtos)
                .allocation(allocation)
                .lastUpdated(LocalDateTime.now())
                .build();
    }

    private static BigDecimal sumWhere(List<Holding> holdings, boolean mf,
                                       java.util.function.Function<Holding, BigDecimal> value) {
        return holdings.stream()
                .filter(h -> (h.getSymbol() != null && h.getSymbol().toUpperCase().endsWith(".MF")) == mf)
                .map(value).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal valueWithBasis(List<Holding> holdings, Holding.ValuationBasis basis) {
        return holdings.stream().filter(h -> h.getValuationBasis() == basis)
                .map(Holding::getCurrentValue).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Clean, chart-friendly label: the holding's display name, or a de-suffixed symbol as a last resort. */
    private static String displayLabel(String name, String symbol) {
        if (name != null && !name.trim().isEmpty()) return name.trim();
        if (symbol == null) return "Unknown";
        return symbol.replace(".NS", "").replace(".BO", "").replace(".MF", "");
    }

    /**
     * Read-only audit over every holding a user owns, surfacing the exact corruption patterns
     * that caused the Aug-2026 net-worth incident so they can be caught (and removed via the
     * UI) before they distort the dashboard again — instead of requiring another manual DB dive.
     */
    @Transactional(readOnly = true)
    public com.marketai.portfolio.dto.IntegrityReportDto checkIntegrity(Long userId) {
        List<Holding> all = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findByUserId(userId)) {
            all.addAll(holdingRepository.findOpenByPortfolioId(p.getId()));
        }

        List<com.marketai.portfolio.dto.IntegrityReportDto.Issue> issues = new ArrayList<>();

        // 1. Header/boilerplate text mistaken for a fund name (e.g. "Name Cost of Investment").
        for (Holding h : all) {
            if (com.marketai.common.util.FinancialDataValidator.looksLikeUnverifiableFundName(h.getName())) {
                issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                    .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                    .type("UNVERIFIABLE_NAME")
                    .description("Name looks like mis-parsed statement header text, not a real fund/stock name")
                    .currentValue(h.getCurrentValue())
                    .build());
            }
        }

        // 2. Same folio number appearing under more than one symbol — the same real-world
        // fund got fragmented (or double-imported) into separate holdings.
        java.util.Map<String, List<Holding>> byFolio = new java.util.LinkedHashMap<>();
        for (Holding h : all) {
            if (h.getFolio() != null && !h.getFolio().trim().isEmpty()) {
                byFolio.computeIfAbsent(h.getFolio().trim(), k -> new ArrayList<>()).add(h);
            }
        }
        for (java.util.Map.Entry<String, List<Holding>> e : byFolio.entrySet()) {
            List<Holding> group = e.getValue();
            // A folio legitimately holds several schemes (e.g. Growth and IDCW of one fund, or
            // different funds of one AMC), so only flag a folio when two holdings share a
            // scheme identity: the same ISIN, or no ISIN to tell them apart.
            long distinctSymbols = group.stream().map(Holding::getSymbol).distinct().count();
            long distinctSchemes = group.stream()
                .map(h -> h.getIsin() != null && !h.getIsin().isBlank() ? h.getIsin().trim() : "sym:" + h.getSymbol())
                .distinct().count();
            if (distinctSymbols > 1 && distinctSchemes < group.size()) {
                for (Holding h : group) {
                    issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                        .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                        .type("DUPLICATE_FOLIO")
                        .description("Folio " + e.getKey() + " is split across " + distinctSymbols + " different holdings — likely the same fund imported more than once")
                        .currentValue(h.getCurrentValue())
                        .build());
                }
            }
        }

        // 3. Same display name under more than one symbol (folio absent, or symbol drifted
        // between import runs due to unstable auto-generated symbol text).
        java.util.Map<String, List<Holding>> byName = new java.util.LinkedHashMap<>();
        for (Holding h : all) {
            String key = displayLabel(h.getName(), h.getSymbol()).toLowerCase();
            byName.computeIfAbsent(key, k -> new ArrayList<>()).add(h);
        }
        for (java.util.Map.Entry<String, List<Holding>> e : byName.entrySet()) {
            List<Holding> group = e.getValue();
            long distinctSymbols = group.stream().map(Holding::getSymbol).distinct().count();
            if (distinctSymbols > 1) {
                for (Holding h : group) {
                    boolean alreadyFlagged = issues.stream().anyMatch(i -> i.getHoldingId().equals(h.getId()) && "DUPLICATE_FOLIO".equals(i.getType()));
                    if (alreadyFlagged) continue;
                    issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                        .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                        .type("DUPLICATE_DISPLAY_NAME")
                        .description("\"" + h.getName() + "\" appears under " + distinctSymbols + " different symbols — possible duplicate import")
                        .currentValue(h.getCurrentValue())
                        .build());
                }
            }
        }

        // 4. The exact same symbol held under more than one portfolio. The (portfolio_id,
        // symbol) unique constraint only prevents a duplicate WITHIN one portfolio — it does
        // nothing when a user has accumulated several portfolio rows (see the Aug-2026
        // fragmentation bug), so the identical stock can silently exist twice, each counted
        // in full. This is the one duplicate type safe to auto-merge (mergeDuplicateSymbols
        // below): it's a literal string match, not a heuristic, so there is no risk of
        // combining two genuinely different positions.
        java.util.Map<String, List<Holding>> bySymbol = new java.util.LinkedHashMap<>();
        for (Holding h : all) {
            if (h.getSymbol() == null) continue;
            bySymbol.computeIfAbsent(h.getSymbol().toUpperCase(), k -> new ArrayList<>()).add(h);
        }
        for (java.util.Map.Entry<String, List<Holding>> e : bySymbol.entrySet()) {
          // Only holdings at the same broker are one position counted twice; the same stock at
          // two brokers is two positions.
          for (List<Holding> group : splitByBroker(e.getValue())) {
            if (group.size() <= 1) continue;
            for (Holding h : group) {
                issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                    .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                    .type("DUPLICATE_SYMBOL")
                    .description(e.getKey() + " is held across " + group.size() + " separate holding rows (likely different portfolios) — the same position is being counted more than once. Safe to auto-merge.")
                    .currentValue(h.getCurrentValue())
                    .build());
            }
          }
        }

        // 4b. The same ISIN under different symbols. An ISIN names one security (and, for a
        // fund, one plan and option), so two symbols sharing one are the same position imported
        // under two names — typically a fund whose name was spelled differently by two
        // statements. Merged by mergeDuplicateSymbols along with the exact-symbol case.
        for (List<Holding> group : identityGroups(all)) {
            long symbols = group.stream().map(h -> h.getSymbol().toUpperCase()).distinct().count();
            if (symbols <= 1) continue;
            for (Holding h : group) {
                issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                    .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                    .type("DUPLICATE_ISIN")
                    .description("ISIN " + h.getIsin() + " is held under " + symbols + " different names — the same security counted more than once. Safe to auto-merge.")
                    .currentValue(h.getCurrentValue())
                    .build());
            }
        }

        // 5. A wrong/truncated ticker that never received a live quote (Yahoo doesn't
        // recognise it — a strong, objective signal, unlike guessing from spelling alone).
        // Two sub-cases, resolved the same way the AI email extractor now validates NEW
        // imports (see AiEmailExtractor.resolveSymbol): search the stock master for the
        // held symbol/name.
        //   - Resolves to exactly one stock the user ALREADY holds under a different symbol
        //     -> MISMATCHED_TICKER, safe to auto-fix (fixMismatchedTickers): this is the same
        //     real position recorded under two different ticker spellings (ATHER.NS vs the
        //     real ATHERENERG.NS), not a guess — it's confirmed by the user's own other holding.
        //   - Resolves to nothing at all -> UNVERIFIABLE_SYMBOL, flagged for manual removal
        //     only (never auto-deleted — e.g. an ISIN fragment like "INE02" mistaken for a
        //     ticker has no safe automatic fix, just a clear "this isn't a real stock" flag).
        java.util.Set<String> heldSymbolsUpper = new java.util.HashSet<>();
        for (Holding h : all) if (h.getSymbol() != null) heldSymbolsUpper.add(h.getSymbol().toUpperCase());

        for (Holding h : all) {
            if (h.getSymbol() == null || h.getSymbol().toUpperCase().endsWith(".MF")) continue;
            if (h.getCurrentPrice() != null && h.getCurrentPrice().compareTo(BigDecimal.ZERO) > 0) continue; // has a real live quote — not suspect

            String stripped = h.getSymbol().toUpperCase().replace(".NS", "").replace(".BO", "");
            String resolvedSymbol = resolveAgainstOwnHoldings(stripped, h, all, heldSymbolsUpper);

            // Only fall back to the live stock-search API (local seed list + Yahoo) when the
            // fully-local check above found nothing — that network call can be rate-limited
            // or simply unavailable, and this whole detection must still work when it is.
            List<com.marketai.market.entity.Stock> hits = java.util.Collections.emptyList();
            if (resolvedSymbol == null) {
                try { hits = marketDataService.searchStocks(stripped); } catch (Exception e) { hits = java.util.Collections.emptyList(); }
                for (com.marketai.market.entity.Stock s : hits) {
                    if (s.getSymbol() != null && heldSymbolsUpper.contains(s.getSymbol().toUpperCase())
                            && !s.getSymbol().equalsIgnoreCase(h.getSymbol())) {
                        resolvedSymbol = s.getSymbol();
                        break;
                    }
                }
            }

            if (resolvedSymbol != null) {
                issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                    .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                    .type("MISMATCHED_TICKER")
                    .description(h.getSymbol() + " never resolved to a live quote and appears to be the same position you already hold as " + resolvedSymbol + " — safe to auto-fix.")
                    .currentValue(h.getCurrentValue())
                    .resolvedSymbol(resolvedSymbol)
                    .build());
            } else if (hits.isEmpty()) {
                issues.add(com.marketai.portfolio.dto.IntegrityReportDto.Issue.builder()
                    .holdingId(h.getId()).symbol(h.getSymbol()).name(h.getName())
                    .type("UNVERIFIABLE_SYMBOL")
                    .description(h.getSymbol() + " does not match any known stock and has never received a live price — likely a parsing error (e.g. a fragment of an ISIN or client code), not a real ticker. Review and remove if incorrect.")
                    .currentValue(h.getCurrentValue())
                    .build());
            }
        }

        return com.marketai.portfolio.dto.IntegrityReportDto.builder()
            .totalHoldings(all.size())
            .issueCount(issues.size())
            .issues(issues)
            .build();
    }

    /**
     * Local-only resolution: does this wrong/truncated symbol look like a prefix of a
     * DIFFERENT symbol or name the same user already holds? Deliberately makes no network
     * call — the AI-extractor's live-search resolution can be rate-limited or unavailable,
     * and this exact bug (ATHER.NS vs the real ATHERENERG.NS, ADANI.NS vs ADANIENT.NS, etc.)
     * is fully determinable from the user's own portfolio data alone. Requires:
     *   - the fragment to be at least 4 characters (rules out coincidental short prefixes)
     *   - exactly ONE other held symbol/name to match, so an ambiguous fragment (could be
     *     either of two different real holdings) is left unresolved rather than guessed
     */
    private String resolveAgainstOwnHoldings(String strippedSymbol, Holding self, List<Holding> all, java.util.Set<String> heldSymbolsUpper) {
        if (strippedSymbol.length() < 4) return null;
        String candidates = null;
        int matchCount = 0;
        for (Holding other : all) {
            if (other.getId().equals(self.getId()) || other.getSymbol() == null) continue;
            if (other.getSymbol().toUpperCase().endsWith(".MF")) continue;
            String otherStripped = other.getSymbol().toUpperCase().replace(".NS", "").replace(".BO", "");
            if (otherStripped.equalsIgnoreCase(strippedSymbol)) continue; // same symbol — that's DUPLICATE_SYMBOL's job, not this
            String otherName = other.getName() != null ? other.getName().toUpperCase().replaceAll("[^A-Z0-9]", "") : "";
            boolean matches = otherStripped.startsWith(strippedSymbol) || otherName.startsWith(strippedSymbol);
            if (matches) {
                if (candidates != null && !candidates.equals(other.getSymbol())) return null; // ambiguous — more than one distinct candidate
                candidates = other.getSymbol();
                matchCount++;
            }
        }
        return matchCount > 0 ? candidates : null;
    }

    /**
     * Auto-fixes every MISMATCHED_TICKER case found by checkIntegrity: renames the wrong
     * ticker to match the confirmed-correct one already held, then merges the two rows. Only
     * acts on the high-confidence bucket (resolves to a symbol the user already holds) — never
     * touches UNVERIFIABLE_SYMBOL, which has no safe automatic fix and stays a manual removal.
     */
    @Transactional
    public com.marketai.portfolio.dto.MergeSummaryDto fixMismatchedTickers(Long userId) {
        com.marketai.portfolio.dto.IntegrityReportDto report = checkIntegrity(userId);
        List<com.marketai.portfolio.dto.MergeSummaryDto.MergedGroup> fixed = new ArrayList<>();
        int totalFixed = 0;

        for (com.marketai.portfolio.dto.IntegrityReportDto.Issue issue : report.getIssues()) {
            if (!"MISMATCHED_TICKER".equals(issue.getType()) || issue.getResolvedSymbol() == null) continue;
            Holding wrong = holdingRepository.findById(issue.getHoldingId())
                .filter(h -> h.getPortfolio().getUser().getId().equals(userId)).orElse(null);
            if (wrong == null) continue;

            // The confirmed-correct holding checkIntegrity resolved this against — may be in
            // a different portfolio than `wrong`.
            Holding correct = null;
            for (Portfolio p : portfolioRepository.findByUserId(userId)) {
                correct = holdingRepository.findByPortfolioIdAndSymbol(p.getId(), issue.getResolvedSymbol().toUpperCase()).orElse(null);
                if (correct != null) break;
            }
            if (correct == null) continue;

            String wrongSymbol = wrong.getSymbol();
            Holding merged = mergeHoldingsCore(correct, wrong, userId);
            fixed.add(com.marketai.portfolio.dto.MergeSummaryDto.MergedGroup.builder()
                .symbol(correct.getSymbol() + " (was " + wrongSymbol + ")")
                .keptHoldingId(merged.getId())
                .removedHoldingIds(java.util.Collections.singletonList(String.valueOf(wrong.getId())))
                .build());
            totalFixed++;
        }

        log.info("fixMismatchedTickers: user {} — {} mismatched ticker(s) resolved and merged", userId, totalFixed);
        return com.marketai.portfolio.dto.MergeSummaryDto.builder()
            .groupsMerged(fixed.size()).holdingsMerged(totalFixed).groups(fixed).build();
    }

    /**
     * Merges two holdings of the SAME symbol (across portfolios, or leftover from before the
     * unique constraint applied) into one: quantities add, average cost is recomputed as a
     * weighted average of both, every transaction from the removed holding is re-parented onto
     * the kept one (so nothing in the audit trail is lost), and the emptied holding is deleted.
     * Refuses outright if the two symbols differ — this must never be used to combine two
     * genuinely different positions.
     */
    @Transactional
    public Holding mergeHoldings(Long userId, Long keepHoldingId, Long removeHoldingId) {
        Holding keep = holdingRepository.findById(keepHoldingId)
            .filter(h -> h.getPortfolio().getUser().getId().equals(userId))
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", keepHoldingId));
        Holding remove = holdingRepository.findById(removeHoldingId)
            .filter(h -> h.getPortfolio().getUser().getId().equals(userId))
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", removeHoldingId));

        if (!keep.getSymbol().equalsIgnoreCase(remove.getSymbol())) {
            throw new IllegalArgumentException("Refusing to merge holdings with different symbols: "
                + keep.getSymbol() + " vs " + remove.getSymbol());
        }
        return mergeHoldingsCore(keep, remove, userId);
    }

    /**
     * Core merge, symbol-agnostic — used both by {@link #mergeHoldings} (which enforces the
     * same-symbol guard first) and by mismatched-ticker resolution, where `remove` legitimately
     * holds a different (wrong) symbol than `keep` and is deleted outright rather than ever
     * renamed to `keep`'s symbol — renaming it first would collide with the
     * (portfolio_id, symbol) unique constraint whenever both rows live in the same portfolio.
     */
    private Holding mergeHoldingsCore(Holding keep, Holding remove, Long userId) {
        Long keepHoldingId = keep.getId();
        Long removeHoldingId = remove.getId();
        String removeSymbol = remove.getSymbol();

        if (keep.getBroker() == null && remove.getBroker() != null) keep.setBroker(remove.getBroker());
        if (keep.getFolio() == null && remove.getFolio() != null) keep.setFolio(remove.getFolio());
        if (keep.getIsin() == null && remove.getIsin() != null) keep.setIsin(remove.getIsin());
        if (keep.getAmfiSchemeCode() == null && remove.getAmfiSchemeCode() != null) keep.setAmfiSchemeCode(remove.getAmfiSchemeCode());
        if (remove.getBuyDate() != null && (keep.getBuyDate() == null || remove.getBuyDate().isBefore(keep.getBuyDate()))) {
            keep.setBuyDate(remove.getBuyDate());
        }
        keep.setUpdatedAt(LocalDateTime.now());
        keep = holdingRepository.save(keep);

        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(remove.getId())) {
            t.setHolding(keep);
            transactionRepository.save(t);
        }

        holdingRepository.delete(remove);
        // Both holdings held a positive quantity, so their combined ledger can never net to
        // zero or negative — this never returns null.
        keep = recomputeFromLedger(keep);
        log.info("Merged duplicate holding {} ({}) into {} for user {} — new qty={}, avgCost={}",
            removeHoldingId, removeSymbol, keepHoldingId, userId, keep.getQuantity(), keep.getAverageCost());
        return keep;
    }

    /**
     * Finds every symbol held across more than one portfolio for this user and merges each
     * group down to one holding via {@link #mergeHoldings}. Within a group, the holding with
     * the most transaction history (a tie-break proxy for "the original, most-established
     * record") is kept; ties broken by lowest id. Only ever combines exact symbol matches or
     * rows carrying the same ISIN — never touches the heuristic-based issues (UNVERIFIABLE_NAME/DUPLICATE_FOLIO/
     * DUPLICATE_DISPLAY_NAME), which still require a user's own informed removal via the UI.
     */
    @Transactional
    public com.marketai.portfolio.dto.MergeSummaryDto mergeDuplicateSymbols(Long userId) {
        List<Holding> all = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findByUserId(userId)) {
            all.addAll(holdingRepository.findByPortfolioId(p.getId()));
        }

        List<com.marketai.portfolio.dto.MergeSummaryDto.MergedGroup> merged = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        int totalMerged = 0;

        // Same symbol, or same ISIN under a different symbol — one security either way.
        for (List<Holding> group : identityGroups(all)) {
            if (group.size() <= 1) continue;
            // Two rows for one security are often the same purchases imported twice (a CAS and
            // the confirmation emails). Pooling their ledgers would then double the units, so a
            // group whose rows share an identical trade is reported, not merged.
            if (sharesATrade(group)) {
                skipped.add(group.get(0).getSymbol() + ": the rows contain the same trade twice — remove the duplicate trade, then merge");
                continue;
            }

            Holding keep = group.stream()
                .max(Comparator.comparingInt((Holding h) -> transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()).size())
                    .thenComparing(Comparator.comparing(Holding::getId).reversed()))
                .orElse(group.get(0));

            List<String> mergedIds = new ArrayList<>();
            for (Holding h : group) {
                if (h.getId().equals(keep.getId())) continue;
                mergeHoldings(userId, keep.getId(), h.getId());
                mergedIds.add(String.valueOf(h.getId()));
                totalMerged++;
            }
            merged.add(com.marketai.portfolio.dto.MergeSummaryDto.MergedGroup.builder()
                .symbol(keep.getSymbol().toUpperCase()).keptHoldingId(keep.getId()).removedHoldingIds(mergedIds)
                .build());
        }

        log.info("mergeDuplicateSymbols: user {} — {} duplicate holding(s) merged across {} symbol group(s)",
            userId, totalMerged, merged.size());

        return com.marketai.portfolio.dto.MergeSummaryDto.builder()
            .groupsMerged(merged.size())
            .holdingsMerged(totalMerged)
            .skipped(skipped)
            .groups(merged)
            .build();
    }

    private boolean sharesATrade(List<Holding> group) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Holding h : group) {
            java.util.Set<String> own = new java.util.HashSet<>();
            for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())) {
                String key = t.getType() + "|" + t.getTransactionDate() + "|"
                    + (t.getQuantity() == null ? "" : t.getQuantity().stripTrailingZeros().toPlainString()) + "|"
                    + (t.getPrice() == null ? "" : t.getPrice().stripTrailingZeros().toPlainString());
                own.add(key);
            }
            for (String k : own) if (!seen.add(k)) return true;
        }
        return false;
    }

    /** A symbol without its ".NS" suffix, upper-cased; ".BO" and fund symbols are left as they are. */
    static String nseBase(String symbol) {
        String s = symbol.trim().toUpperCase();
        return s.endsWith(".NS") ? s.substring(0, s.length() - 3) : s;
    }

    /**
     * The symbol a trade in {@code base} should be booked under in this portfolio: the one
     * already held, with or without ".NS", so an imported trade joins the hand-entered holding
     * instead of opening a second row for the same stock. A holding at another broker is never
     * joined — the same stock at two brokers is two positions — so the trade is refused instead.
     */
    public String portfolioSymbol(Long portfolioId, String base, String suffix, String broker) {
        String b = base.trim().toUpperCase();
        // Strip a different exchange suffix first so "X.BO" with ".NS" is "X.NS", not "X.BO.NS".
        if (b.endsWith(".NS") && ".BO".equals(suffix)) b = b.substring(0, b.length() - 3);
        else if (b.endsWith(".BO") && ".NS".equals(suffix)) b = b.substring(0, b.length() - 3);
        String withSuffix = b.endsWith(suffix) ? b : b + suffix;
        String bare = nseBase(withSuffix);
        List<String> candidates = ".NS".equals(suffix) ? List.of(withSuffix, bare) : List.of(withSuffix);
        for (String c : candidates) {
            Optional<Holding> h = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, c);
            if (h.isEmpty()) continue;
            if (broker == null || brokerKey(h.get()).isEmpty() || sameBroker(h.get().getBroker(), broker)) return c;
            throw new IllegalStateException(c + " in this portfolio is held at " + h.get().getBroker()
                + ", not " + broker + " — the same stock at two brokers is two positions.");
        }
        return withSuffix;
    }

    /**
     * Whether two broker names are one brokerage: "Kotak" and "Kotak Securities", and m.Stock,
     * which is Mirae Asset's brokerage, under either name.
     */
    public static boolean sameBroker(String a, String b) {
        if (a == null || b == null) return false;
        String x = brokerLetters(a), y = brokerLetters(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || x.startsWith(y) || y.startsWith(x);
    }

    private static String brokerLetters(String name) {
        String s = name.toLowerCase().replaceAll("[^a-z]", "");
        return s.startsWith("mstock") || s.startsWith("mirae") ? "mirae" : s;
    }

    /**
     * Holdings that are one security: they share a symbol, or share an ISIN (transitively —
     * A and B by symbol, B and C by ISIN, is one group). Holdings with no symbol are left out.
     */
    static List<List<Holding>> identityGroups(List<Holding> holdings) {
        List<Holding> hs = holdings.stream().filter(h -> h.getSymbol() != null).toList();
        int[] parent = new int[hs.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        java.util.function.IntUnaryOperator find = new java.util.function.IntUnaryOperator() {
            public int applyAsInt(int i) { while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i]; } return i; }
        };
        java.util.Map<String, Integer> firstByKey = new java.util.HashMap<>();
        for (int i = 0; i < hs.size(); i++) {
            Holding h = hs.get(i);
            List<String> keys = new ArrayList<>();
            // "HDFCAMC" (entered by hand) and "HDFCAMC.NS" (imported) are one NSE listing.
            keys.add("S:" + nseBase(h.getSymbol()));
            if (h.getIsin() != null && !h.getIsin().isBlank()) keys.add("I:" + h.getIsin().trim().toUpperCase());
            for (String k : keys) {
                Integer j = firstByKey.putIfAbsent(k, i);
                if (j != null) parent[find.applyAsInt(i)] = find.applyAsInt(j);
            }
        }
        java.util.Map<Integer, List<Holding>> groups = new java.util.LinkedHashMap<>();
        for (int i = 0; i < hs.size(); i++) groups.computeIfAbsent(find.applyAsInt(i), k -> new ArrayList<>()).add(hs.get(i));
        List<List<Holding>> out = new ArrayList<>();
        for (List<Holding> g : groups.values()) out.addAll(splitByBroker(g));
        return out;
    }

    /**
     * Splits a group of holdings of one security by the broker they sit with. The same stock held
     * at two brokers (Jio Financial at Mirae and at Kotak) is two real positions, not one counted
     * twice, so holdings under different brokers are never candidates for merging.
     *
     * <p>A blank label or an exchange label ("NSE", "BSE") names no broker, so it does not count as
     * one: those rows stay with the group when at most one real broker is present (the same
     * account imported under two labels), and are grouped only among themselves when two or more
     * real brokers are present, since there is no telling which one they belong to.
     */
    static List<List<Holding>> splitByBroker(List<Holding> group) {
        java.util.Set<String> real = new java.util.LinkedHashSet<>();
        for (Holding h : group) {
            String k = brokerKey(h);
            if (!k.isEmpty()) real.add(k);
        }
        if (real.size() <= 1) return List.of(group);
        java.util.Map<String, List<Holding>> byBroker = new java.util.LinkedHashMap<>();
        for (Holding h : group) byBroker.computeIfAbsent(brokerKey(h), k -> new ArrayList<>()).add(h);
        return new ArrayList<>(byBroker.values());
    }

    private static String brokerKey(Holding h) {
        String k = h.getBroker() == null ? "" : brokerLetters(h.getBroker());
        return k.equals("nse") || k.equals("bse") ? "" : k;
    }

    /**
     * Corrects a holding's symbol in place — for the "wrong ticker with no duplicate to
     * merge into" case (e.g. a holding recorded as "SBI.NS", which doesn't exist on NSE,
     * with no existing "SBIN.NS" holding to combine it with). Preserves quantity/cost/history
     * untouched; only the symbol string changes, so the position starts resolving to a real
     * quote instead of silently sitting at cost forever.
     */
    /**
     * Hand-verified mismatched-ticker fix for pairs where the wrong symbol shares no string
     * relationship with the correct one (e.g. LARSEN.NS vs LT.NS — both come from a fragment
     * of the company name, not the ticker) and so can't be found by the automated heuristic in
     * {@link #checkIntegrity}. Looks up both holdings and merges within one transaction (doing
     * the lookup outside a transaction would hit a lazy-init exception on the user/portfolio
     * association). No-ops (returns null) if either symbol isn't currently held.
     */
    @Transactional
    public Holding mergeHoldingsBySymbolPair(Long userId, String correctSymbol, String wrongSymbol) {
        Holding correct = null;
        Holding wrong = null;
        for (Portfolio p : portfolioRepository.findByUserId(userId)) {
            if (correct == null) correct = holdingRepository.findByPortfolioIdAndSymbol(p.getId(), correctSymbol.toUpperCase()).orElse(null);
            if (wrong == null) wrong = holdingRepository.findByPortfolioIdAndSymbol(p.getId(), wrongSymbol.toUpperCase()).orElse(null);
        }
        if (correct == null || wrong == null) return null;
        return mergeHoldingsCore(correct, wrong, userId);
    }

    @Transactional
    public Holding renameHoldingSymbol(Long userId, Long holdingId, String newSymbol) {
        Holding h = holdingRepository.findById(holdingId)
            .filter(x -> x.getPortfolio().getUser().getId().equals(userId))
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));
        String old = h.getSymbol();
        h.setSymbol(newSymbol.toUpperCase());
        h.setUpdatedAt(LocalDateTime.now());
        h = holdingRepository.save(h);
        log.info("Renamed holding {} symbol from {} to {} for user {}", holdingId, old, newSymbol, userId);
        return h;
    }

    @Transactional
    public void removeHolding(Long portfolioId, Long holdingId, Long userId) {
        Portfolio pf = portfolioRepository.findByIdAndUserId(portfolioId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        // Remove via the owning collection so orphanRemoval actually deletes the row
        // (a bare holdingRepository.deleteById gets re-persisted by the managed collection).
        boolean removed = pf.getHoldings().removeIf(h -> h.getId().equals(holdingId));
        // Not in this portfolio's collection means it is not this portfolio's holding — and since
        // the portfolio is the only thing ownership-checked here, deleting it anyway would let a
        // request delete any holding in the database by naming its id. It is a 404, not a fallback.
        if (!removed) throw new ResourceNotFoundException("Holding", "id", holdingId);
        if (investmentLotService != null) {
            investmentLotService.removeForHolding(holdingId);
        }
        portfolioRepository.save(pf);
    }

    /** Bulk-clear holdings. type = "stocks" (non-.MF), "mf", or "all". */
    @Transactional
    public int clearHoldings(Long portfolioId, Long userId, String type) {
        Portfolio pf = portfolioRepository.findByIdAndUserId(portfolioId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        int before = pf.getHoldings().size();
        pf.getHoldings().removeIf(h -> {
            boolean isMf = (h.getSymbol() != null && h.getSymbol().endsWith(".MF"));
            if ("stocks".equalsIgnoreCase(type)) return !isMf;
            if ("mf".equalsIgnoreCase(type))     return isMf;
            return true; // all
        });
        int removed = before - pf.getHoldings().size();
        portfolioRepository.save(pf);
        return removed;
    }

    /**
     * Correct a holding's quantity / average cost (e.g. after a stock split or bad import) and
     * optionally set a manual current price. For mutual funds the live-quote fetch fails, so a
     * manually-set price (NAV) persists and is used.
     *
     * Quantity/average-cost corrections are never applied by overwriting the holding's fields
     * directly — that let the displayed position silently diverge from what the transaction
     * ledger implies. Instead a corrective transaction pair is recorded (an offsetting SELL of
     * the prior position at its prior average cost, i.e. zero P&L, followed by a BUY at the
     * corrected quantity/cost) and the holding is then re-derived by replaying the ledger, so
     * the ledger stays the single source of truth even for manual fixes.
     */
    @Transactional
    public Holding updateHolding(Long portfolioId, Long holdingId, Long userId,
                                 BigDecimal quantity, BigDecimal averageCost, BigDecimal currentPrice,
                                 BigDecimal investedAmount, String broker, String folio,
                                 java.time.LocalDate buyDate, BigDecimal xirr) {
        portfolioRepository.findByIdAndUserId(portfolioId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        Holding h = holdingRepository.findByIdAndPortfolioId(holdingId, portfolioId)
                .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));

        BigDecimal targetQty = (quantity != null && quantity.compareTo(BigDecimal.ZERO) > 0) ? quantity : null;
        BigDecimal targetAvgCost = (averageCost != null && averageCost.compareTo(BigDecimal.ZERO) >= 0) ? averageCost : null;
        // If a total invested amount is given, derive avg cost from it (useful for MFs)
        BigDecimal qtyForDerivation = targetQty != null ? targetQty : h.getQuantity();
        if (investedAmount != null && investedAmount.compareTo(BigDecimal.ZERO) > 0
                && qtyForDerivation != null && qtyForDerivation.compareTo(BigDecimal.ZERO) > 0) {
            targetAvgCost = investedAmount.divide(qtyForDerivation, 4, RoundingMode.HALF_UP);
        }

        if (targetQty != null || targetAvgCost != null) {
            BigDecimal finalQty = targetQty != null ? targetQty : h.getQuantity();
            BigDecimal finalAvgCost = targetAvgCost != null ? targetAvgCost : h.getAverageCost();
            recordManualCorrection(h, finalQty, finalAvgCost);
            h = recomputeFromLedger(h); // finalQty > 0, so this never deletes/returns null
        }

        // A hand-entered price is as of today. Zero is not a price — it is ignored, not stored.
        if (currentPrice != null && currentPrice.signum() > 0) h.applyPrice(currentPrice, LocalDate.now());
        if (broker != null) h.setBroker(broker.trim().isEmpty() ? null : broker.trim());
        if (folio != null) h.setFolio(folio.trim().isEmpty() ? null : folio.trim());
        if (buyDate != null) h.setBuyDate(buyDate);
        if (xirr != null) h.setXirr(xirr);
        h.setUpdatedAt(LocalDateTime.now());
        return holdingRepository.save(h);
    }

    private void recordManualCorrection(Holding h, BigDecimal targetQty, BigDecimal targetAvgCost) {
        if (h.getQuantity() != null && h.getQuantity().compareTo(BigDecimal.ZERO) > 0) {
            transactionRepository.save(Transaction.builder()
                .holding(h).type(Transaction.TransactionType.SELL)
                .quantity(h.getQuantity()).price(h.getAverageCost()).charges(BigDecimal.ZERO)
                .transactionDate(LocalDate.now())
                .notes("Manual correction — offsetting prior position")
                .build());
        }
        transactionRepository.save(Transaction.builder()
            .holding(h).type(Transaction.TransactionType.BUY)
            .quantity(targetQty).price(targetAvgCost).charges(BigDecimal.ZERO)
            .transactionDate(LocalDate.now())
            .acquisitionDateUnknown(true)
            .notes("Manual correction — corrected position")
            .build());
    }

    /**
     * Records a sale on the date it happened and replays the ledger.
     *
     * <p>A realized gain is not income: it is the difference between proceeds and cost on a
     * disposal that the SELL row itself records. Booking it as an Income row used to store a
     * capital <em>loss</em> as a positive "Capital Gain" (the sign was dropped), which the tax
     * estimate then taxed. Tax reads disposals from the ledger instead ({@link #realizedEquityGains}).
     *
     * @param tradeDate the day of the sale; null means today (a sale entered by hand as it happens)
     * @throws IllegalArgumentException when more units are sold than are held — a missing
     *         purchase, not something to paper over by clamping
     */
    @Transactional
    public void sellHolding(Long portfolioId, Long holdingId, Long userId,
                            BigDecimal qtySold, BigDecimal salePrice, LocalDate tradeDate) {
        sellHolding(portfolioId, holdingId, userId, qtySold, salePrice, tradeDate,
            com.marketai.common.ledger.Provenance.manual());
    }

    /** @param provenance where the sale was read from (the importer), or manual */
    @Transactional
    public void sellHolding(Long portfolioId, Long holdingId, Long userId,
                            BigDecimal qtySold, BigDecimal salePrice, LocalDate tradeDate,
                            com.marketai.common.ledger.Provenance provenance) {
        sellHolding(portfolioId, holdingId, userId, qtySold, salePrice, tradeDate, provenance, BigDecimal.ZERO);
    }

    /** @param charges brokerage and other charges on the sale (excluding STT), as stated */
    @Transactional
    public void sellHolding(Long portfolioId, Long holdingId, Long userId,
                            BigDecimal qtySold, BigDecimal salePrice, LocalDate tradeDate,
                            com.marketai.common.ledger.Provenance provenance, BigDecimal charges) {
        sellHolding(portfolioId, holdingId, userId, qtySold, salePrice, tradeDate, provenance, charges,
            "REDEMPTION", null, null);
    }

    /** Marks the lot that stands in for units a sale needed but no purchase on record supplies. */
    static final String ASSUMED_OPENING_NOTE = "Assumed opening position (buy date unknown)";

    /**
     * Extracts the last 4 alphanumeric characters of a folio number after stripping any sub-folio
     * suffix such as {@code /0} or {@code /12}, e.g. {@code "23655953/0"} → {@code "5953"}.
     */
    public static String folioTailOf(String folio) {
        if (folio == null || folio.isBlank()) return "";
        String base = folio.trim().replaceFirst("/\\d+$", "");
        String alnum = base.replaceAll("[^0-9A-Za-z]", "");
        return alnum.length() > 4 ? alnum.substring(alnum.length() - 4) : alnum;
    }

    /** Builds a folio-scoped MF symbol (keeping the {@code .MF} suffix) so lots never cross folios. */
    public static String folioScopedSymbol(String symbol, String folioTail) {
        if (symbol == null || folioTail == null || folioTail.isBlank()) return symbol;
        String upper = symbol.toUpperCase();
        String suffix = "_F" + folioTail.toUpperCase();
        if (upper.endsWith(".MF")) {
            String stem = upper.substring(0, upper.length() - 3);
            if (stem.endsWith(suffix)) return upper;
            return stem + suffix + ".MF";
        }
        return upper.endsWith(suffix) ? upper : upper + suffix;
    }

    private static com.marketai.common.ledger.Provenance withoutFingerprint(com.marketai.common.ledger.Provenance p) {
        if (p == null) return com.marketai.common.ledger.Provenance.manual();
        return com.marketai.common.ledger.Provenance.builder()
            .sourceEmailId(p.getSourceEmailId())
            .sourceReference(p.getSourceReference())
            .extractionMethod(p.getExtractionMethod())
            .extractionConfidence(p.getExtractionConfidence())
            .sourceFingerprint(null)
            .build();
    }

    /**
     * A folio the user confirmed is theirs but whose statement was never imported: adds one flagged
     * opening lot for the units a redemption from it states, dated the day before the redemption and
     * priced at the redemption's own NAV (acquisition date and cost both unknown, so no gain or loss is
     * invented). Creates the holding when the fund is not held yet. Lots are strictly folio-scoped:
     * an assumed opening never attaches to an existing holding that belongs to a different folio.
     * One lot per holding and folio: asked again for the same folio it adds nothing and returns the holding.
     *
     * @return the holding's id
     */
    @Transactional
    public Long addAssumedFolioOpening(Long portfolioId, Long userId, String symbol, String name, String isin, String folio,
                                       BigDecimal units, BigDecimal price, LocalDate lotDate,
                                       com.marketai.common.ledger.Provenance provenance) {
        if (units == null || units.signum() <= 0 || price == null || price.signum() <= 0 || lotDate == null || symbol == null) {
            throw new IllegalArgumentException("An opening position needs units, a price and a date.");
        }
        String tail = folioTailOf(folio);
        String marker = "folio ending " + tail;
        String effectiveSymbol = symbol.toUpperCase();
        Optional<Holding> existing = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, effectiveSymbol);
        if (existing.isPresent() && !tail.isEmpty()) {
            String existingTail = folioTailOf(existing.get().getFolio());
            if (!existingTail.isEmpty() && !existingTail.equalsIgnoreCase(tail)) {
                // Different folio already holds this scheme: isolate the assumed opening under a
                // folio-scoped symbol so FIFO lots and cost basis never cross folios.
                effectiveSymbol = folioScopedSymbol(effectiveSymbol, tail);
                existing = holdingRepository.findByPortfolioIdAndSymbol(portfolioId, effectiveSymbol);
            }
        }
        if (existing.isPresent()) {
            boolean done = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(existing.get().getId()).stream()
                .anyMatch(t -> t.getNotes() != null && t.getNotes().contains(ASSUMED_OPENING_NOTE) && t.getNotes().contains(marker));
            if (done) return existing.get().getId();
        }
        AddHoldingRequest req = new AddHoldingRequest();
        req.setSymbol(effectiveSymbol);
        req.setName(name);
        req.setIsin(isin);
        req.setFolio(folio);
        req.setQuantity(units);
        req.setPrice(price);
        req.setTransactionDate(lotDate);
        req.setCharges(BigDecimal.ZERO);
        req.setNotes(ASSUMED_OPENING_NOTE + ": " + marker + " was not in the imported statements; the "
            + units.stripTrailingZeros().toPlainString() + " units it held before the redemption on "
            + lotDate.plusDays(1) + " are assumed, at that day's NAV (acquisition date and cost unknown).");
        req.setProvenance(withoutFingerprint(provenance));
        Holding h = addHolding(portfolioId, userId, req);
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())) {
            if (t.getNotes() != null && t.getNotes().contains(ASSUMED_OPENING_NOTE) && t.getNotes().contains(marker)
                    && !t.isAcquisitionDateUnknown()) {
                t.setAcquisitionDateUnknown(true);
                transactionRepository.save(t);
            }
        }
        recomputeFromLedger(h);
        return h.getId();
    }

    /** The note an estimated purchase booked from a CAS summary carries; the summary's date is its opening lot's date. */
    static final String CAS_SUMMARY_NOTE = "Imported from CAS summary";

    /**
     * The date of the CAS summary a holding was loaded from, or empty. Units bought on or before it are already in the
     * summary's total, so nothing dated on or before it may be added on top.
     */
    @Transactional(readOnly = true)
    public Optional<LocalDate> summaryDate(Long holdingId) {
        return transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getTransactionDate() != null
                && t.getNotes() != null && t.getNotes().startsWith(CAS_SUMMARY_NOTE))
            .map(Transaction::getTransactionDate).findFirst();
    }

    /** Marks the lot a sale was made from, so a FIFO replay takes those units first ({@code [from-lot:TXN-n]}). */
    public static final String FROM_LOT_FORMAT = "[from-lot:TXN-%d]";

    /** The assumed-opening lot added for a folio, when the holding has one. */
    @Transactional(readOnly = true)
    public Optional<Transaction> assumedOpeningLot(Long holdingId, String folio) {
        String tail = folio == null ? "" : folio.replaceAll("[^0-9A-Za-z]", "");
        String marker = "folio ending " + (tail.length() > 4 ? tail.substring(tail.length() - 4) : tail);
        return transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId).stream()
            .filter(t -> t.getType() == Transaction.TransactionType.BUY && t.getNotes() != null
                && t.getNotes().contains(ASSUMED_OPENING_NOTE) && t.getNotes().contains(marker))
            .findFirst();
    }

    /**
     * Ties the sale of an assumed opening's units to that lot, so the redemption from the confirmed folio consumes the
     * lot assumed for it and not the oldest lot of a different folio held under the same scheme. Idempotent; a sale
     * that is already tied, or that does not match the lot's units, is left alone.
     *
     * @return whether a sale was tied
     */
    @Transactional
    public boolean linkSaleToAssumedLot(Long portfolioId, Long holdingId, Long userId, Long lotTxnId) {
        portfolioRepository.findByIdAndUserId(portfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        List<Transaction> ledger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId);
        Transaction lot = ledger.stream().filter(t -> t.getId().equals(lotTxnId)).findFirst().orElse(null);
        if (lot == null || lot.getQuantity() == null) return false;
        String marker = String.format(FROM_LOT_FORMAT, lotTxnId);
        for (Transaction t : ledger) {
            if (t.getType() != Transaction.TransactionType.SELL || t.getQuantity() == null || t.getTransactionDate() == null) continue;
            if (t.getNotes() != null && t.getNotes().contains("[from-lot:")) continue;
            if (t.getQuantity().subtract(lot.getQuantity()).abs().compareTo(new BigDecimal("0.0005")) > 0) continue;
            if (t.getTransactionDate().isBefore(lot.getTransactionDate())
                    || t.getTransactionDate().isAfter(lot.getTransactionDate().plusDays(3))) continue;
            t.setNotes((t.getNotes() == null ? "" : t.getNotes() + " ") + marker);
            transactionRepository.save(t);
            return true;
        }
        return false;
    }

    /**
     * Takes back the purchases an estimate booked, identified by the marker in their notes, when the evidence behind the
     * estimate is withdrawn. Only purchases carrying the marker are touched; the holding is then re-derived from its ledger.
     *
     * @return how many purchases were removed
     */
    @Transactional
    public int removeNotedPurchases(Long portfolioId, Long holdingId, Long userId, String noteMarker) {
        portfolioRepository.findByIdAndUserId(portfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        Holding h = holdingRepository.findById(holdingId).orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));
        if (!h.getPortfolio().getId().equals(portfolioId)) throw new ResourceNotFoundException("Holding", "id", holdingId);
        List<Transaction> ledger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId);
        List<Transaction> doomed = ledger.stream().filter(t -> t.getType() == Transaction.TransactionType.BUY
            && t.getNotes() != null && t.getNotes().contains(noteMarker)).toList();
        if (doomed.isEmpty()) return 0;
        transactionRepository.deleteAll(doomed);
        List<Transaction> kept = new ArrayList<>(ledger);
        kept.removeAll(doomed);
        recomputeFromLedger(h, kept);
        return doomed.size();
    }

    /**
     * Makes a sale bookable when its purchase history is short, once every source has been tried:
     * adds one flagged opening lot for exactly the units the ledger lacks, dated the day before the
     * first sale that needed them, at the sale's own price (so it invents neither gain nor loss).
     * The lot is {@code acquisitionDateUnknown} and carries {@link #ASSUMED_OPENING_NOTE}, which also
     * makes it the opening lot that {@code carveFromOpeningLot} shrinks when the real purchase is later
     * recorded. Returns the units assumed, zero when the history already covers the sale.
     */
    @Transactional
    public BigDecimal recordAssumedOpening(Long portfolioId, Long holdingId, Long userId, BigDecimal qtySold,
                                           BigDecimal salePrice, LocalDate saleDate,
                                           com.marketai.common.ledger.Provenance provenance) {
        portfolioRepository.findByIdAndUserId(portfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        Holding h = holdingRepository.findByIdAndPortfolioId(holdingId, portfolioId)
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));
        if (qtySold == null || qtySold.signum() <= 0 || salePrice == null || salePrice.signum() <= 0 || saleDate == null
                || saleDate.isAfter(LocalDate.now())) {
            return BigDecimal.ZERO;
        }
        List<Transaction> withSale = new ArrayList<>(transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()));
        withSale.add(Transaction.builder().type(Transaction.TransactionType.SELL).quantity(qtySold)
            .price(salePrice).transactionDate(saleDate).build());
        withSale.sort(Comparator.comparing(Transaction::getTransactionDate, Comparator.nullsFirst(Comparator.naturalOrder())));
        BigDecimal[] need = assumedOpeningNeed(withSale);
        BigDecimal units = need[0];
        if (units.signum() <= 0) return BigDecimal.ZERO;
        LocalDate lotDate = need[1] == null ? saleDate.minusDays(1) : LocalDate.ofEpochDay(need[1].longValue()).minusDays(1);
        BigDecimal rounded = units.setScale(4, RoundingMode.CEILING);
        transactionRepository.save(Transaction.builder()
            .holding(h)
            .type(Transaction.TransactionType.BUY)
            .quantity(rounded)
            .price(salePrice)
            .charges(BigDecimal.ZERO)
            .transactionDate(lotDate)
            .acquisitionDateUnknown(true)
            .notes(ASSUMED_OPENING_NOTE + ": " + rounded.stripTrailingZeros().toPlainString()
                + " units sold on " + saleDate + " have no purchase on record; cost assumed equal to the sale price (₹"
                + salePrice.stripTrailingZeros().toPlainString() + "). Replaced when the real purchase is recorded.")
            .provenance(withoutFingerprint(provenance))
            .build());
        recomputeFromLedger(h);
        log.warn("Assumed opening of {} units of {} dated {} so the {} sale can be booked", rounded, h.getSymbol(), lotDate, saleDate);
        return rounded;
    }

    /** Recomputes a holding's open quantity, average cost, and FIFO lot/consumption rows from its ledger. */
    @Transactional
    public Holding recomputeHoldingLedger(Long holdingId) {
        if (holdingId == null) return null;
        Holding h = holdingRepository.findById(holdingId).orElse(null);
        if (h == null) return null;
        return recomputeFromLedger(h);
    }

    /**
     * When back-dated purchases (such as SIPs booked from mandate debits) land chronologically
     * before an already-booked whole-holding estimated MF redemption (e.g. a full exit whose
     * units were initially estimated before those SIPs existed), expands the sale's units to the
     * full balance held on the redemption date while keeping the credited rupees unchanged,
     * replays FIFO lots/consumptions, and refreshes the {@code MfRedemption} realised gain.
     * Idempotent: once the sale covers all units held on its date, subsequent calls are a no-op.
     *
     * @return number of whole-holding redemptions recomputed
     */
    @Transactional
    public int reconcileWholeHoldingRedemptions(Long holdingId) {
        if (holdingId == null) return 0;
        Holding h = holdingRepository.findById(holdingId).orElse(null);
        if (h == null || h.getSymbol() == null || !h.getSymbol().toUpperCase().endsWith(".MF")) return 0;
        List<Transaction> ledger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId);
        if (ledger.isEmpty()) return 0;

        int updated = 0;
        BigDecimal held = BigDecimal.ZERO;
        for (Transaction t : ledger) {
            if (t.getType() == Transaction.TransactionType.DEMERGER || t.getQuantity() == null) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null) held = held.multiply(m);
                continue;
            }
            if (t.addsUnits()) {
                held = held.add(t.getQuantity());
                continue;
            }
            if (t.getType() != Transaction.TransactionType.SELL) continue;

            boolean wholeHoldingEstimate = isWholeHoldingEstimatedRedemption(t);
            if (wholeHoldingEstimate && held.subtract(t.getQuantity()).compareTo(new BigDecimal("0.001")) > 0
                    && t.getPrice() != null && t.getPrice().signum() > 0) {
                BigDecimal proceeds = t.getPrice().multiply(t.getQuantity()).setScale(2, RoundingMode.HALF_UP);
                if (mfRedemptionRepository != null && t.getId() != null) {
                    var existingRed = mfRedemptionRepository.findBySaleTransactionId(t.getId());
                    if (existingRed.isPresent() && existingRed.get().getRedeemedAmount() != null
                            && existingRed.get().getRedeemedAmount().signum() > 0) {
                        proceeds = existingRed.get().getRedeemedAmount();
                    }
                }
                BigDecimal newQty = held.setScale(4, RoundingMode.HALF_UP);
                BigDecimal newPrice = proceeds.divide(newQty, 4, RoundingMode.HALF_UP);
                t.setQuantity(newQty);
                t.setPrice(newPrice);
                transactionRepository.save(t);
                recomputeFromLedger(h);
                if (redemptionService != null) {
                    var r = redemptionService.recomputeFromLedger(h, t);
                    if (r != null && mfRedemptionRepository != null) {
                        BigDecimal cost = r.getInvestedValueAtRedemption() != null
                            ? r.getInvestedValueAtRedemption() : BigDecimal.ZERO;
                        BigDecimal exactGain = proceeds.subtract(cost).setScale(2, RoundingMode.HALF_UP);
                        BigDecimal delta = exactGain.subtract(r.getCapitalGain() != null ? r.getCapitalGain() : BigDecimal.ZERO);
                        r.setRedeemedAmount(proceeds);
                        r.setCapitalGain(exactGain);
                        if ("LTCG".equals(r.getGainType()) && r.getLongTermGain() != null) {
                            r.setLongTermGain(r.getLongTermGain().add(delta));
                        } else if (r.getShortTermGain() != null) {
                            r.setShortTermGain(r.getShortTermGain().add(delta));
                        }
                        mfRedemptionRepository.save(r);
                    }
                }
                held = BigDecimal.ZERO;
                updated++;
                log.info("Reconciled whole-holding redemption txn #{} on {} ({}): units -> {}, proceeds ₹{}",
                    t.getId(), h.getSymbol(), t.getTransactionDate(), newQty, proceeds);
            } else {
                held = held.subtract(t.getQuantity()).max(BigDecimal.ZERO);
            }
        }
        return updated;
    }

    static boolean isWholeHoldingEstimatedRedemption(Transaction t) {
        if (t == null || t.getNotes() == null) return false;
        String lower = t.getNotes().toLowerCase();
        return lower.contains("read as the whole holding being redeemed")
            || lower.contains("whole holding, as the request asked for all units");
    }

    /**
     * The smallest opening position (units, and the epoch day of the first sale that needs it) that
     * lets every sale in the ledger be covered. Splits scale a missing opening like any other units.
     */
    static BigDecimal[] assumedOpeningNeed(List<Transaction> txns) {
        BigDecimal held = BigDecimal.ZERO;
        BigDecimal cumMultiplier = BigDecimal.ONE;
        BigDecimal need = BigDecimal.ZERO;
        Long firstNeedDay = null;
        for (Transaction t : txns) {
            if (t.getType() == Transaction.TransactionType.DEMERGER) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null && m.signum() > 0) {
                    held = held.multiply(m);
                    cumMultiplier = cumMultiplier.multiply(m);
                }
                continue;
            }
            if (t.getQuantity() == null) continue;
            if (t.addsUnits()) {
                held = held.add(t.getQuantity());
            } else if (t.getType() == Transaction.TransactionType.SELL
                    || t.getType() == Transaction.TransactionType.TRANSFER_OUT) {
                held = held.subtract(t.getQuantity());
                if (held.signum() < 0) {
                    BigDecimal atStart = held.negate().divide(cumMultiplier, 8, RoundingMode.CEILING);
                    if (atStart.compareTo(need) > 0) need = atStart;
                    if (firstNeedDay == null && t.getTransactionDate() != null) firstNeedDay = t.getTransactionDate().toEpochDay();
                }
            }
        }
        return new BigDecimal[]{need, firstNeedDay == null ? null : BigDecimal.valueOf(firstNeedDay)};
    }

    /** Full sale/redemption entry point supporting switch-out metadata and payout bank account. */
    @Transactional
    public void sellHolding(Long portfolioId, Long holdingId, Long userId,
                            BigDecimal qtySold, BigDecimal salePrice, LocalDate tradeDate,
                            com.marketai.common.ledger.Provenance provenance, BigDecimal charges,
                            String redemptionType, String switchGroup, Long payoutBankAccountId) {
        sellHolding(portfolioId, holdingId, userId, qtySold, salePrice, tradeDate, provenance, charges,
            redemptionType, switchGroup, payoutBankAccountId, null);
    }

    /**
     * Units the ledger shows held at the end of {@code date} (splits applied). A redemption is
     * sized against what was held on its own day, not against units bought since.
     */
    @Transactional(readOnly = true)
    public BigDecimal unitsHeldOn(Long holdingId, LocalDate date) {
        BigDecimal held = BigDecimal.ZERO;
        for (Transaction t : transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(holdingId)) {
            if (t.getTransactionDate() != null && date != null && t.getTransactionDate().isAfter(date)) continue;
            if (t.getType() == Transaction.TransactionType.DEMERGER) continue;
            if (t.getType() == Transaction.TransactionType.SPLIT) {
                BigDecimal m = t.splitMultiplier();
                if (m != null && m.signum() > 0) held = held.multiply(m);
                continue;
            }
            if (t.getQuantity() == null) continue;
            if (t.addsUnits()) held = held.add(t.getQuantity());
            else if (t.getType() == Transaction.TransactionType.SELL || t.getType() == Transaction.TransactionType.TRANSFER_OUT) {
                held = held.subtract(t.getQuantity());
            }
        }
        return held.max(BigDecimal.ZERO);
    }

    /** @param note how the sale was priced, when it was not read straight from a document */
    @Transactional
    public void sellHolding(Long portfolioId, Long holdingId, Long userId,
                            BigDecimal qtySold, BigDecimal salePrice, LocalDate tradeDate,
                            com.marketai.common.ledger.Provenance provenance, BigDecimal charges,
                            String redemptionType, String switchGroup, Long payoutBankAccountId, String note) {
        portfolioRepository.findByIdAndUserId(portfolioId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Portfolio", "id", portfolioId));
        Holding h = holdingRepository.findByIdAndPortfolioId(holdingId, portfolioId)
            .orElseThrow(() -> new ResourceNotFoundException("Holding", "id", holdingId));

        if (qtySold == null || qtySold.signum() <= 0) {
            throw new IllegalArgumentException("Sell quantity must be greater than zero.");
        }
        if (salePrice == null || salePrice.signum() <= 0) {
            throw new IllegalArgumentException("Sale price must be greater than zero.");
        }
        BigDecimal held = h.getQuantity() == null ? BigDecimal.ZERO : h.getQuantity();
        if (qtySold.compareTo(held) > 0) {
            throw new IllegalArgumentException("Cannot sell " + qtySold.stripTrailingZeros().toPlainString()
                + " units of " + h.getSymbol() + ": only " + held.stripTrailingZeros().toPlainString()
                + " are held. A purchase is probably missing from the history.");
        }
        LocalDate date = tradeDate != null ? tradeDate : LocalDate.now();
        if (date.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Sale date " + date + " is in the future.");
        }
        // Units held today are not enough: a sale dated in the past needs the units held on its
        // date, and every later sale must still be covered once it is in the ledger.
        List<Transaction> ledger = transactionRepository.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId());
        if (!ledger.isEmpty()) {
            List<Transaction> withSale = new ArrayList<>(ledger);
            withSale.add(Transaction.builder().type(Transaction.TransactionType.SELL).quantity(qtySold)
                .price(salePrice).transactionDate(date).build());
            withSale.sort(Comparator.comparing(Transaction::getTransactionDate, Comparator.nullsFirst(Comparator.naturalOrder())));
            String shortfall = firstOversell(withSale);
            if (shortfall != null) {
                throw new IllegalArgumentException("Cannot record this sale of " + h.getSymbol() + ": " + shortfall
                    + " A purchase is probably missing from the history, or the date is wrong.");
            }
        }
        // Cost of the units sold, captured before the replay below revises the average cost
        // (and zeroes it when this sale closes the position).
        BigDecimal costBasis = h.getAverageCost().multiply(qtySold).setScale(2, RoundingMode.HALF_UP);

        String saleNotes = ("SWITCH_OUT".equalsIgnoreCase(redemptionType) ? "Switch out" : "Sale")
            + (note != null && !note.isBlank() ? " — " + note : "");
        if (saleNotes.length() > 480) saleNotes = saleNotes.substring(0, 480);
        Transaction sale = transactionRepository.save(Transaction.builder()
            .holding(h)
            .type(Transaction.TransactionType.SELL)
            .quantity(qtySold)
            .price(salePrice)
            .charges(charges != null && charges.signum() > 0 ? charges : BigDecimal.ZERO)
            .transactionDate(date)
            .notes(saleNotes)
            .provenance(provenance)
            .build());

        recomputeFromLedger(h);

        // Mutual funds carry their STCG/LTCG record in MfRedemption. No try/catch fallback: if
        // it can't be written, the whole sale rolls back rather than half-recording. Tax lots
        // come from a FIFO replay of this sale, not the position average cost.
        if (h.getSymbol() != null && h.getSymbol().endsWith(".MF")) {
            redemptionService.recordRedemption(userId, h, qtySold, salePrice, costBasis, date,
                sale.getId(), redemptionType, switchGroup, payoutBankAccountId);
        }
    }

    /**
     * Realized gain (negative for a loss) on equity sales dated within [from, to], matched
     * first-in-first-out against purchase lots. Mutual funds are excluded — their disposals are
     * in MfRedemption.
     */
    @Transactional(readOnly = true)
    public BigDecimal realizedEquityGains(Long userId, LocalDate from, LocalDate to) {
        RealisedEquity r = realisedEquity(userId, from, to);
        return r.shortTerm().add(r.longTerm());
    }

    /** One equity sale's match against one purchase lot, with the holding it belongs to. */
    public record EquityDisposal(String symbol, String name, String isin,
                                 com.marketai.tax.lot.FifoLedger.Disposal disposal) {}

    /**
     * @param unmatchedUnits units sold (at any date) with no recorded purchase to match — their
     *                       gain is left out rather than guessed, and the caller must say so
     */
    public record RealisedEquity(BigDecimal shortTerm, BigDecimal longTerm, List<EquityDisposal> disposals,
                                 BigDecimal unmatchedUnits) {}

    /**
     * Realised gains on direct equity, matched first-in-first-out against purchase lots — the
     * statutory rule — so each rupee of gain is short- or long-term by the lot it came from.
     * The average-cost replay this replaced gave the right position cost but could not split
     * a sale across lots of different ages.
     */
    @Transactional(readOnly = true)
    public RealisedEquity realisedEquity(Long userId, LocalDate from, LocalDate to) {
        BigDecimal st = BigDecimal.ZERO, lt = BigDecimal.ZERO, unmatched = BigDecimal.ZERO;
        List<EquityDisposal> out = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findByUserId(userId)) {
            for (Holding h : holdingRepository.findByPortfolioId(p.getId())) {
                if (h.getSymbol() == null || h.getSymbol().endsWith(".MF")) continue;
                List<com.marketai.tax.lot.FifoLedger.Trade> trades = transactionRepository
                    .findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId()).stream()
                    .map(t -> com.marketai.tax.lot.FifoLedger.Trade.of(t, grandfatherFmv(h.getSymbol(), t)))
                    .toList();
                com.marketai.tax.lot.FifoLedger.Result r = com.marketai.tax.lot.FifoLedger.replay(trades);
                st = st.add(r.shortTermGain(from, to));
                lt = lt.add(r.longTermGain(from, to));
                for (var d : r.disposals()) {
                    if (d.soldOn().isBefore(from) || d.soldOn().isAfter(to)) continue;
                    out.add(new EquityDisposal(h.getSymbol(), h.getName(), h.getIsin(), d));
                }
                unmatched = unmatched.add(r.unmatchedUnits());
            }
        }
        return new RealisedEquity(st.setScale(2, RoundingMode.HALF_UP), lt.setScale(2, RoundingMode.HALF_UP), out, unmatched);
    }

    /**
     * Fair-market value per unit on 31 Jan 2018 for a purchase that was held that day.
     * Null when the lot is too new for grandfathering, or when no price history covers that date.
     */
    private BigDecimal grandfatherFmv(String symbol, Transaction t) {
        if (symbol == null || t == null || !t.addsUnits() || t.getTransactionDate() == null) return null;
        if (!t.getTransactionDate().isBefore(com.marketai.tax.lot.CapitalGainsRates.GRANDFATHER_DATE.plusDays(1))) {
            return null;
        }
        return priceHistoryRepository.findNewestDailyOnOrBefore(
                java.util.List.of(symbol, symbol.endsWith(".NS") ? symbol : symbol + ".NS"),
                com.marketai.tax.lot.CapitalGainsRates.GRANDFATHER_DATE,
                org.springframework.data.domain.PageRequest.of(0, 1))
            .stream()
            .map(com.marketai.market.entity.PriceHistory::getClose)
            .filter(c -> c != null && c.signum() > 0)
            .findFirst()
            .orElse(null);
    }
}
