package com.marketai.charges.api;

import com.marketai.auth.entity.User;
import com.marketai.charges.api.ChargeDtos.*;
import com.marketai.charges.domain.ChargeCategory;
import com.marketai.charges.domain.ChargeFlag;
import com.marketai.charges.domain.ChargeStatus;
import com.marketai.charges.service.ChargeDetectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Bank and institution charges found in the signed-in user's own records. */
@RestController
@RequestMapping("/api/charges")
@RequiredArgsConstructor
public class ChargeController {

    private final ChargeDetectionService service;

    @GetMapping
    public ChargePage list(@AuthenticationPrincipal User user,
                           @RequestParam(required = false) String bank,
                           @RequestParam(required = false) String account,
                           @RequestParam(required = false) ChargeCategory category,
                           @RequestParam(required = false) Integer month,
                           @RequestParam(required = false) Integer year,
                           @RequestParam(required = false) ChargeFlag flag,
                           @RequestParam(required = false) ChargeStatus status,
                           @RequestParam(required = false) Boolean possibleOnly,
                           @RequestParam(required = false) String q,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "100") int size) {
        service.ensureFresh(user.getId());
        return service.list(user.getId(),
            new ChargeDetectionService.Filter(bank, account, category, month, year, flag, status, possibleOnly, q), page, size);
    }

    @GetMapping("/summary")
    public Summary summary(@AuthenticationPrincipal User user, @RequestParam(required = false) Integer year) {
        service.ensureFresh(user.getId());
        return service.summary(user.getId(), year);
    }

    /** Re-reads the user's records. Charges are derived data, so this is always safe to repeat. */
    @PostMapping("/refresh")
    public RefreshResult refresh(@AuthenticationPrincipal User user) {
        return service.refresh(user.getId());
    }

    /** The user says a possible (or detected) charge is a real one. The same wording is treated alike from then on. */
    @PostMapping("/{id}/confirm")
    public ChargeDto confirm(@AuthenticationPrincipal User user, @PathVariable Long id,
                             @RequestBody(required = false) DecisionRequest body) {
        return service.decide(user.getId(), id, true, body == null || body.applyToSimilar() == null || body.applyToSimilar());
    }

    /** The user says this is not a bank charge. It stops counting, and so do charges with the same wording. */
    @PostMapping("/{id}/reject")
    public ChargeDto reject(@AuthenticationPrincipal User user, @PathVariable Long id,
                            @RequestBody(required = false) DecisionRequest body) {
        return service.decide(user.getId(), id, false, body == null || body.applyToSimilar() == null || body.applyToSimilar());
    }
}
