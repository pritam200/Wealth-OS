package com.marketai.gmail.service;

import com.marketai.auth.entity.User;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import com.marketai.redemption.repository.MfRedemptionRepository;
import com.marketai.redemption.service.RedemptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Rebuilds the redemption tracker ({@code mf_redemptions}) from what is already stored — no Gmail
 * call and no model call — so every mutual fund redemption has exactly one row:
 *
 * <ol>
 *   <li>a SELL of a fund already on the ledger without its row gets one, linked to that SELL (its FIFO
 *       lots were consumed when the SELL was written, so nothing is consumed again);</li>
 *   <li>each fund house / registrar confirmation not yet on the ledger — "All Free Units", a unit count,
 *       with or without its NAV and amount — is booked through {@link RedemptionInProgressService}, which
 *       links an existing sale rather than selling twice, and refuses family folios;</li>
 *   <li>receivables whose bank credit has already arrived are settled.</li>
 * </ol>
 *
 * Idempotent: every step recognises its own earlier work. Each confirmation is booked in its own
 * transaction, so one that cannot be booked does not undo the others.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfRedemptionBackfillService {

    public record Result(int salesLinked, int confirmationsBooked, int alreadyCovered, int settled) {
        public boolean changed() { return salesLinked + confirmationsBooked + settled > 0; }
    }

    private final PortfolioRepository portfolios;
    private final HoldingRepository holdings;
    private final TransactionRepository transactions;
    private final MfRedemptionRepository redemptions;
    private final RedemptionService redemptionService;
    private final RedemptionInProgressService inProgress;

    @Autowired(required = false)
    private ExcludedAccounts excludedAccounts;

    public Result backfillForUser(User user) {
        if (user == null || user.getId() == null) return new Result(0, 0, 0, 0);
        int linked = linkUnrecordedSales(user.getId());
        int booked = 0;
        int covered = 0;
        for (EmailFinancialEvent req : inProgress.confirmationCandidates(user.getId())) {
            try {
                RedemptionInProgressService.Outcome o = inProgress.bookRequestIfEligible(user, req);
                if (o == RedemptionInProgressService.Outcome.BOOKED) booked++;
                else if (o == RedemptionInProgressService.Outcome.ALREADY_COVERED) covered++;
            } catch (RuntimeException e) {
                log.warn("Redemption confirmation #{} for user {} could not be booked: {}", req.getId(), user.getId(), e.toString());
            }
        }
        int settled = 0;
        try {
            settled = inProgress.settleArrivedCredits(user);
        } catch (RuntimeException e) {
            log.warn("Redemption settlement for user {} failed: {}", user.getId(), e.toString());
        }
        Result result = new Result(linked, booked, covered, settled);
        if (result.changed()) {
            log.info("Redemption backfill for user {}: {} sale(s) linked, {} confirmation(s) booked, {} already covered, {} settled",
                user.getId(), linked, booked, covered, settled);
        }
        return result;
    }

    /** Writes the missing {@code mf_redemptions} row for each fund SELL on the ledger that has none. */
    int linkUnrecordedSales(Long userId) {
        Set<String> familyTails = excludedAccounts != null ? excludedAccounts.familyFolioSuffixes() : Set.of();
        int linked = 0;
        for (Portfolio p : portfolios.findByUserIdOrderByIdAsc(userId)) {
            for (Holding h : holdings.findByPortfolioId(p.getId())) {
                if (h.getSymbol() == null || !h.getSymbol().endsWith(".MF")) continue;
                if (familyTails.contains(PortfolioService.folioTailOf(h.getFolio()))) continue;
                for (Transaction t : transactions.findByHoldingIdOrderByTransactionDateAscIdAsc(h.getId())) {
                    if (!isRedemptionSale(t)) continue;
                    if (redemptions.findBySaleTransactionId(t.getId()).isPresent()) continue;
                    try {
                        String type = t.getNotes() != null && t.getNotes().startsWith("Switch out") ? "SWITCH_OUT" : "REDEMPTION";
                        redemptionService.recordRedemption(userId, h, t.getQuantity(), t.getPrice(), null,
                            t.getTransactionDate(), t.getId(), type, null, null);
                        linked++;
                    } catch (RuntimeException e) {
                        log.warn("Sale #{} of {} could not be added to the redemption tracker: {}", t.getId(), h.getSymbol(), e.toString());
                    }
                }
            }
        }
        return linked;
    }

    static boolean isRedemptionSale(Transaction t) {
        return t != null && t.getId() != null && t.getType() == Transaction.TransactionType.SELL
            && t.getQuantity() != null && t.getQuantity().signum() > 0
            && t.getPrice() != null && t.getPrice().signum() > 0
            && t.getTransactionDate() != null
            && (t.getNotes() == null || !t.getNotes().startsWith("Manual correction"));
    }
}
