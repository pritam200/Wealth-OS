package com.marketai.reconciliation.service;

import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.repository.PortfolioRepository;
import com.marketai.reconciliation.entity.BrokerHoldingsSnapshot;
import com.marketai.reconciliation.repository.BrokerHoldingsSnapshotRepository;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Takes a broker's holdings statement and keeps it beside the ledger, then lists where the
 * portfolio differs from it. Nothing in the ledger is rewritten: no trade is deleted or replaced,
 * no holding is merged or removed. Each difference shows in Reconciliation until the user fixes
 * it in the ledger or a later sync brings the portfolio into line with the statement.
 *
 * <p>The earlier version replaced every trade on or before the statement date with one opening
 * lot. That erased buy dates and the lot history that long-term capital-gains tax depends on, so
 * it was removed.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BrokerStatementResetService {

    private final PortfolioRepository portfolioRepo;
    private final BrokerHoldingsSnapshotRepository snapshotRepo;
    private final BrokerStatementDiffService diffService;

    @Data @Builder
    public static class Preview {
        private Long portfolioId;
        private String portfolioName;
        private LocalDate asOf;
        private List<BrokerStatementDiffService.Line> lines;
        private BigDecimal appInvested;
        private BigDecimal statementInvested;
        private int matching;
        private int differences;
        private int duplicateListings;
        private String summary;
    }

    @Transactional(readOnly = true)
    public Preview preview(Long userId, Long portfolioId, LocalDate asOf, List<BrokerHoldingsStatement.Row> rows) {
        Portfolio portfolio = validate(userId, portfolioId, asOf, rows);
        return build(portfolio, asOf, diffService.compare(portfolio, rows), null);
    }

    /** Saves the statement and returns the differences. The ledger is left as it is. */
    @Transactional
    public Preview apply(Long userId, Long portfolioId, LocalDate asOf, List<BrokerHoldingsStatement.Row> rows) {
        Portfolio portfolio = validate(userId, portfolioId, asOf, rows);
        List<BrokerStatementDiffService.Line> lines = diffService.compare(portfolio, rows);
        snapshotRepo.save(BrokerHoldingsSnapshot.builder()
            .userId(userId).portfolioId(portfolio.getId()).asOf(asOf)
            .rowsJson(diffService.writeRows(rows)).build());

        int differences = (int) lines.stream().filter(l -> l.getStatus() != BrokerStatementDiffService.Status.MATCH).count();
        String summary = differences == 0
            ? String.format("Saved the holdings statement of %s for %s. The portfolio matches it.", portfolio.getName(), asOf)
            : String.format("Saved the holdings statement of %s for %s. %d difference(s) are listed under Reconciliation. "
                + "Nothing in the ledger was changed.", portfolio.getName(), asOf, differences);
        log.info("User {}: {}", userId, summary);
        return build(portfolio, asOf, lines, summary);
    }

    private Preview build(Portfolio portfolio, LocalDate asOf, List<BrokerStatementDiffService.Line> lines, String summary) {
        BigDecimal appTotal = BigDecimal.ZERO, stTotal = BigDecimal.ZERO;
        int matching = 0, duplicates = 0;
        for (BrokerStatementDiffService.Line l : lines) {
            appTotal = appTotal.add(l.getAppInvested());
            stTotal = stTotal.add(l.getStatementInvested());
            if (l.getStatus() == BrokerStatementDiffService.Status.MATCH) matching++;
            if (!l.getDuplicateListings().isEmpty()) duplicates++;
        }
        return Preview.builder().portfolioId(portfolio.getId()).portfolioName(portfolio.getName()).asOf(asOf)
            .lines(lines)
            .appInvested(appTotal.setScale(2, RoundingMode.HALF_UP))
            .statementInvested(stTotal.setScale(2, RoundingMode.HALF_UP))
            .matching(matching).differences(lines.size() - matching).duplicateListings(duplicates)
            .summary(summary).build();
    }

    private Portfolio validate(Long userId, Long portfolioId, LocalDate asOf, List<BrokerHoldingsStatement.Row> rows) {
        if (asOf == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give the date the statement was taken.");
        if (asOf.isAfter(LocalDate.now())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The statement date can't be in the future.");
        Portfolio portfolio = portfolioRepo.findByIdAndUserId(portfolioId, userId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Portfolio not found"));
        Set<String> seen = new HashSet<>();
        for (BrokerHoldingsStatement.Row r : rows) {
            if (!seen.add(BrokerStatementDiffService.base(r.symbol()))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, r.symbol() + " is listed twice in the statement.");
            }
        }
        return portfolio;
    }
}
