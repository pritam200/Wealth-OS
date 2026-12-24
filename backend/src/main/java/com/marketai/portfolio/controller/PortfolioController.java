package com.marketai.portfolio.controller;

import com.marketai.auth.entity.User;
import com.marketai.portfolio.dto.AddHoldingRequest;
import com.marketai.portfolio.dto.PortfolioSummaryDto;
import com.marketai.portfolio.dto.TransactionDto;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.entity.Portfolio;
import com.marketai.portfolio.entity.Transaction;
import com.marketai.portfolio.repository.HoldingRepository;
import com.marketai.portfolio.repository.TransactionRepository;
import com.marketai.portfolio.service.PortfolioService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/portfolios")
@RequiredArgsConstructor
@Tag(name = "Portfolio", description = "Portfolio management and analytics")
public class PortfolioController {

    private final PortfolioService portfolioService;
    private final TransactionRepository transactionRepo;
    private final HoldingRepository holdingRepo;
    private final com.marketai.portfolio.service.PortfolioValuationService valuation;

    /** Optional: annotates holdings with institution-verification status when the data platform is present. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.marketai.dataplatform.service.HoldingVerificationOverlay verification;

    @PostMapping
    @Operation(summary = "Create a new portfolio")
    public ResponseEntity<Portfolio> createPortfolio(
            @AuthenticationPrincipal User user,
            @RequestBody Map<String, String> body) {
        Portfolio p = portfolioService.createPortfolio(
                user.getId(),
                body.getOrDefault("name", "My Portfolio"),
                body.get("description"));
        return ResponseEntity.status(HttpStatus.CREATED).body(p);
    }

    @GetMapping
    @Operation(summary = "List all portfolios for current user")
    public ResponseEntity<List<Portfolio>> getPortfolios(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(portfolioService.getUserPortfolios(user.getId()));
    }

    @GetMapping("/{id}/summary")
    @Operation(summary = "Get full portfolio summary with live prices and P&L")
    public ResponseEntity<PortfolioSummaryDto> getSummary(
            @PathVariable Long id,
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(overlay(user.getId(), portfolioService.getPortfolioSummary(id, user.getId())));
    }

    @GetMapping("/combined-summary")
    @Operation(summary = "One summary across every portfolio the user owns")
    public ResponseEntity<PortfolioSummaryDto> getCombinedSummary(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(overlay(user.getId(), portfolioService.getCombinedSummary(user.getId())));
    }

    /**
     * Time-weighted return across all the user's holdings over the last {@code months} months
     * (1–120): Modified Dietz per calendar month, chained. Annualised only from a year on.
     */
    @GetMapping("/time-weighted-return")
    @Operation(summary = "Time-weighted return of the investments, apart from the timing of deposits")
    public ResponseEntity<com.marketai.portfolio.util.PositionValuation.TimeWeighted> timeWeightedReturn(
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "12") int months) {
        int m = Math.max(1, Math.min(120, months));
        java.time.LocalDate to = java.time.LocalDate.now();
        return ResponseEntity.ok(valuation.timeWeighted(user.getId(), to.minusMonths(m), to));
    }

    @PostMapping("/{id}/holdings")
    @Operation(summary = "Add a holding (buy transaction)")
    public ResponseEntity<Holding> addHolding(
            @PathVariable Long id,
            @AuthenticationPrincipal User user,
            @Valid @RequestBody AddHoldingRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(portfolioService.addHolding(id, user.getId(), request));
    }

    @DeleteMapping("/{portfolioId}/holdings/{holdingId}")
    @Operation(summary = "Remove a holding from portfolio")
    public ResponseEntity<Void> removeHolding(
            @PathVariable Long portfolioId,
            @PathVariable Long holdingId,
            @AuthenticationPrincipal User user) {
        portfolioService.removeHolding(portfolioId, holdingId, user.getId());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{portfolioId}/holdings")
    @Operation(summary = "Bulk-clear holdings by type (stocks | mf | all)")
    public ResponseEntity<Map<String, Integer>> clearHoldings(
            @PathVariable Long portfolioId,
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "all") String type) {
        int removed = portfolioService.clearHoldings(portfolioId, user.getId(), type);
        return ResponseEntity.ok(java.util.Collections.singletonMap("removed", removed));
    }

    @PutMapping("/{portfolioId}/holdings/{holdingId}")
    @Operation(summary = "Correct a holding's quantity, average cost or current price")
    public ResponseEntity<Holding> updateHolding(
            @PathVariable Long portfolioId,
            @PathVariable Long holdingId,
            @AuthenticationPrincipal User user,
            @RequestBody Map<String, Object> body) {
        BigDecimal qty   = body.get("quantity") != null ? new BigDecimal(body.get("quantity").toString()) : null;
        BigDecimal avg   = body.get("averageCost") != null ? new BigDecimal(body.get("averageCost").toString()) : null;
        BigDecimal price = body.get("currentPrice") != null ? new BigDecimal(body.get("currentPrice").toString()) : null;
        BigDecimal inv   = body.get("investedAmount") != null ? new BigDecimal(body.get("investedAmount").toString()) : null;
        String broker    = body.get("broker") != null ? body.get("broker").toString() : null;
        String folio     = body.get("folio") != null ? body.get("folio").toString() : null;
        java.time.LocalDate buyDate = body.get("buyDate") != null ? java.time.LocalDate.parse(body.get("buyDate").toString()) : null;
        BigDecimal xirr  = body.get("xirr") != null ? new BigDecimal(body.get("xirr").toString()) : null;
        return ResponseEntity.ok(portfolioService.updateHolding(portfolioId, holdingId, user.getId(), qty, avg, price, inv, broker, folio, buyDate, xirr));
    }

    @PostMapping("/recalculate")
    @Operation(summary = "Force refresh all holding prices and recalculate portfolio metrics")
    public ResponseEntity<Map<String, Object>> recalculate(@AuthenticationPrincipal User user) {
        // Report what actually happened. A flat "recalculated" was returned even when every
        // quote request failed, so a user whose prices were all stale was told they were fresh.
        PortfolioService.RefreshOutcome outcome = portfolioService.refreshAllPrices(user.getId());
        Map<String, Object> resp = new java.util.HashMap<>();
        resp.put("status", outcome.completelyFailed() ? "no-prices-available" : "recalculated");
        resp.put("symbolsAttempted", outcome.attempted());
        resp.put("pricesUpdated", outcome.updated());
        return ResponseEntity.ok(resp);
    }

    @GetMapping("/integrity-check")
    @Operation(summary = "Audit all holdings for unverifiable names, duplicate folios, duplicate display names, and duplicate symbols across portfolios")
    public ResponseEntity<com.marketai.portfolio.dto.IntegrityReportDto> integrityCheck(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(portfolioService.checkIntegrity(user.getId()));
    }

    @PostMapping("/merge-duplicate-symbols")
    @Operation(summary = "Safely merges holdings that hold the exact same symbol across more than one portfolio (e.g. from the portfolio-fragmentation bug) into one, combining quantity/average cost and re-parenting every transaction — never touches holdings with merely similar names")
    public ResponseEntity<com.marketai.portfolio.dto.MergeSummaryDto> mergeDuplicateSymbols(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(portfolioService.mergeDuplicateSymbols(user.getId()));
    }

    @PostMapping("/fix-mismatched-tickers")
    @Operation(summary = "Auto-fixes holdings recorded under a wrong/truncated ticker (e.g. ATHER.NS) that never received a live quote and confidently resolve to a different symbol you already hold (e.g. ATHERENERG.NS) — renames and merges. Never touches a symbol that resolves to nothing (see integrity-check's UNVERIFIABLE_SYMBOL, which stays a manual review).")
    public ResponseEntity<com.marketai.portfolio.dto.MergeSummaryDto> fixMismatchedTickers(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(portfolioService.fixMismatchedTickers(user.getId()));
    }

    @PostMapping("/rebuild")
    @Operation(summary = "Rebuild all holdings from transaction history — fixes quantity/avg cost mismatches and removes fully-sold stocks")
    public ResponseEntity<Map<String, Object>> rebuild(@AuthenticationPrincipal User user) {
        int fixed = portfolioService.rebuildHoldingsFromTransactions(user.getId());
        PortfolioService.RefreshOutcome outcome = portfolioService.refreshAllPrices(user.getId());
        Map<String, Object> resp = new java.util.HashMap<>();
        resp.put("status", "rebuilt");
        resp.put("holdingsFixed", fixed);
        resp.put("symbolsAttempted", outcome.attempted());
        resp.put("pricesUpdated", outcome.updated());
        return ResponseEntity.ok(resp);
    }

    @PostMapping("/{portfolioId}/holdings/{holdingId}/sell")
    @Operation(summary = "Sell some or all of a holding")
    public ResponseEntity<Void> sellHolding(
            @PathVariable Long portfolioId,
            @PathVariable Long holdingId,
            @AuthenticationPrincipal User user,
            @RequestBody Map<String, Object> body) {
        BigDecimal qty   = new BigDecimal(body.get("quantity").toString());
        BigDecimal price = new BigDecimal(body.get("salePrice").toString());
        java.time.LocalDate date = body.get("tradeDate") != null && !body.get("tradeDate").toString().isBlank()
            ? java.time.LocalDate.parse(body.get("tradeDate").toString()) : null;
        BigDecimal charges = body.get("charges") != null && !body.get("charges").toString().isBlank()
            ? new BigDecimal(body.get("charges").toString()) : BigDecimal.ZERO;
        String redemptionType = body.get("redemptionType") != null ? body.get("redemptionType").toString() : "REDEMPTION";
        String switchGroup = body.get("switchGroup") != null ? body.get("switchGroup").toString() : null;
        Long payoutBankAccountId = body.get("payoutBankAccountId") != null && !body.get("payoutBankAccountId").toString().isBlank()
            ? Long.valueOf(body.get("payoutBankAccountId").toString()) : null;
        portfolioService.sellHolding(portfolioId, holdingId, user.getId(), qty, price, date,
            com.marketai.common.ledger.Provenance.manual(), charges, redemptionType, switchGroup, payoutBankAccountId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{portfolioId}/holdings/{holdingId}/transfer")
    @Operation(summary = "Tax-neutral transfer of shares/units to another portfolio owned by the user")
    public ResponseEntity<Holding> transferHolding(
            @PathVariable Long portfolioId,
            @PathVariable Long holdingId,
            @AuthenticationPrincipal User user,
            @RequestBody Map<String, Object> body) {
        if (body.get("toPortfolioId") == null || body.get("quantity") == null) {
            throw new IllegalArgumentException("toPortfolioId and quantity are required.");
        }
        Long toPortfolioId = Long.valueOf(body.get("toPortfolioId").toString());
        BigDecimal qty = new BigDecimal(body.get("quantity").toString());
        java.time.LocalDate date = body.get("transferDate") != null && !body.get("transferDate").toString().isBlank()
            ? java.time.LocalDate.parse(body.get("transferDate").toString()) : null;
        return ResponseEntity.ok(portfolioService.transferHolding(
            portfolioId, toPortfolioId, holdingId, user.getId(), qty, date,
            com.marketai.common.ledger.Provenance.manual()));
    }

    @PostMapping("/{portfolioId}/corporate-actions/demerger")
    @Operation(summary = "Record a tax-neutral demerger with statutory cost apportionment (s.49(2C)/(2D))")
    public ResponseEntity<PortfolioService.CorporateActionResult> recordDemerger(
            @PathVariable Long portfolioId,
            @AuthenticationPrincipal User user,
            @RequestBody Map<String, Object> body) {
        portfolioService.getPortfolioSummary(portfolioId, user.getId());
        String symbol = body.get("symbol") != null ? body.get("symbol").toString() : null;
        String newSymbol = body.get("newSymbol") != null ? body.get("newSymbol").toString() : null;
        BigDecimal ratioFrom = body.get("ratioFrom") != null ? new BigDecimal(body.get("ratioFrom").toString()) : null;
        BigDecimal ratioTo = body.get("ratioTo") != null ? new BigDecimal(body.get("ratioTo").toString()) : null;
        BigDecimal costShare = body.get("costApportionmentShare") != null
            ? new BigDecimal(body.get("costApportionmentShare").toString()) : null;
        java.time.LocalDate effectiveDate = body.get("effectiveDate") != null && !body.get("effectiveDate").toString().isBlank()
            ? java.time.LocalDate.parse(body.get("effectiveDate").toString()) : null;
        return ResponseEntity.ok(portfolioService.recordDemerger(
            portfolioId, symbol, newSymbol, ratioFrom, ratioTo, costShare, effectiveDate,
            com.marketai.common.ledger.Provenance.manual()));
    }

    @GetMapping("/{portfolioId}/holdings/{holdingId}/transactions")
    @Operation(summary = "Get full transaction history for a holding")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<List<TransactionDto>> getTransactions(
            @PathVariable Long portfolioId,
            @PathVariable Long holdingId,
            @AuthenticationPrincipal User user) {
        Holding h = holdingRepo.findById(holdingId).orElse(null);
        if (h == null || !h.getPortfolio().getUser().getId().equals(user.getId())
                || !h.getPortfolio().getId().equals(portfolioId)) {
            return ResponseEntity.notFound().build();
        }
        List<Transaction> txns = transactionRepo.findByHoldingIdOrderByTransactionDateDesc(holdingId);
        List<TransactionDto> dtos = txns.stream().map(t -> toDto(t, h)).collect(java.util.stream.Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    @GetMapping("/mf-transactions")
    @Operation(summary = "Recent mutual fund transactions across all portfolios")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<List<TransactionDto>> recentMfTransactions(
            @AuthenticationPrincipal User user,
            @RequestParam(defaultValue = "7") int days) {
        int safeDays = Math.min(Math.max(days, 1), 365);
        java.time.LocalDate since = java.time.LocalDate.now().minusDays(safeDays);
        List<Transaction> txns = transactionRepo.findRecentMfTransactions(user.getId(), since);
        List<TransactionDto> dtos = txns.stream().map(t -> {
            Holding h = t.getHolding();
            return toDto(t, h);
        }).collect(java.util.stream.Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    private TransactionDto toDto(Transaction t, Holding h) {
        return TransactionDto.builder()
                .id(t.getId())
                .holdingId(h.getId())
                .symbol(h.getSymbol())
                .fundName(h.getName())
                .type(t.getType().name())
                .quantity(t.getQuantity())
                .price(t.getPrice())
                .totalAmount(t.getTotalAmount())
                .charges(t.getCharges())
                .transactionDate(t.getTransactionDate())
                .notes(t.getNotes())
                .broker(h.getBroker())
                .folio(h.getFolio())
                .createdAt(t.getCreatedAt())
                .build();
    }

    private PortfolioSummaryDto overlay(Long userId, PortfolioSummaryDto dto) {
        if (verification != null && dto != null) verification.annotate(userId, dto.getHoldings());
        return dto;
    }
}
