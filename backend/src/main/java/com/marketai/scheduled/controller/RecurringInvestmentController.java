package com.marketai.scheduled.controller;

import com.marketai.auth.entity.User;
import com.marketai.scheduled.dto.RecurringInvestmentRequest;
import com.marketai.scheduled.dto.RecurringInvestmentResponse;
import com.marketai.scheduled.dto.RecurringInvestmentUpdateRequest;
import com.marketai.scheduled.service.RecurringInvestmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/recurring-investments")
@RequiredArgsConstructor
public class RecurringInvestmentController {

    private final RecurringInvestmentService service;

    @GetMapping
    public ResponseEntity<List<RecurringInvestmentResponse>> list(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(service.list(user.getId()));
    }

    @PostMapping
    public ResponseEntity<RecurringInvestmentResponse> add(
            @AuthenticationPrincipal User user, @Valid @RequestBody RecurringInvestmentRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.add(user.getId(), req));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<RecurringInvestmentResponse> update(
            @AuthenticationPrincipal User user, @PathVariable Long id,
            @Valid @RequestBody RecurringInvestmentUpdateRequest req) {
        return ResponseEntity.ok(service.update(user.getId(), id, req));
    }

    /** Records that one instalment's debit failed, so it reads FAILED (with the reason), not MISSED. */
    @PostMapping("/{id}/failed-installments")
    public ResponseEntity<RecurringInvestmentResponse> markFailed(
            @AuthenticationPrincipal User user, @PathVariable Long id,
            @RequestBody java.util.Map<String, String> body) {
        java.time.LocalDate due;
        try {
            due = java.time.LocalDate.parse(body.getOrDefault("dueDate", ""));
        } catch (java.time.format.DateTimeParseException e) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "dueDate must be YYYY-MM-DD");
        }
        return ResponseEntity.ok(service.markInstallmentFailed(user.getId(), id, due, body.get("reason")));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal User user, @PathVariable Long id) {
        service.delete(user.getId(), id);
        return ResponseEntity.noContent().build();
    }
}
