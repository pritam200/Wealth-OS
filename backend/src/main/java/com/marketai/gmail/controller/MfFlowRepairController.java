package com.marketai.gmail.controller;

import com.marketai.auth.entity.User;
import com.marketai.gmail.service.MfFlowRepairService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * Repair of mutual fund redemptions and SIP debits the portfolio never booked. The GET is the dry
 * run: it reads only. The POST writes, and only when {@code app.mf.repair.allow-apply} is on.
 */
@RestController
@RequestMapping("/api/mf/repair")
@RequiredArgsConstructor
public class MfFlowRepairController {

    private final MfFlowRepairService service;

    @GetMapping("/dry-run")
    public ResponseEntity<MfFlowRepairService.Report> dryRun(
            @AuthenticationPrincipal User user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sipFrom) {
        return ResponseEntity.ok(service.dryRun(user, MfFlowRepairService.Options.from(sipFrom)));
    }

    @PostMapping("/apply")
    public ResponseEntity<MfFlowRepairService.Report> apply(
            @AuthenticationPrincipal User user,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sipFrom) {
        return ResponseEntity.ok(service.apply(user, MfFlowRepairService.Options.from(sipFrom)));
    }
}
