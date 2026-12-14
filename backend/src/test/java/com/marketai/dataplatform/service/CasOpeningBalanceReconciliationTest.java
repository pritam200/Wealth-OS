package com.marketai.dataplatform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.cas.CasImportService;
import com.marketai.dataplatform.domain.*;
import com.marketai.dataplatform.repo.CanonicalTransactionRepository;
import com.marketai.dataplatform.repo.HoldingSnapshotRepository;
import com.marketai.dataplatform.repo.LedgerIssueRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CasOpeningBalanceReconciliationTest extends DataPlatformTestSupport {

    @Autowired IngestionPipeline pipeline;
    @Autowired HoldingSnapshotRepository snapshots;
    @Autowired CanonicalTransactionRepository canonicalTxns;
    @Autowired LedgerIssueRepository issues;
    @Autowired ObjectMapper mapper;

    @Test
    @DisplayName("CAS opening units are imported as OPENING_BALANCE with acquisitionDateUnknown=true so closing balance reconciles with zero mismatch")
    void openingUnitsPreventFalseHoldingMismatch() {
        CasImportService svc = new CasImportService(pipeline, mapper);
        String cas = String.join("\n",
            "Consolidated Account Statement",
            "01-Jan-2021 To 31-Dec-2022",
            "HDFC Mutual Fund",
            "Folio No: 12345678 / 90   PAN: ABCDE1234F",
            "HDFCTOP-HDFC Top 100 Fund - Direct Plan - Growth (Advisor: DIRECT)  ISIN: INF179K01YZ4(Demat)  Registrar : CAMS",
            "Opening Unit Balance: 10.000",
            "15-Jun-2021  SIP Purchase - Instalment No 1   5,000.00  50.123  99.7500  60.123",
            "20-Jul-2022  Redemption   (2,000.00)  (20.000)  100.00  40.123",
            "Closing Unit Balance: 40.123   NAV on 31-Dec-2022: INR 120.50");

        CasImportService.Summary s = svc.importEmailedText(USER, cas, "My MF").orElseThrow();
        assertThat(s.rows()).isEqualTo(2);

        List<CanonicalTransaction> entries = canonicalTxns.findByUserIdAndStatusIn(USER, List.of(TxnStatus.CONFIRMED));
        assertThat(entries).anyMatch(e -> e.getTransactionType() == TransactionType.OPENING_BALANCE
            && e.isAcquisitionDateUnknown()
            && e.getQuantity().compareTo(new java.math.BigDecimal("10.000")) == 0);

        List<HoldingSnapshot> calc = snapshots.findAll().stream()
            .filter(h -> h.getUserId().equals(USER) && h.getBasis() == BasisType.LEDGER_CALCULATED)
            .toList();
        assertThat(calc).hasSize(1);
        assertThat(calc.get(0).getQuantity()).isEqualByComparingTo("40.123");

        assertThat(issues.findAll().stream()
            .filter(i -> i.getUserId().equals(USER) && i.getType() == IssueType.HOLDING_MISMATCH && i.getStatus().open()))
            .isEmpty();
    }
}
