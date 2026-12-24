package com.marketai.analystreport;

import com.marketai.auth.entity.User;
import com.marketai.decision.service.FundDecisionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/analyst-report")
@RequiredArgsConstructor
public class AnalystReportController {

    private final AnalystReportService reports;

    @GetMapping("/stock/{symbol}")
    public ResponseEntity<AnalystReport> stock(@AuthenticationPrincipal User user,
                                               @PathVariable String symbol,
                                               @RequestParam(required = false) String horizon,
                                               @RequestParam(defaultValue = "false") boolean refresh) {
        return ResponseEntity.ok(reports.stock(user == null ? null : user.getId(), symbol, horizon, refresh));
    }

    @PostMapping("/mf")
    public ResponseEntity<AnalystReport> fund(@AuthenticationPrincipal User user,
                                              @RequestBody FundDecisionService.FundRequest req,
                                              @RequestParam(defaultValue = "false") boolean refresh) {
        return ResponseEntity.ok(reports.fund(user == null ? null : user.getId(), req, refresh));
    }
}
