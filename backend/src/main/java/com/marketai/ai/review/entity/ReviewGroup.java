package com.marketai.ai.review.entity;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Why a pending review item is waiting, as a stable value for the screen. Derived from the
 * item's reason (the wording the importer gives it), never stored: older rows are grouped too.
 */
public enum ReviewGroup {
    /** Looks like something already recorded; usually the right answer is "not a transaction". */
    DUPLICATE_SUSPECT,
    /** A sale or switch of more units than the history shows were bought. */
    MISSING_HISTORY,
    /** An amount, date, units or instrument could not be read or confirmed. */
    NEEDS_DETAILS,
    /** The sending address could not be verified. */
    UNVERIFIED_SENDER,
    /** Reading or saving failed for a temporary reason and is retried automatically. */
    RETRY_PENDING,
    OTHER;

    private static final Pattern RETRY = Pattern.compile(
        "extractor (was|is) unavailable|extractor returned unreadable|could not be saved automatically|will be retried|retried automatically|temporar(y|ily) unavailable|"
            + "close(?:s)? by (?:itself|themselves) when|mf sip — scheme unverified|"
            + "a refund of an earlier purchase|matches no purchase .* in the previous \\d+ days|"
            + "are not known until.*allotted|awaiting allotment|matching outgoing transfer isn't recorded");
    private static final Pattern SENDER = Pattern.compile(
        "sender could not be verified|sender (is )?not verified|unverified sender|display name claims");
    private static final Pattern DUPLICATE = Pattern.compile(
        "already recorded|identical transaction|possible duplicate|looks like a duplicate|duplicate of|matches a transaction already|"
            + "was read before by a different model|a second, separate|second, separate deposit|already on record");
    private static final Pattern HISTORY = Pattern.compile(
        "cannot sell|can't sell|only [\\d.,]+ (units )?(are|is) held|missing from (the|your) history|a purchase is probably missing|"
            + "no holding found|more units than");
    private static final Pattern DETAILS = Pattern.compile(
        "could (not )?be (read|found|determined|matched|confirmed|identified)|not trusted|not stated|not specified|"
            + "confirm which stock|did not cite|does not state|does not name|no readable payee|unclear|is incomplete|confirm whether|"
            + "scheme could not be matched|are not known until|not known yet|awaiting allotment");

    /** The group a pending item belongs to, from its stable reason code first and then its review reason. */
    public static ReviewGroup of(String reviewReason) {
        if (reviewReason == null || reviewReason.isBlank()) return OTHER;
        String code = com.marketai.ai.review.service.ReviewReasonCode.knownCode(reviewReason).orElse(null);
        if ("SIP_SCHEME_UNVERIFIED".equals(code) || "EXTRACTOR_UNAVAILABLE".equals(code)
                || "REFUND_NO_PURCHASE".equals(code) || "ORDER_AWAITING_ALLOTMENT".equals(code)
                || "UNPAIRED_OWN_TRANSFER".equals(code)) {
            return RETRY_PENDING;
        }
        String r = reviewReason.toLowerCase(Locale.ROOT);
        if (RETRY.matcher(r).find()) return RETRY_PENDING;
        if (SENDER.matcher(r).find()) return UNVERIFIED_SENDER;
        if (DUPLICATE.matcher(r).find()) return DUPLICATE_SUSPECT;
        if (HISTORY.matcher(r).find()) return MISSING_HISTORY;
        if (DETAILS.matcher(r).find()) return NEEDS_DETAILS;
        return OTHER;
    }
}
