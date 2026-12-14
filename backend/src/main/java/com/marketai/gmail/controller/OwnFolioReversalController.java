package com.marketai.gmail.controller;

import com.marketai.auth.entity.User;
import com.marketai.gmail.service.OwnFolioReversalPlanner;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reversal of a folio suffix removed from {@code app.mf.own-folio-suffixes}. GET is a read-only
 * dry run; POST executes idempotently only when {@code app.mf.repair.allow-apply=true} AND the
 * suffix is no longer configured in {@code app.mf.own-folio-suffixes}.
 */
@RestController
@RequestMapping("/api/mf/repair/own-folio-reversal")
@RequiredArgsConstructor
public class OwnFolioReversalController {

    private final OwnFolioReversalPlanner planner;

    @GetMapping("/dry-run")
    public ResponseEntity<OwnFolioReversalPlanner.Plan> dryRun(@AuthenticationPrincipal User user, @RequestParam String suffix) {
        return ResponseEntity.ok(planner.dryRun(user.getId(), suffix));
    }

    @PostMapping("/apply")
    public ResponseEntity<OwnFolioReversalPlanner.Plan> apply(@AuthenticationPrincipal User user, @RequestParam String suffix) {
        return ResponseEntity.ok(planner.apply(user.getId(), suffix));
    }
}
