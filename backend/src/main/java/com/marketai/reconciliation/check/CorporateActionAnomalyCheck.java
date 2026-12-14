package com.marketai.reconciliation.check;

import com.marketai.dataplatform.domain.CanonicalTransaction;
import com.marketai.dataplatform.domain.TransactionType;
import com.marketai.dataplatform.repo.CanonicalTransactionRepository;
import com.marketai.market.entity.PriceHistory;
import com.marketai.market.repository.PriceHistoryRepository;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Flags equity corporate-action anomalies that distort position quantity, cost basis, or P&L:
 * <ol>
 *   <li>Sharp single-session close discontinuities (&lt;0.55x or &gt;1.9x) in stored daily history
 *       within the last year with no corresponding {@code SPLIT} or {@code BONUS} recorded around that date.</li>
 *   <li>Holdings with a {@code SPLIT}/{@code BONUS}/{@code DEMERGER} recorded whose {@code priceAsOf}
 *       was cleared and has not yet been refreshed with a post-action market quote.</li>
 *   <li>Unapplied corporate actions ({@code SPLIT}/{@code BONUS}/{@code MERGER}/{@code DEMERGER})
 *       already active in the canonical ledger that have not yet been written to the portfolio.</li>
 * </ol>
 */
@Component
@RequiredArgsConstructor
public class CorporateActionAnomalyCheck implements ReconciliationCheck {

    private final PortfolioRepository portfolioRepository;
    private final HoldingRepository holdingRepository;
    private final TransactionRepository transactionRepository;
    private final PriceHistoryRepository priceHistoryRepository;

    @Autowired(required = false)
    private CanonicalTransactionRepository canonicalTransactionRepository;

    @Override public String id() { return "CORPORATE_ACTION_ANOMALY"; }
    @Override public String domain() { return "PORTFOLIO"; }
    @Override public String description() {
        return "Unexplained single-day price jumps/drops suggesting an unrecorded split or bonus, "
             + "stale post-corporate-action prices, or unapplied canonical corporate actions";
    }

    @Override
    public List<ReconciliationIssue> run(Long userId) {
        List<Holding> holdings = new ArrayList<>();
        for (Portfolio p : portfolioRepository.findByUserId(userId)) {
            holdings.addAll(holdingRepository.findOpenByPortfolioId(p.getId()));
        }
        List<ReconciliationIssue> issues = new ArrayList<>();
        if (!holdings.isEmpty()) {
            List<Holding> equities = holdings.stream()
                .filter(h -> h.getSymbol() != null && !h.getSymbol().toUpperCase(Locale.ROOT).endsWith(".MF"))
                .toList();
            if (!equities.isEmpty()) {
                Map<Long, List<Transaction>> txnsByHolding = transactionRepository
                    .findByHoldingIdInOrderByTransactionDateAscIdAsc(equities.stream().map(Holding::getId).toList())
                    .stream().collect(Collectors.groupingBy(t -> t.getHolding().getId()));

                Set<String> querySymbols = new LinkedHashSet<>();
                for (Holding h : equities) {
                    String s = h.getSymbol().toUpperCase(Locale.ROOT);
                    querySymbols.add(s);
                    if (s.endsWith(".NS")) querySymbols.add(s.substring(0, s.length() - 3));
                    else if (!s.contains(".")) querySymbols.add(s + ".NS");
                }
                LocalDate today = LocalDate.now();
                Map<String, List<PriceHistory>> barsBySym = priceHistoryRepository
                    .findDailyBySymbolsAndDateBetween(querySymbols, today.minusYears(1), today)
                    .stream()
                    .filter(p -> p.getSymbol() != null && p.getDate() != null)
                    .collect(Collectors.groupingBy(p -> p.getSymbol().toUpperCase(Locale.ROOT)));

                for (Holding h : equities) {
                    List<Transaction> txns = txnsByHolding.getOrDefault(h.getId(), List.of());
                    checkPostActionRefresh(h, txns, issues);
                    checkUnadjustedPriceJump(h, txns, barsBySym, issues);
                }
            }
        }
        checkUnappliedCanonicalCorporateActions(userId, issues);
        return issues;
    }

    private void checkPostActionRefresh(Holding h, List<Transaction> txns, List<ReconciliationIssue> issues) {
        boolean hasCorporateAction = txns.stream().anyMatch(t ->
            t.getType() == Transaction.TransactionType.SPLIT
                || t.getType() == Transaction.TransactionType.BONUS
                || t.getType() == Transaction.TransactionType.DEMERGER);
        if (hasCorporateAction && h.getPriceAsOf() == null) {
            issues.add(ReconciliationIssue.builder()
                .domain(domain())
                .type("CORPORATE_ACTION_PRICE_REFRESH_PENDING")
                .severity("MEDIUM")
                .referenceId(h.getId())
                .description(h.getSymbol() + " has a recorded corporate action and is awaiting a fresh post-action market quote — click Recalculate Prices to refresh.")
                .build());
        }
    }

