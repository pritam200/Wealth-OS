package com.marketai.mf.service;

import com.marketai.amfi.dto.AmfiNavResult;
import com.marketai.amfi.service.AmfiNavService;
import com.marketai.portfolio.entity.Holding;
import com.marketai.portfolio.repository.HoldingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Links an MF {@link Holding} to its AMFI scheme code so that real NAV history and performance
 * can be attached to it.
 *
 * <p>The hard part is not finding a match, it is refusing a bad one. AMFI lists Direct and
 * Regular plans, and Growth and IDCW options, as separate scheme codes with materially
 * different NAVs and returns. A loose name match will happily pick the wrong one, and the
 * result would be one fund's performance displayed as another's — a fabricated figure with a
 * plausible-looking provenance. So {@link #resolve} only links on a confident match and
 * otherwise leaves the link null for the UI to report as "not linked".
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MfSchemeLinkService {

    /**
     * CONFIDENCE RULE (two gates, both must pass):
     *
     * <ol>
     *   <li><b>Token overlap ≥ 0.80</b> — Jaccard similarity (shared tokens ÷ total distinct
     *       tokens) between the holding name and the AMFI scheme name, after lowercasing and
     *       splitting on non-alphanumerics. 0.80 is set so that a holding name which simply
     *       omits the plan/option suffix cannot match: "SBI Blue Chip Fund" (4 tokens) against
     *       "SBI Blue Chip Fund Direct Plan Growth" (7) scores 4/7 = 0.57 and is rejected,
     *       because we cannot tell which of the four SBI Blue Chip scheme codes it is.
     *       An exact normalised-string match short-circuits to 1.0.</li>
     *   <li><b>No discriminator conflict</b> — if both names state a plan (Direct vs Regular)
     *       or an option (Growth vs IDCW/Dividend) and they disagree, the match is rejected
     *       outright regardless of score. This is a veto, not a penalty: "…Direct Plan Growth"
     *       vs "…Regular Plan Growth" differs by one token out of eight and would otherwise
     *       score well above the threshold.</li>
     * </ol>
     *
     * Deliberately biased toward "not linked": an unlinked holding is a visible gap, whereas a
     * wrong link is an invisible error.
     */
    static final double MIN_CONFIDENCE = 0.80;

    private static final Set<String> DIRECT_TOKENS = tokenSetOf("direct");
    private static final Set<String> REGULAR_TOKENS = tokenSetOf("regular");
    private static final Set<String> GROWTH_TOKENS = tokenSetOf("growth");
    private static final Set<String> INCOME_TOKENS = tokenSetOf("idcw dividend");

    private final AmfiNavService amfiNavService;
    private final HoldingRepository holdingRepository;

    /**
     * Resolve and persist the AMFI scheme code for a holding, if one can be matched
     * confidently. Cached on the row so the fuzzy match runs at most once per holding.
     *
     * @return the scheme code, or null when the holding isn't an MF or no confident match exists
     */
    @Transactional
    public String resolve(Holding holding) {
        if (holding == null) return null;
        String symbol = holding.getSymbol();
        if (symbol == null || !symbol.endsWith(".MF")) return holding.getAmfiSchemeCode();

        // An ISIN identifies exactly one plan and option, so it links without the name heuristics,
        // and corrects a code linked by name to the wrong plan ("Multi Cap Fund - Growth" taken
        // as the Direct plan when its ISIN is the Regular plan's).
        AmfiNavResult byIsin = amfiNavService.findByIsin(holding.getIsin());
        if (byIsin != null && byIsin.getSchemeCode().equals(holding.getAmfiSchemeCode())) return byIsin.getSchemeCode();
        if (byIsin == null && holding.getAmfiSchemeCode() != null) return holding.getAmfiSchemeCode();
        if (byIsin != null) {
            holding.setAmfiSchemeCode(byIsin.getSchemeCode());
            holdingRepository.save(holding);
            log.info("Linked MF holding '{}' -> AMFI scheme {} by ISIN {}", holding.getName(), byIsin.getSchemeCode(), holding.getIsin());
            return byIsin.getSchemeCode();
        }

        String name = holding.getName();
        if (name == null || name.trim().length() < 3) return null;

        AmfiNavResult candidate = bestCandidate(name);
        if (candidate == null) {
            log.debug("No AMFI candidate for MF holding '{}'", name);
            return null;
        }

        double confidence = confidence(name, candidate.getSchemeName());
        if (confidence < MIN_CONFIDENCE) {
            log.info("MF holding '{}' left unlinked: best AMFI candidate '{}' scored {} (< {})",
                    name, candidate.getSchemeName(), String.format("%.2f", confidence), MIN_CONFIDENCE);
            return null;
        }

        holding.setAmfiSchemeCode(candidate.getSchemeCode());
        holdingRepository.save(holding);
        log.info("Linked MF holding '{}' -> AMFI scheme {} ('{}') at confidence {}",
                name, candidate.getSchemeCode(), candidate.getSchemeName(),
                String.format("%.2f", confidence));
        return candidate.getSchemeCode();
    }

    /**
     * Resolves an AMFI scheme code from a bare fund name (no {@link Holding} involved), using the
     * exact same confidence rule as {@link #resolve} — a name that doesn't clear
     * {@link #MIN_CONFIDENCE} against its best AMFI candidate is left unresolved rather than
     * guessed.
     *
     * <p>Used by the LLM-based transaction extraction path ({@code EmailLLMParserService}) to
     * validate a scheme name the model returned before any transaction referencing it is booked
     * — an unresolved scheme name must route to review, never be imported under a fabricated
     * or approximate code.
     */
    public java.util.Optional<String> resolveSchemeCodeByFundName(String fundName) {
        if (fundName == null || fundName.trim().length() < 3) return java.util.Optional.empty();

        AmfiNavResult candidate = bestCandidate(fundName);
        if (candidate == null) return java.util.Optional.empty();

        double conf = confidence(fundName, candidate.getSchemeName());
        if (conf < MIN_CONFIDENCE) {
            log.debug("LLM-provided fund name '{}' left unresolved: best AMFI candidate '{}' scored {} (< {})",
                    fundName, candidate.getSchemeName(), String.format("%.2f", conf), MIN_CONFIDENCE);
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(candidate.getSchemeCode());
    }

    /**
     * As {@link #resolveSchemeCodeByFundName(String)}, but the scheme's own words must be the same as the AMFI scheme's
     * ("SBI Focused Fund" is not "SBI Focused Equity Fund"). Used where money is booked for a fund the user holds no
     * position in, so that a near name is never taken for the scheme.
     */
    public java.util.Optional<String> resolveSameScheme(String fundName) {
        if (fundName == null || fundName.trim().length() < 3) return java.util.Optional.empty();
        AmfiNavResult candidate = bestCandidate(fundName);
        if (candidate == null || confidence(fundName, candidate.getSchemeName()) < MIN_CONFIDENCE) return java.util.Optional.empty();
        return coreOf(tokens(fundName)).equals(coreOf(tokens(candidate.getSchemeName())))
            ? java.util.Optional.of(candidate.getSchemeCode()) : java.util.Optional.empty();
    }

    /**
     * As {@link #resolveSchemeCodeByFundName(String)}, and when the name alone cannot settle the plan
     * (a registrar's "Small Cap Fund - Growth" names no plan), the NAV the document states settles it:
     * a Direct and a Regular plan of one fund are priced differently, so the one scheme of that fund
     * whose NAV is within 3% of the stated figure is the one meant. Two or more within 3% stay unresolved.
     */
    public java.util.Optional<String> resolveSchemeCodeByFundName(String fundName, java.math.BigDecimal statedNav) {
        java.util.Optional<String> byName = resolveSchemeCodeByFundName(fundName);
        if (byName.isPresent() || fundName == null || statedNav == null || statedNav.signum() <= 0) return byName;
        List<AmfiNavResult> all = amfiNavService.all();
        if (all == null || all.isEmpty()) return byName;
        Set<String> want = tokens(fundName);
        String core = coreOf(want);
        if (core.isEmpty()) return byName;
        java.math.BigDecimal tolerance = statedNav.multiply(new java.math.BigDecimal("0.03"));
        Set<String> codes = new LinkedHashSet<>();
        for (AmfiNavResult r : all) {
            if (r.getNav() == null || r.getSchemeName() == null) continue;
            Set<String> have = tokens(r.getSchemeName());
            if (!core.equals(coreOf(have))) continue;
            if (conflicts(want, have, DIRECT_TOKENS, REGULAR_TOKENS) || conflicts(want, have, GROWTH_TOKENS, INCOME_TOKENS)) continue;
            if (r.getNav().subtract(statedNav).abs().compareTo(tolerance) > 0) continue;
            codes.add(r.getSchemeCode());
        }
        return codes.size() == 1 ? java.util.Optional.of(codes.iterator().next()) : byName;
    }

    /**
     * The AMFI scheme scoring highest against {@code name} under {@link #confidence}, or null when
     * two schemes tie for it — "SBI Aggressive Hybrid Fund Direct IDCW" names four IDCW schemes
     * that AMFI lists under one option label, and guessing among them is the invisible error the
     * rule exists to prevent. The first substring hit used to be taken instead, which picked a
     * plan at random once AMFI's names stopped carrying the plan and option.
     */
    private AmfiNavResult bestCandidate(String name) {
        List<AmfiNavResult> all = amfiNavService.all();
        if (all == null || all.isEmpty()) return amfiNavService.findByName(name);
        AmfiNavResult best = null;
        double bestScore = 0d;
        boolean tied = false;
        for (AmfiNavResult r : all) {
            double c = confidence(name, r.getSchemeName());
            if (c > bestScore) { best = r; bestScore = c; tied = false; }
            else if (c == bestScore && best != null && c > 0 && !best.getSchemeCode().equals(r.getSchemeCode())) tied = true;
        }
        return tied ? null : best;
    }

    /**
     * The holdings a scheme name could mean, best first. A bank or registrar line abbreviates
     * ("HDFC Flexi Cap Fund DP Growth", "ICICI Prudential Small Cap Fund - Growth"), so the name is
     * matched against what the user actually holds rather than the whole AMFI list: every
     * name is the same fund, and a stated plan or option
     * must not contradict it. The scheme's own words must match exactly; single letters
     * ("HDFC Flexi Cap F", a truncated "Fund") are ignored.
     * Candidates are ranked by token overlap, so a name that states no plan prefers the holding
     * whose own name states none over a Direct plan of the same fund.
     */
    public List<Holding> matchHeld(List<Holding> held, String name) {
        if (held == null || held.isEmpty() || name == null || name.isBlank()) return List.of();
        Set<String> want = tokens(name);
        want.removeIf(t -> t.length() < 2);
        Set<String> wantCore = new LinkedHashSet<>(want);
        wantCore.removeAll(QUALIFIERS);
        if (wantCore.size() < 2) return List.of();
        List<Holding> out = new java.util.ArrayList<>();
        List<Double> scores = new java.util.ArrayList<>();
        for (Holding h : held) {
            if (h.getName() == null) continue;
            Set<String> have = tokens(h.getName());
            if (conflicts(want, have, DIRECT_TOKENS, REGULAR_TOKENS) || conflicts(want, have, GROWTH_TOKENS, INCOME_TOKENS)) continue;
            // The scheme's own words must be the same, not merely contained: "SBI Focused Fund" is not
            // the "SBI Focused Equity Fund" a user may hold, and a redemption booked there is wrong.
            if (!coreOf(want).equals(coreOf(have))) continue;
            int shared = 0;
            for (String t : want) if (have.contains(t)) shared++;
            double score = (double) shared / (want.size() + have.size() - shared);
            int at = 0;
            while (at < scores.size() && scores.get(at) >= score) at++;
            out.add(at, h);
            scores.add(at, score);
        }
        return out;
    }

    /** The ISIN AMFI lists for a scheme code (the growth ISIN, when it lists two), if any. */
    public java.util.Optional<String> isinOf(String schemeCode) {
        if (schemeCode == null || amfiNavService == null) return java.util.Optional.empty();
        AmfiNavResult r = amfiNavService.findByCode(schemeCode);
        if (r == null || r.getIsins() == null || r.getIsins().isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.ofNullable(r.getIsins().iterator().next());
    }

    /** Whether {@code name} states a plan (Direct or Regular), so it can tell the two plans of a fund apart. */
    public boolean statesPlan(String name) {
        Set<String> t = tokens(name == null ? "" : name);
        return intersects(t, DIRECT_TOKENS) || intersects(t, REGULAR_TOKENS);
    }

    /** Attempt to link every MF holding that has no scheme code yet. @return number newly linked */
    @Transactional
    public int linkUnlinkedHoldings() {
        List<Holding> unlinked = holdingRepository.findUnlinkedMfHoldings();
        int linked = 0;
        for (Holding h : unlinked) {
            try {
                if (resolve(h) != null) linked++;
            } catch (Exception e) {
                log.warn("Scheme link failed for holding {}: {}", h.getId(), e.getMessage());
            }
        }
        if (!unlinked.isEmpty()) {
            log.info("MF scheme linking: {} of {} unlinked holdings resolved", linked, unlinked.size());
        }
        for (Holding h : holdingRepository.findLinkedMfHoldingsWithIsin()) {
            String before = h.getAmfiSchemeCode();
            try {
                String after = resolve(h);
                if (after != null && !after.equals(before)) {
                    log.info("MF holding {} relinked from scheme {} to {} by its ISIN", h.getId(), before, after);
                    linked++;
                }
            } catch (Exception e) {
                log.warn("Scheme check failed for holding {}: {}", h.getId(), e.getMessage());
            }
        }
        return linked;
    }

    /**
     * Match confidence in [0,1]. Returns 0 on a plan/option conflict (see {@link #MIN_CONFIDENCE}).
     * Package-visible so the rule is unit-testable without a Spring context.
     */
    double confidence(String holdingName, String schemeName) {
        if (holdingName == null || schemeName == null) return 0d;

        if (normalize(holdingName).equals(normalize(schemeName))) return 1d;

        Set<String> a = tokens(holdingName);
        Set<String> b = tokens(schemeName);
        if (a.isEmpty() || b.isEmpty()) return 0d;

        // Veto gate: an explicit disagreement on plan or option means these are different
        // scheme codes, however similar the rest of the name reads.
        if (conflicts(a, b, DIRECT_TOKENS, REGULAR_TOKENS)) return 0d;
        if (conflicts(a, b, GROWTH_TOKENS, INCOME_TOKENS)) return 0d;

        // The same scheme spelled with different word breaks ("Blue Chip" / "Bluechip"), with the
        // same plan and option: identical once the breaks are ignored.
        if (qualifiersOf(a).equals(qualifiersOf(b)) && !coreOf(a).isEmpty() && coreOf(a).equals(coreOf(b))) return 0.95d;

        int shared = 0;
        for (String t : a) if (b.contains(t)) shared++;
        int union = a.size() + b.size() - shared;
        return union == 0 ? 0d : (double) shared / union;
    }

    /**
     * True when one name declares {@code left} and the other declares {@code right}. A name
     * that declares both (or neither) is treated as making no claim, so it cannot veto.
     */
    private boolean conflicts(Set<String> a, Set<String> b, Set<String> left, Set<String> right) {
        Boolean aSide = side(a, left, right);
        Boolean bSide = side(b, left, right);
        return aSide != null && bSide != null && !aSide.equals(bSide);
    }

    /** TRUE = left family, FALSE = right family, null = unstated or ambiguous. */
    private Boolean side(Set<String> tokens, Set<String> left, Set<String> right) {
        boolean hasLeft = intersects(tokens, left);
        boolean hasRight = intersects(tokens, right);
        if (hasLeft == hasRight) return null; // neither, or contradictory within one name
        return hasLeft;
    }

    private boolean intersects(Set<String> tokens, Set<String> markers) {
        for (String m : markers) if (tokens.contains(m)) return true;
        return false;
    }

    // "(formerly HDFC Large Cap Fund)", "(erstwhile Bluechip Fund)", "(Non -Demat)": history and
    // holding form, not part of which scheme it is.
    private static final java.util.regex.Pattern NAME_NOTES =
        java.util.regex.Pattern.compile("\\((?:formerly|erstwhile|non\\s*-?\\s*demat)[^)]*\\)"
            + "|\\(\\s*(?=[a-z0-9]*\\d)[a-z0-9]{1,5}\\s*\\)");   // plan codes like "(02T)"
    // Registrar plan codes HDFC MFOnline appends to the scheme name, digits or not: "Growth Option(MCOGT)",
    // "Direct Growth(BFDGR)". Only at the very end, and never a word that names a plan or option ("(IDCW)").
    private static final java.util.regex.Pattern TRAILING_PLAN_CODE =
        java.util.regex.Pattern.compile("\\(\\s*([a-z0-9]{2,6})\\s*\\)\\s*$");
    // Registrars shorten the plan and option, and AMFI calls some funds' growth option "Cumulative".
    private static final java.util.Map<String, String> SYNONYMS = java.util.Map.of(
        "dir", "direct", "reg", "regular", "g", "growth", "cumulative", "growth",
        "pru", "prudential", "div", "dividend", "divd", "dividend", "dp", "direct");
    // Words that name no scheme: "Fund"/"Scheme" suffixes, the "Mutual Fund" a registrar adds to the
    // AMC, and "and" for "&". Left out of both names, so they neither match nor mismatch.
    private static final Set<String> NOISE = tokenSetOf("fund scheme mutual mf and of the");
    // What separates one plan or option of a scheme from another.
    private static final Set<String> QUALIFIERS = tokenSetOf(
        "direct regular growth idcw dividend payout reinvestment reinvest monthly quarterly annual annually "
            + "weekly daily yearly half bonus");

    private Set<String> tokens(String s) {
        Set<String> out = new LinkedHashSet<>();
        String cleaned = NAME_NOTES.matcher(s.toLowerCase(Locale.ENGLISH)).replaceAll(" ");
        java.util.regex.Matcher code = TRAILING_PLAN_CODE.matcher(cleaned);
        if (code.find() && !QUALIFIERS.contains(code.group(1)) && !SYNONYMS.containsKey(code.group(1))) {
            cleaned = cleaned.substring(0, code.start()) + " ";
        }
        for (String t : cleaned.split("[^a-z0-9]+")) {
            // "Direct Plan - Growth Option" and "Direct Growth" say the same.
            if (t.isEmpty() || t.equals("plan") || t.equals("option")) continue;
            String word = SYNONYMS.getOrDefault(t, t);
            if (NOISE.contains(word)) continue;
            out.add(word);
        }
        return out;
    }

    private Set<String> qualifiersOf(Set<String> tokens) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : tokens) if (QUALIFIERS.contains(t)) out.add(t);
        return out;
    }

    /** The scheme's own words, in order, run together. */
    private String coreOf(Set<String> tokens) {
        StringBuilder sb = new StringBuilder();
        for (String t : tokens) if (!QUALIFIERS.contains(t)) sb.append(t);
        return sb.toString();
    }

    private String normalize(String s) {
        return s.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]", "");
    }

    private static Set<String> tokenSetOf(String spaceSeparated) {
        return new LinkedHashSet<>(Arrays.asList(spaceSeparated.split(" ")));
    }
}
