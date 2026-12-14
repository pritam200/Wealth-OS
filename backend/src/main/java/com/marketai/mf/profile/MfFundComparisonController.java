package com.marketai.mf.profile;

import com.marketai.auth.entity.User;
import com.marketai.auth.service.AdminAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/mf-nav")
@RequiredArgsConstructor
public class MfFundComparisonController {

    private final MfFundComparisonService comparisonService;
    private final AdminAccess adminAccess;

    @GetMapping("/{schemeCode}/comparison")
    public ResponseEntity<FundComparison> comparison(@PathVariable String schemeCode) {
        return ResponseEntity.ok(comparisonService.compare(schemeCode));
    }

    /** Factsheet facts for a scheme: expense ratio and benchmark. Shared by every user, so administrators only. */
    @PutMapping("/{schemeCode}/profile")
    public ResponseEntity<FundComparison> saveProfile(@AuthenticationPrincipal User user,
                                                      @PathVariable String schemeCode,
                                                      @RequestBody @jakarta.validation.Valid SchemeProfileUpdate update) {
        adminAccess.require(user);
        return ResponseEntity.ok(comparisonService.saveProfile(schemeCode, update));
    }
}