    private void checkUnadjustedPriceJump(Holding h, List<Transaction> txns,
                                          Map<String, List<PriceHistory>> barsBySym,
                                          List<ReconciliationIssue> issues) {
        List<PriceHistory> bars = lookupBars(barsBySym, h.getSymbol());
        if (bars.size() < 2) return;
        TreeMap<LocalDate, PriceHistory> ascByDate = new TreeMap<>();
        for (PriceHistory p : bars) ascByDate.put(p.getDate(), p);
        List<PriceHistory> ordered = new ArrayList<>(ascByDate.values());

        for (int i = 1; i < ordered.size(); i++) {
            PriceHistory prev = ordered.get(i - 1);
            PriceHistory curr = ordered.get(i);
            if (prev.getClose() == null || curr.getClose() == null
                    || prev.getClose().signum() <= 0 || curr.getClose().signum() <= 0) continue;
            double ratio = curr.getClose().doubleValue() / prev.getClose().doubleValue();
            if (ratio < 0.55 || ratio > 1.9) {
                LocalDate d = curr.getDate();
                boolean hasMatchingAction = txns.stream().anyMatch(t ->
                    (t.getType() == Transaction.TransactionType.SPLIT
                        || t.getType() == Transaction.TransactionType.BONUS
                        || t.getType() == Transaction.TransactionType.DEMERGER)
                    && t.getTransactionDate() != null
                    && !t.getTransactionDate().isBefore(d.minusDays(7))
                    && !t.getTransactionDate().isAfter(d.plusDays(7)));
                if (!hasMatchingAction) {
                    issues.add(ReconciliationIssue.builder()
                        .domain(domain())
                        .type("UNRECORDED_CORPORATE_ACTION_SUSPECTED")
                        .severity("MEDIUM")
                        .referenceId(h.getId())
                        .description(String.format(
                            "%s closed at ₹%s on %s vs ₹%s on %s (%.2fx) with no SPLIT/BONUS/DEMERGER recorded around %s — verify NSE corporate action history.",
                            h.getSymbol(),
                            curr.getClose().toPlainString(), curr.getDate(),
                            prev.getClose().toPlainString(), prev.getDate(),
                            ratio, d))
                        .build());
                    break;
                }
            }
        }
    }

    private void checkUnappliedCanonicalCorporateActions(Long userId, List<ReconciliationIssue> issues) {
        if (canonicalTransactionRepository == null) return;
        for (CanonicalTransaction ct : canonicalTransactionRepository.findByUserIdAndStatusIn(
                userId, List.of(com.marketai.dataplatform.domain.TxnStatus.CONFIRMED,
                                com.marketai.dataplatform.domain.TxnStatus.PENDING_RECONCILIATION))) {
            if (!ct.getStatus().counts()) continue;
            if (ct.getLegacyTransactionId() != null || ct.getPortfolioRef() != null) continue;
            TransactionType tt = ct.getTransactionType();
            if (tt == TransactionType.SPLIT || tt == TransactionType.BONUS || tt == TransactionType.MERGER) {
                boolean confirmed = ct.getStatus() == com.marketai.dataplatform.domain.TxnStatus.CONFIRMED;
                issues.add(ReconciliationIssue.builder()
                    .domain(domain())
                    .type("UNAPPLIED_CORPORATE_ACTION")
                    .severity(confirmed ? "HIGH" : "MEDIUM")
                    .referenceId(ct.getId())
                    .description((confirmed ? "Confirmed" : "Pending review") + " canonical " + tt.name()
                        + " on " + ct.getTransactionDate()
                        + " has not been applied to your portfolio holdings yet.")
                    .build());
            }
        }
    }

    private static List<PriceHistory> lookupBars(Map<String, List<PriceHistory>> map, String symbol) {
        String u = symbol.toUpperCase(Locale.ROOT);
        List<PriceHistory> d = map.get(u);
        if (d != null && !d.isEmpty()) return d;
        String bare = u.replace(".NS", "").replace(".BO", "");
        List<PriceHistory> b = map.get(bare);
        if (b != null && !b.isEmpty()) return b;
        return map.getOrDefault(bare + ".NS", List.of());
    }
}
