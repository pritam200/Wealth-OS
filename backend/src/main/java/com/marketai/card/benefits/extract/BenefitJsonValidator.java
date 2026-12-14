package com.marketai.card.benefits.extract;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.card.benefits.domain.BenefitCategory;
import com.marketai.card.benefits.domain.VerificationStatus;
import com.marketai.card.benefits.product.CardProduct;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The gate between model output and the database. Strict on purpose: a record without a name or a
 * valid category is dropped, "not found on official source" becomes null (never stored as a value),
 * the card name and variant come from our own product table, and a record only counts as VERIFIED
 * when the sentence the model quotes really appears in one of the documents it was given. A model
 * that fabricates a benefit therefore ends up UNVERIFIED at best.
 */
public final class BenefitJsonValidator {

    private BenefitJsonValidator() {}

    private static final Set<String> NOT_STATED = Set.of(
        "not found on official source", "not found", "not available", "not specified", "not stated",
        "not mentioned", "not applicable", "n/a", "na", "null", "unknown", "none found", "-");

    static final int MIN_QUOTE_CHARS = 20;

    public record Validated(List<ExtractedBenefit> benefits, List<String> warnings) {}

    /** @param root the parsed model output: {"benefits":[...]} or a bare array */
    public static Validated validate(JsonNode root, CardProduct product, List<SourceDocument> documents) {
        List<String> warnings = new ArrayList<>();
        JsonNode array = root == null ? null : root.isArray() ? root : root.get("benefits");
        if (array == null || !array.isArray()) {
            warnings.add("model output has no \"benefits\" array");
            return new Validated(List.of(), warnings);
        }
        List<String> normalizedDocs = documents.stream().map(d -> normalize(d.text())).toList();
        List<ExtractedBenefit> out = new ArrayList<>();
        int index = 0;
        for (JsonNode n : array) {
            index++;
            if (!n.isObject()) { warnings.add("item " + index + " is not an object"); continue; }
            String name = text(n, "benefit_name", 300);
            if (name == null) { warnings.add("item " + index + " dropped: no benefit_name"); continue; }
            BenefitCategory category = BenefitCategory.parse(raw(n, "benefit_category"));
            if (category == null) {
                warnings.add("\"" + name + "\" dropped: unknown benefit_category \"" + raw(n, "benefit_category") + "\"");
                continue;
            }
            out.add(build(n, name, category, product, documents, normalizedDocs, warnings));
        }
        return new Validated(out, warnings);
    }

    private static ExtractedBenefit build(JsonNode n, String name, BenefitCategory category, CardProduct product,
                                          List<SourceDocument> docs, List<String> normalizedDocs, List<String> warnings) {
        String description = text(n, "benefit_description", 4000);
        String value = text(n, "benefit_value", 2000);
        String quote = text(n, "evidence_quote", 1500);
        String conflict = text(n, "conflict_note", 2000);
        VerificationStatus claimed = VerificationStatus.parse(raw(n, "verification_status"));

        int quotedIn = -1;
        if (quote != null) {
            String nq = normalize(quote);
            if (nq.length() >= MIN_QUOTE_CHARS) {
                for (int i = 0; i < docs.size(); i++) {
                    if (normalizedDocs.get(i).contains(nq) && (quotedIn < 0
                        || docs.get(i).kind().authority() < docs.get(quotedIn).kind().authority())) quotedIn = i;
                }
            }
        }

        String sourceUrl = null;
        String sourceDoc = null;
        VerificationStatus status;
        if (quotedIn >= 0) {
            SourceDocument d = docs.get(quotedIn);
            sourceUrl = d.url();
            sourceDoc = d.label();
            if (claimed == VerificationStatus.DISCONTINUED) {
                status = VerificationStatus.DISCONTINUED;
            } else if (conflict != null || claimed == VerificationStatus.PARTIAL || (description == null && value == null)) {
                status = VerificationStatus.PARTIAL;
            } else {
                status = VerificationStatus.VERIFIED;
            }
        } else {
            status = VerificationStatus.UNVERIFIED;
            if (claimed == VerificationStatus.DISCONTINUED) {
                warnings.add("\"" + name + "\": discontinuation claimed without a quote found in the sources — kept as unverified");
            } else if (claimed == VerificationStatus.VERIFIED) {
                warnings.add("\"" + name + "\": marked verified but its quote was not found in the sources — kept as unverified");
            }
            String claimedUrl = text(n, "official_source_url", 600);
            if (claimedUrl != null) {
                for (SourceDocument d : docs) if (d.url().equals(claimedUrl)) { sourceUrl = d.url(); sourceDoc = d.label(); }
            }
        }

        return new ExtractedBenefit(
            product.cardName(), product.variant(), name, category, description, value,
            text(n, "eligibility_requirements", 4000), text(n, "minimum_spending_requirement", 2000),
            text(n, "spending_period", 200), text(n, "usage_frequency", 200),
            text(n, "redemption_process", 4000), text(n, "expiry_date", 200),
            text(n, "applicable_exclusions", 4000), sourceUrl, trim(sourceDoc, 300),
            date(n, "effective_from", name, warnings), date(n, "effective_to", name, warnings),
            status, quote, conflict);
    }

    private static String raw(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText(null);
    }

    /** Trimmed text, or null when absent, blank, or a way of saying "the source does not say". */
    static String text(JsonNode n, String field, int max) {
        String s = raw(n, field);
        if (s == null) return null;
        s = s.trim();
        if (s.isEmpty() || NOT_STATED.contains(s.toLowerCase(Locale.ROOT).replaceAll("[.\\s]+$", ""))) return null;
        return trim(s, max);
    }

    private static LocalDate date(JsonNode n, String field, String benefit, List<String> warnings) {
        String s = text(n, field, 40);
        if (s == null) return null;
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            warnings.add("\"" + benefit + "\": " + field + " \"" + s + "\" is not an ISO date — ignored");
            return null;
        }
    }

    private static String trim(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** Lower-case letters and digits separated by single spaces: what quote matching compares. */
    public static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }
}
