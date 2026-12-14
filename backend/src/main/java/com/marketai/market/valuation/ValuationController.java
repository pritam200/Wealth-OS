package com.marketai.market.valuation;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/market")
@RequiredArgsConstructor
public class ValuationController {

    private final ValuationBandService valuationBandService;

    @GetMapping("/valuation/{symbol}")
    public ResponseEntity<StockValuation> valuation(@PathVariable String symbol) {
        return ResponseEntity.ok(valuationBandService.valuation(symbol));
    }
}
