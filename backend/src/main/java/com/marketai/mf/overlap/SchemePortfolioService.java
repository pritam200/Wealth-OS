package com.marketai.mf.overlap;

import com.marketai.mf.service.MfSchemeLinkService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.recommendation.service.PortfolioContextService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Scheme portfolio disclosures and the holdings overlap computed from them. AMCs publish these
 * monthly in their own spreadsheet layouts and there is no free consolidated feed, so the user
 * imports the file (saved as CSV). Nothing here estimates holdings: a fund without an imported
 * disclosure has no overlap figure, and the answer says so.
 */
@Service
@RequiredArgsConstructor
public class SchemePortfolioService {

    static final Pattern ISIN = Pattern.compile("^IN[A-Z0-9]{9}[0-9]$");
    /** Disclosed weights of one month should sum to about 100% of NAV (equity + debt + cash). */
    static final double MAX_TOTAL_PCT = 105;

    private final SchemePortfolioRepository repo;
    private final OverlapCalculator calculator;
    private final PortfolioContextService portfolioContext;
    private final MfSchemeLinkService schemeLink;

    public record Parsed(List<SchemeHolding> holdings, List<String> skipped, double totalPct, String error) {}

    public record ImportResult(String schemeCode, LocalDate asOf, int imported, List<String> skipped, double totalPct,
                               String error) {}

    public record Disclosure(String schemeCode, LocalDate asOf, String source, List<SchemeHolding> holdings) {}

    /** Overlap of two schemes; {@code status} is OK, STALE or MISSING with {@code message} saying why. */
    public record Pair(String schemeA, String schemeB, String status, String message, OverlapResult result) {}

    public record Matrix(List<String> schemes, List<Pair> pairs, List<String> missingDisclosures, String methodology) {}

    /**
     * Reads a CSV with a header row naming ISIN and "% to NAV" columns (name, industry and
     * quantity optional). Rows without a valid Indian ISIN — cash, TREPS, net receivables — are
     * skipped and listed. Weights must be percentages; a file whose weights look like fractions
     * is rejected rather than rescaled.
     */
    public static Parsed parse(String csv) {
        if (csv == null || csv.isBlank()) return new Parsed(List.of(), List.of(), 0, "The file is empty.");
        String[] lines = csv.replace("\r", "").split("\n");
        int header = -1;
        Map<String, Integer> col = new LinkedHashMap<>();
        for (int i = 0; i < lines.length && header < 0; i++) {
            List<String> cells = split(lines[i]);
            Integer isin = null, pct = null, name = null, ind = null, qty = null;
            for (int c = 0; c < cells.size(); c++) {
                String h = cells.get(c).toLowerCase(Locale.ROOT);
                if (h.contains("isin")) isin = c;
                else if (h.contains("nav") && (h.contains("%") || h.contains("percent") || h.contains("to nav"))) pct = c;
                else if (h.contains("industry") || h.contains("sector") || h.contains("rating")) ind = ind == null ? c : ind;
                else if (h.contains("quantity") || h.equals("qty")) qty = c;
                else if (h.contains("name") || h.contains("instrument") || h.contains("company") || h.contains("security")) name = name == null ? c : name;
            }
            if (isin != null && pct != null) {
                header = i;
                col.put("isin", isin);
                col.put("pct", pct);
                if (name != null) col.put("name", name);
                if (ind != null) col.put("industry", ind);
                if (qty != null) col.put("qty", qty);
            }
        }
        if (header < 0) {
            return new Parsed(List.of(), List.of(), 0, "No header row with an ISIN column and a '% to NAV' column was found.");
        }
        List<SchemeHolding> out = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Map<String, Integer> seen = new LinkedHashMap<>();
        double total = 0;
        for (int i = header + 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> cells = split(lines[i]);
            String isin = cell(cells, col.get("isin")).toUpperCase(Locale.ROOT);
            String name = cell(cells, col.get("name"));
            if (!ISIN.matcher(isin).matches()) {
                if (!name.isBlank() || !isin.isBlank()) skipped.add("Line " + (i + 1) + ": no valid ISIN (" + (name.isBlank() ? isin : name) + ")");
                continue;
            }
            BigDecimal pct = number(cell(cells, col.get("pct")));
            if (pct == null) {
                skipped.add("Line " + (i + 1) + ": '% to NAV' is not a number for " + isin);
                continue;
            }
            if (seen.containsKey(isin)) {
                // Same security in two rows (e.g. two tranches): weights add.
                int idx = seen.get(isin);
                SchemeHolding prev = out.get(idx);
                out.set(idx, new SchemeHolding(isin, prev.instrumentName(), prev.industry(), prev.quantity(), prev.pctToNav().add(pct)));
            } else {
                seen.put(isin, out.size());
                out.add(new SchemeHolding(isin, name.isBlank() ? null : name, blankToNull(cell(cells, col.get("industry"))),
                        number(cell(cells, col.get("qty"))), pct));
            }
            total += pct.doubleValue();
        }
        if (out.isEmpty()) return new Parsed(out, skipped, total, "No rows with a valid ISIN and weight were found.");
        if (total > MAX_TOTAL_PCT) {
            return new Parsed(List.of(), skipped, total, String.format(Locale.ROOT,
                    "Weights add up to %.1f%% of NAV — more than 100%%. The file may contain more than one scheme or month.", total));
        }
        if (total <= 1.5 && out.size() > 5) {
            return new Parsed(List.of(), skipped, total,
                    "Weights add up to only " + String.format(Locale.ROOT, "%.2f", total) + " — they look like fractions, not percentages. Export '% to NAV' as percentages.");
        }
        return new Parsed(out, skipped, total, null);
    }

