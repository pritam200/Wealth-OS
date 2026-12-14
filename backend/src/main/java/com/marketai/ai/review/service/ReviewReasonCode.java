package com.marketai.ai.review.service;

import com.marketai.ai.review.entity.ReviewGroup;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A stable code for why an item is waiting, so a remembered answer and a repeated failure do not depend on the
 * wording of the reason (which carries figures and names, and changes whenever the importer is reworded).
 * Reasons it does not know map to their {@link ReviewGroup} plus a hash of their shape.
 */
public final class ReviewReasonCode {

    private static final Map<String, Pattern> CODES = new LinkedHashMap<>();
    static {
        CODES.put("AMOUNT_NOT_IN_LINE", Pattern.compile("does not appear in the line it was read from"));
        CODES.put("FIGURES_NOT_IN_TEXT", Pattern.compile("figures for .* could not be found in the email text"));
        CODES.put("NO_EVIDENCE", Pattern.compile("did not cite the source line|cited source line could not be used"));
        CODES.put("SCHEME_UNMATCHED", Pattern.compile("scheme could not be matched|could not confidently resolve"));
        CODES.put("SYMBOL_UNCONFIRMED", Pattern.compile("stock symbol, quantity or price could not be confirmed|confirm which stock"));
        CODES.put("DATE_NOT_STATED", Pattern.compile("the date .* is not stated|no transaction date could be read"));
        CODES.put("AMOUNT_UNREADABLE", Pattern.compile("no amount could be read"));
        CODES.put("REFUND_UNCONFIRMED", Pattern.compile("called this .* credit a refund"));
        CODES.put("UNITS_NOT_STATED", Pattern.compile("the units .* are not stated|units .* not trusted"));
        CODES.put("SIP_SCHEME_UNVERIFIED", Pattern.compile("mf sip — scheme unverified"));
        CODES.put("EXTRACTOR_UNAVAILABLE", Pattern.compile("extractor (was|is) unavailable|unreadable output"));
        CODES.put("REFUND_NO_PURCHASE", Pattern.compile("a refund of an earlier purchase|matches no purchase .* in the previous \\d+ days"));
        CODES.put("ORDER_AWAITING_ALLOTMENT", Pattern.compile("order confirmation for .*are not known until.*allotted|awaiting allotment"));
        CODES.put("UNPAIRED_OWN_TRANSFER", Pattern.compile("matching outgoing transfer isn't recorded"));
    }

    private ReviewReasonCode() { }

    /** Returns the stable reason code when the reason matches a known pattern, without delegating to {@link ReviewGroup}. */
    public static java.util.Optional<String> knownCode(String reason) {
        if (reason == null || reason.isBlank()) return java.util.Optional.empty();
        String r = reason.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Pattern> e : CODES.entrySet()) {
            if (e.getValue().matcher(r).find()) return java.util.Optional.of(e.getKey());
        }
        return java.util.Optional.empty();
    }

    public static String of(String reason) {
        if (reason == null || reason.isBlank()) return "NONE";
        java.util.Optional<String> known = knownCode(reason);
        if (known.isPresent()) return known.get();
        ReviewGroup g = ReviewGroup.of(reason);
        if (g != ReviewGroup.OTHER) return g.name();
        return "OTHER:" + Integer.toHexString(ReviewRuleService.shape(reason).hashCode());
    }
}
