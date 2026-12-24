package com.marketai.mf.terms;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.mf.overlap.SchemePortfolioService;
import com.marketai.ports.FundTerms;
import com.marketai.fundtax.FundTaxRules;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Exit loads and tax types the user entered per scheme, joined with the scheme's AMFI category. */
@Service
@RequiredArgsConstructor
public class SchemeTermsService implements FundTerms {

    static final int MAX_EXIT_LOAD_DAYS = 1095;
    static final BigDecimal MAX_EXIT_LOAD_PERCENT = new BigDecimal("10");

    private final SchemeTermsRepository repo;
    private final AmfiNavService amfi;
    private final SchemePortfolioService schemes;

    public record Update(Integer exitLoadDays, BigDecimal exitLoadPercent, String taxTreatment, String source) {}

    /**
     * @param taxTreatment        the type used for tax: entered, else derived from the AMFI category
     * @param taxTreatmentEntered whether {@code taxTreatment} was entered by the user
     */
    public record View(String schemeCode, String schemeName, String amfiCategory,
                       Integer exitLoadDays, BigDecimal exitLoadPercent, String exitLoad,
                       String taxTreatment, boolean taxTreatmentEntered, String taxBasis,
                       String source, LocalDateTime updatedAt) {}

    @Override
    public Terms terms(Long userId, String schemeCode, String isin) {
        AmfiNavResult scheme = lookup(schemeCode, isin);
        String code = schemeCode != null && !schemeCode.isBlank() ? schemeCode.trim()
            : scheme != null ? scheme.getSchemeCode() : null;
        if (code == null) return Terms.unknown(null);
        SchemeTerms t = userId == null ? null : repo.findByUserIdAndSchemeCode(userId, code).orElse(null);
        return new Terms(code, scheme != null ? scheme.getCategory() : null,
            t != null && t.getExitLoadDays() != null ? new ExitLoad(t.getExitLoadDays(), t.getExitLoadRate()) : null,
            t != null ? t.getTaxTreatment() : null,
            t != null ? t.getSource() : null);
    }

    public View view(Long userId, String schemeCode) {
        AmfiNavResult scheme = lookup(schemeCode, null);
        SchemeTerms t = repo.findByUserIdAndSchemeCode(userId, schemeCode).orElse(null);
        String category = scheme != null ? scheme.getCategory() : null;
        FundTaxRules.Classification c = FundTaxRules.classify(category, t != null ? t.getTaxTreatment() : null, LocalDate.now());
        ExitLoad load = t != null && t.getExitLoadDays() != null ? new ExitLoad(t.getExitLoadDays(), t.getExitLoadRate()) : null;
        return new View(schemeCode, scheme != null ? scheme.getSchemeName() : null, category,
            load != null ? load.days() : null,
            load != null && load.rate() != null ? load.rate().movePointRight(2).stripTrailingZeros() : null,
            load != null ? load.describe() : "Not entered — check the scheme's SID or factsheet",
            c.treatment().name(), t != null && t.getTaxTreatment() != null, c.basis(),
            t != null ? t.getSource() : null, t != null ? t.getUpdatedAt() : null);
    }

    /** Every fund the user holds, whether or not its terms have been entered. */
    public List<View> held(Long userId) {
        List<View> out = new ArrayList<>();
        for (String code : schemes.heldSchemeCodes(userId)) out.add(view(userId, code));
        return out;
    }

    @Transactional
    public View save(Long userId, String schemeCode, Update u) {
        if (schemeCode == null || schemeCode.isBlank() || schemeCode.length() > 20) throw bad("A scheme code is required.");
        if (u == null || u.source() == null || u.source().isBlank()) {
            throw bad("Say where these terms come from (for example the SID or factsheet and its date).");
        }
        if (u.source().length() > 300) throw bad("The source is longer than 300 characters.");
        boolean loadGiven = u.exitLoadDays() != null || u.exitLoadPercent() != null;
        if (loadGiven) {
            if (u.exitLoadDays() == null || u.exitLoadPercent() == null) throw bad("Give both the exit-load days and the rate (0 and 0 for none).");
            if (u.exitLoadDays() < 0 || u.exitLoadDays() > MAX_EXIT_LOAD_DAYS) throw bad("Exit-load days must be between 0 and " + MAX_EXIT_LOAD_DAYS + ".");
            if (u.exitLoadPercent().signum() < 0 || u.exitLoadPercent().compareTo(MAX_EXIT_LOAD_PERCENT) > 0) {
                throw bad("The exit-load rate must be between 0% and " + MAX_EXIT_LOAD_PERCENT + "%.");
            }
        }
        String treatment = null;
        if (u.taxTreatment() != null && !u.taxTreatment().isBlank()) {
            FundTaxRules.Treatment t = FundTaxRules.parse(u.taxTreatment());
            if (t == null || t == FundTaxRules.Treatment.UNKNOWN) throw bad("Tax type must be EQUITY_ORIENTED, SPECIFIED or OTHER.");
            treatment = t.name();
        }
        String code = schemeCode.trim();
        SchemeTerms row = repo.findByUserIdAndSchemeCode(userId, code)
            .orElseGet(() -> SchemeTerms.builder().userId(userId).schemeCode(code).build());
        row.setExitLoadDays(loadGiven ? u.exitLoadDays() : null);
        row.setExitLoadRate(loadGiven ? u.exitLoadPercent().movePointLeft(2).setScale(5, RoundingMode.HALF_UP) : null);
        row.setTaxTreatment(treatment);
        row.setSource(u.source().trim());
        row.setUpdatedAt(LocalDateTime.now());
        repo.save(row);
        return view(userId, code);
    }

    private AmfiNavResult lookup(String schemeCode, String isin) {
        try {
            AmfiNavResult r = schemeCode != null && !schemeCode.isBlank() ? amfi.findByCode(schemeCode.trim()) : null;
            if (r == null && isin != null && !isin.isBlank()) r = amfi.findByIsin(isin.trim());
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }
}
