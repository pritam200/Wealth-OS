package com.marketai.gmail.controller;

import com.marketai.auth.entity.User;
import com.marketai.gmail.service.ReviewReevaluationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Re-evaluates the review queue on demand: every open item goes through today's readers and policies
 * using stored data only (no Gmail call, no model call). The report says how many items were settled,
 * by which route, and exactly what remains.
 */
@RestController
@RequestMapping("/api/review/reevaluate")
@RequiredArgsConstructor
public class ReviewReevaluationController {

    private final ReviewReevaluationService service;

    @PostMapping
    public ResponseEntity<ReviewReevaluationService.Report> run(@AuthenticationPrincipal User user,
                                                                @RequestParam(defaultValue = "true") boolean force) {
        return ResponseEntity.ok(service.reevaluate(user, force));
    }

    @GetMapping("/status")
    public ResponseEntity<ReviewReevaluationService.Report> status(@AuthenticationPrincipal User user) {
        return service.lastReport(user.getId()).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }
}
