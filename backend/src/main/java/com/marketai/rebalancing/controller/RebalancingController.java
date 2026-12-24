package com.marketai.rebalancing.controller;

import com.marketai.auth.entity.User;
import com.marketai.rebalancing.dto.RebalancingSuggestionsResponse;
import com.marketai.rebalancing.service.RebalancingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/rebalancing")
@RequiredArgsConstructor
@Tag(name = "Rebalancing", description = "Read-only current-allocation and concentration-risk report")
public class RebalancingController {

    private final RebalancingService rebalancingService;
    private final com.marketai.common.cache.PageCaches caches;
    private final com.marketai.rebalancing.service.TargetAllocationService targetAllocation;

    @GetMapping("/suggestions")
    @Operation(summary = "Current asset-class/sector allocation, concentration flags, and read-only "
        + "trim suggestions with real tax-lot-based tax impact — never an executed trade, never a "
        + "target-allocation model")
    public ResponseEntity<RebalancingSuggestionsResponse> suggestions(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(caches.<RebalancingSuggestionsResponse>of("rebalancing", java.time.Duration.ofMinutes(10), false)
            .get(user.getId(), () -> rebalancingService.build(user.getId())));
    }

    @GetMapping("/targets")
    @Operation(summary = "The user's target asset mix (percentages by class)")
    public ResponseEntity<java.util.Map<com.marketai.rebalancing.service.AllocationPlanner.AssetClass, java.math.BigDecimal>> targets(
            @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(targetAllocation.targets(user.getId()));
    }

    @org.springframework.web.bind.annotation.PutMapping("/targets")
    @Operation(summary = "Replace the target asset mix; percentages must add up to 100")
    public ResponseEntity<java.util.Map<com.marketai.rebalancing.service.AllocationPlanner.AssetClass, java.math.BigDecimal>> saveTargets(
            @AuthenticationPrincipal User user,
            @org.springframework.web.bind.annotation.RequestBody java.util.Map<String, java.math.BigDecimal> body) {
        return ResponseEntity.ok(targetAllocation.saveTargets(user.getId(), body));
    }

    @GetMapping("/plan")
    @Operation(summary = "Drift from the target mix (5/25 bands), how new money would close it, and tax-costed "
        + "sales as the alternative — read-only, never an executed trade")
    public ResponseEntity<com.marketai.rebalancing.dto.AllocationPlanResponse> plan(
            @AuthenticationPrincipal User user,
            @org.springframework.web.bind.annotation.RequestParam(required = false) java.math.BigDecimal newMoney) {
        return ResponseEntity.ok(targetAllocation.plan(user.getId(), newMoney));
    }
}
