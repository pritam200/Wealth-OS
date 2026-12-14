package com.marketai.scheduled.controller;

import com.marketai.auth.entity.User;
import com.marketai.scheduled.entity.SipInstallment;
import com.marketai.scheduled.entity.SipMandate;
import com.marketai.scheduled.entity.SipSchedule;
import com.marketai.scheduled.service.SipTrackingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/sips")
@RequiredArgsConstructor
public class SipController {

    private final SipTrackingService sipTrackingService;

    @GetMapping("/mandates")
    public ResponseEntity<List<SipMandate>> listMandates(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(sipTrackingService.listMandates(user.getId()));
    }

    @PostMapping("/mandates")
    public ResponseEntity<SipMandate> createMandate(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody CreateMandateRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sipTrackingService.createMandate(
            user.getId(), req.getBankAccountId(), req.getBankName(), req.getUmrn(),
            req.getMaxAmount(), req.getStartDate(), req.getEndDate()));
    }

    @GetMapping("/schedules")
    public ResponseEntity<List<SipSchedule>> listSchedules(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(sipTrackingService.listSchedules(user.getId()));
    }

    @GetMapping("/schedules/{scheduleId}/installments")
    public ResponseEntity<List<SipInstallment>> listInstallments(
            @AuthenticationPrincipal User user,
            @PathVariable Long scheduleId) {
        return ResponseEntity.ok(sipTrackingService.listInstallments(user.getId(), scheduleId));
    }

    @Data
    public static class CreateMandateRequest {
        private Long bankAccountId;
        private String bankName;
        private String umrn;
        @Positive
        private BigDecimal maxAmount;
        private LocalDate startDate;
        private LocalDate endDate;
    }
}