    @Transactional
    public ImportResult importDisclosure(String schemeCode, LocalDate asOf, String csv, String source) {
        if (schemeCode == null || schemeCode.isBlank() || asOf == null) {
            return new ImportResult(schemeCode, asOf, 0, List.of(), 0, "Scheme code and disclosure date are required.");
        }
        Parsed p = parse(csv);
        if (p.error() != null) return new ImportResult(schemeCode, asOf, 0, p.skipped(), p.totalPct(), p.error());
        repo.deleteMonth(schemeCode, asOf);
        LocalDateTime now = LocalDateTime.now();
        String src = source == null || source.isBlank() ? "AMC monthly portfolio disclosure (user import)" : source.trim();
        for (SchemeHolding h : p.holdings()) {
            repo.save(SchemePortfolioRow.builder().schemeCode(schemeCode).asOf(asOf).isin(h.isin())
                    .instrumentName(h.instrumentName()).industry(h.industry()).quantity(h.quantity()).pctToNav(h.pctToNav())
                    .source(src.length() > 300 ? src.substring(0, 300) : src).importedAt(now).build());
        }
        return new ImportResult(schemeCode, asOf, p.holdings().size(), p.skipped(), p.totalPct(), null);
    }

    public Optional<Disclosure> latest(String schemeCode) {
        return repo.latestAsOf(schemeCode).map(d -> {
            List<SchemePortfolioRow> rows = repo.findBySchemeCodeAndAsOf(schemeCode, d);
            return new Disclosure(schemeCode, d, rows.isEmpty() ? null : rows.get(0).getSource(),
                    rows.stream().map(SchemePortfolioRow::toHolding).toList());
        });
    }

    public Pair overlap(String a, String b, LocalDate today) {
        Optional<Disclosure> da = latest(a), db = latest(b);
        if (da.isEmpty() || db.isEmpty()) {
            String which = da.isEmpty() && db.isEmpty() ? a + " and " + b : da.isEmpty() ? a : b;
            return new Pair(a, b, "MISSING", "No portfolio disclosure imported for " + which
                    + ". Holdings overlap cannot be computed; return correlation is not a substitute.", null);
        }
        LocalDate asOf = da.get().asOf().isBefore(db.get().asOf()) ? da.get().asOf() : db.get().asOf();
        OverlapResult r = calculator.overlap(da.get().holdings(), db.get().holdings(), asOf, today);
        return new Pair(a, b, r.isStale() ? "STALE" : "OK", r.summary(), r);
    }

    public Matrix matrix(List<String> codes, LocalDate today) {
        List<String> distinct = codes.stream().filter(c -> c != null && !c.isBlank()).distinct().toList();
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i++) {
            for (int j = i + 1; j < distinct.size(); j++) pairs.add(overlap(distinct.get(i), distinct.get(j), today));
        }
        List<String> missing = distinct.stream().filter(c -> latest(c).isEmpty()).toList();
        return new Matrix(distinct, pairs, missing,
                "Σ min(weightA, weightB) over securities both schemes hold, matched on ISIN, from each scheme's latest imported disclosure. "
                        + "Disclosures older than " + OverlapResult.MAX_USEFUL_STALENESS_DAYS + " days are flagged STALE.");
    }

    /** Scheme codes of the mutual funds the user holds, resolved through the scheme link. */
    public List<String> heldSchemeCodes(Long userId) {
        List<String> out = new ArrayList<>();
        for (Holding h : portfolioContext.getAllHoldings(userId)) {
            if (!PortfolioContextService.isMf(h)) continue;
            try {
                String code = schemeLink.resolve(h);
                if (code != null && !out.contains(code)) out.add(code);
            } catch (Exception ignored) {
                // An unresolved holding is simply not in the matrix; the response lists only resolved schemes.
            }
        }
        return out;
    }

    private static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else q = !q;
            } else if (ch == ',' && !q) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else cur.append(ch);
        }
        out.add(cur.toString().trim());
        return out;
    }

    private static String cell(List<String> cells, Integer idx) {
        return idx == null || idx >= cells.size() ? "" : cells.get(idx).trim();
    }

    private static BigDecimal number(String s) {
        if (s == null) return null;
        String t = s.replace("%", "").replace(",", "").trim();
        if (t.isEmpty() || t.equals("-")) return null;
        try {
            return new BigDecimal(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
