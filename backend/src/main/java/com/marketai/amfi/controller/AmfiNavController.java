package com.marketai.amfi.controller;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.mf.dto.MfPerformanceMetrics;
import com.marketai.mf.service.MfPerformanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/mf-nav")
@RequiredArgsConstructor
public class AmfiNavController {

    private final AmfiNavService amfiNavService;

    @Autowired(required = false)
    private MfPerformanceService mfPerformanceService;

    @GetMapping
    public ResponseEntity<AmfiNavResult> lookup(@RequestParam String name) {
        AmfiNavResult result = amfiNavService.findByName(name);
        return result != null ? ResponseEntity.ok(result) : ResponseEntity.notFound().build();
    }

    @GetMapping("/{schemeCode}/performance")
    public ResponseEntity<MfPerformanceMetrics> performance(@PathVariable String schemeCode) {
        if (mfPerformanceService == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(mfPerformanceService.getPerformance(schemeCode));
    }
}
