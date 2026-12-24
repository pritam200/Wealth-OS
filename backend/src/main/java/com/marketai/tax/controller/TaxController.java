package com.marketai.tax.controller;

import com.marketai.auth.entity.User;
import com.marketai.tax.dto.CapitalGainsExportRow;
import com.marketai.tax.dto.TaxResponse;
import com.marketai.tax.lot.IncomeTaxSurcharge;
import com.marketai.tax.service.TaxService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/tax")
@RequiredArgsConstructor
public class TaxController {

    private final TaxService service;
    private final com.marketai.tax.service.TaxDeferralService deferral;

    /** Short-term lots in profit that turn long-term within {@code withinDays} (default 90, max 365). */
    @GetMapping("/deferral")
    public ResponseEntity<com.marketai.tax.service.TaxDeferralService.Response> deferral(
            @AuthenticationPrincipal User user, @RequestParam(required = false) Integer withinDays) {
        return ResponseEntity.ok(deferral.candidates(user.getId(), withinDays));
    }

    @GetMapping("/summary")
    public ResponseEntity<TaxResponse> summary(@AuthenticationPrincipal User user,
                                               @RequestParam(required = false) Integer fyStartYear,
                                               @RequestParam(required = false) java.math.BigDecimal totalIncome,
                                               @RequestParam(required = false) String regime) {
        IncomeTaxSurcharge.Regime r = "OLD".equalsIgnoreCase(regime)
            ? IncomeTaxSurcharge.Regime.OLD : IncomeTaxSurcharge.Regime.NEW;
        return ResponseEntity.ok(service.summary(user.getId(), fyStartYear, totalIncome, r));
    }

    /**
     * Read-only capital-gains dump for ClearTax/Quicko-style ITR-filing tools — a correctly
     * formatted export of numbers already computed by {@link TaxService}, not a filer. See
     * {@link TaxService#capitalGainsExport} for what's in/out of scope.
     */
    @GetMapping("/export")
    public ResponseEntity<?> export(@AuthenticationPrincipal User user,
                                    @RequestParam(required = false) String financialYear,
                                    @RequestParam(defaultValue = "csv") String format) {
        Integer fyStartYear = parseFyStartYear(financialYear);
        List<CapitalGainsExportRow> rows = service.capitalGainsExport(user.getId(), fyStartYear);

        if ("json".equalsIgnoreCase(format)) {
            return ResponseEntity.ok(rows);
        }

        byte[] csv = toCsv(rows).getBytes(StandardCharsets.UTF_8);
        String filename = "capital-gains-" + (financialYear != null ? financialYear : "current") + ".csv";
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/csv"))
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(filename).build().toString())
            .body(csv);
    }

    /** Accepts "2025-26" (the FY label format used across the app) or a bare start year. */
    private Integer parseFyStartYear(String financialYear) {
        if (financialYear == null || financialYear.isBlank()) return null;
        String startPart = financialYear.split("-")[0].trim();
        return Integer.parseInt(startPart);
    }

    private String toCsv(List<CapitalGainsExportRow> rows) {
        StringBuilder sb = new StringBuilder(
            "Asset Symbol,Asset Name,ISIN,Acquisition Date,Sale Date,Quantity,"
                + "Acquisition Value,Sale Value,Gain Type,Gain/Loss,Exemption Applied\n");
        for (CapitalGainsExportRow r : rows) {
            sb.append(csvField(r.assetSymbol())).append(',')
                .append(csvField(r.assetName())).append(',')
                .append(csvField(r.isin())).append(',')
                .append(csvField(r.acquisitionDate())).append(',')
                .append(csvField(r.saleDate())).append(',')
                .append(csvField(r.quantity())).append(',')
                .append(csvField(r.acquisitionValue())).append(',')
                .append(csvField(r.saleValue())).append(',')
                .append(csvField(r.gainType())).append(',')
                .append(csvField(r.gainOrLoss())).append(',')
                .append(csvField(r.exemptionApplied())).append('\n');
        }
        return sb.toString();
    }

    /**
     * Names in this export come from extracted email/statement text, so they are untrusted. A
     * cell starting with = + - @ (or tab/CR) is run as a formula by Excel and Sheets, so text
     * cells get a leading apostrophe; numbers and dates are written as-is so they stay numeric.
     * Line breaks are quoted, or they would split one disposal across two rows.
     */
    static String csvField(Object value) {
        if (value == null) return "";
        String s = value.toString();
        if (value instanceof CharSequence && !s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
            s = "'" + s;
        }
        return (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r"))
            ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
