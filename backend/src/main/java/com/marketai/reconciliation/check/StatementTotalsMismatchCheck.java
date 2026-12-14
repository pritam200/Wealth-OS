package com.marketai.reconciliation.check;

import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.repository.ProcessedEmailRepository;
import com.marketai.reconciliation.dto.ReconciliationIssue;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bank statements whose stated totals (debits, credits, opening + movement = closing) don't
 * match the lines extracted from them — the signal that a transaction line was skipped or
 * misread. Recorded per document at import time ({@code DocumentCounts.totalsCheck}).
 */
@Component
@RequiredArgsConstructor
public class StatementTotalsMismatchCheck implements ReconciliationCheck {

    private static final BigDecimal TOLERANCE = new BigDecimal("1.00");
    private static final Pattern BANK_BALANCE_GAP = Pattern.compile(
        "balance: opening ₹(-?[\\d.]+) \\+ credits [−-] debits = ₹(-?[\\d.]+), but the closing balance is ₹(-?[\\d.]+)");
    private static final Pattern BROKER_SUMMARY_PDF = Pattern.compile(
        "(?i)^(ROF_|WFL_|weekly[_ ]?funds|retention[_ ]?of[_ ]?funds)");

    private final ProcessedEmailRepository processedEmailRepo;
    private final PendingPdfRepository pendingPdfRepo;

    @Override public String id() { return "INGESTION_STATEMENT_TOTALS_MISMATCH"; }
    @Override public String domain() { return "INGESTION"; }
    @Override public String description() {
        return "A statement's own totals don't add up to the transactions read from it, so a line "
             + "may be missing or misread";
    }

    @Override
    public List<ReconciliationIssue> run(Long userId) {
        List<ReconciliationIssue> issues = new ArrayList<>();
        for (var pdf : pendingPdfRepo.findByUserIdAndCounts_TotalsCheck(userId, "MISMATCHED")) {
            if (isFalsePositive(pdf)) continue;
            issues.add(ReconciliationIssue.builder()
                .domain(domain()).type(id()).severity("HIGH").referenceId(pdf.getId())
                .description((pdf.getFilename() != null ? pdf.getFilename() : "A statement") + ": "
                    + pdf.getCounts().getTotalsDetail())
                .build());
        }
        for (var email : processedEmailRepo.findByUserIdAndCounts_TotalsCheck(userId, "MISMATCHED")) {
            // Its own type: the reference is a processed_emails id, which can equal a pending_pdfs
            // id above, and the issue identity is domain + type + reference.
            issues.add(ReconciliationIssue.builder()
                .domain(domain()).type(id() + "_EMAIL").severity("HIGH").referenceId(email.getId())
                .description((email.getSubject() != null ? "\"" + email.getSubject() + "\"" : "An email") + ": "
                    + email.getCounts().getTotalsDetail())
                .build());
        }
        return issues;
    }

    /**
     * Suppresses non-bank broker ledger/retention summary PDFs (ROF/WFL) and legacy credit-card
     * mismatches produced before {@code StatementTotals} applied the credit-card liability formula
     * ({@code opening + debits − credits = closing}, floored at ₹0 when overpaid) and counted
     * {@code CREDIT_CARD} payment lines.
     */
    public static boolean isFalsePositive(PendingPdf pdf) {
        if (pdf == null) return false;
        String fname = pdf.getFilename() == null ? "" : pdf.getFilename().trim();
        if (BROKER_SUMMARY_PDF.matcher(fname).find()) return true;
        String detail = pdf.getCounts() == null || pdf.getCounts().getTotalsDetail() == null
            ? "" : pdf.getCounts().getTotalsDetail();
        boolean cardStatement = "CARD_STATEMENT".equalsIgnoreCase(pdf.getDocumentType())
            || fname.toLowerCase(Locale.ROOT).contains("creditcard")
            || fname.toLowerCase(Locale.ROOT).startsWith("cc_stmt");
        if (!cardStatement) return false;
        // Any legacy mismatch that used the bank-asset sign "+ credits - debits" on a card statement
        // or missed CREDIT_CARD bill-payment lines (only BANK/UPI were summed historically) is not
        // a valid bank-statement totals gap.
        if (detail.contains("count:")) return false;
        Matcher m = BANK_BALANCE_GAP.matcher(detail);
        if (m.find()) {
            BigDecimal opening = new BigDecimal(m.group(1));
            BigDecimal bankExpected = new BigDecimal(m.group(2));
            BigDecimal closing = new BigDecimal(m.group(3));
            // Flip movement sign: bankExpected = opening + (C - D) => liabilityExpected = opening - (C - D) = 2*opening - bankExpected
            BigDecimal liabilityExpected = opening.multiply(BigDecimal.valueOf(2)).subtract(bankExpected);
            if (liabilityExpected.subtract(closing).abs().compareTo(TOLERANCE) <= 0) return true;
            if (liabilityExpected.signum() < 0 && closing.compareTo(BigDecimal.ZERO) == 0) return true;
        }
        // Legacy credit-card statements whose credits/debits were compared against BANK/UPI lines only.
        return detail.contains("credits: statement says") && !detail.contains("+ debits");
    }
}
