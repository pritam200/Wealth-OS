package com.marketai.identity.service;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads the password instruction an issuer writes in a statement email ("use your PAN in UPPER CASE",
 * "first 6 digit of your account no.", "the password set by you while placing the request") into a
 * {@link StatementPasswordRule}. Deterministic: no model call, and the email's example values are never
 * read as anyone's password.
 */
public final class EmailPasswordRuleParser {

    /**
     * @param rule      the rule the email states first
     * @param alternate a second rule the same email allows ("or four digits of your date of birth",
     *                  "if PAN is not registered, use your folio number"), or null
     */
    public record Parsed(StatementPasswordRule rule, StatementPasswordRule alternate) {}

    private static final Pattern MAILBACK = Pattern.compile(
        "password\\s+(?:that\\s+)?(?:was\\s+)?(?:set|chosen|provided|given)\\s+by\\s+you"
            + "|password\\s+(?:that\\s+)?you\\s+(?:have\\s+)?(?:set|chose|chosen|provided)");
    private static final Pattern ACCOUNT_FIRST6 = Pattern.compile(
        "first\\s+(?:6|six)\\s+(?:digits?|characters?)\\s+of\\s+(?:your\\s+|the\\s+)?(?:beneficiary\\s+)?(?:a/c|account)");
    private static final Pattern NAME4 = Pattern.compile(
        "(?:first\\s+)?(?:4|four)\\s+(?:letters|characters)\\s+of\\s+(?:your\\s+|the\\s+)?(?:account\\s+holder'?s?\\s+)?name");
    private static final Pattern CUSTOMER_ID = Pattern.compile("customer\\s*id|cust\\s*id|\\bcrn\\b");
    private static final Pattern LOWER_CASE = Pattern.compile("lower\\s*case|small\\s+(?:letters|case)");
    private static final Pattern DOB = Pattern.compile("date\\s+of\\s+birth|\\bdob\\b|birth\\s*date");
    private static final Pattern PAN = Pattern.compile(
        "\\bpan\\b[^.]{0,40}?(?:upper\\s*case|capital)|(?:upper\\s*case|capital)[^.]{0,30}?\\bpan\\b"
            + "|\\bpan\\b(?:\\s+number)?\\s+as\\s+(?:the\\s+)?password|password\\s+is\\s+(?:your\\s+)?\\bpan\\b");
    private static final Pattern FOLIO_AS_PASSWORD = Pattern.compile(
        "(?:with|use|using)\\s+(?:your\\s+|the\\s+)?folio\\s*(?:no\\.?|number)|folio\\s*(?:no\\.?|number)\\s+as\\s+(?:the\\s+)?password"
            + "|password\\s+is\\s+(?:your\\s+)?folio");

    private EmailPasswordRuleParser() {}

    /** The rule the email body states; empty when it states none this parser recognises. */
    public static Optional<Parsed> parse(String body) {
        if (body == null || body.isBlank()) return Optional.empty();
        String t = body.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (MAILBACK.matcher(t).find()) return Optional.of(new Parsed(StatementPasswordRule.MAILBACK_CUSTOM, null));
        if (ACCOUNT_FIRST6.matcher(t).find()) return Optional.of(new Parsed(StatementPasswordRule.ACCOUNT_FIRST6, null));
        if (NAME4.matcher(t).find()) {
            // The NAME4 rules are upper case; a lower-case variant is another format, left to the issuer rules.
            if (LOWER_CASE.matcher(t).find()) return Optional.empty();
            boolean customerId = CUSTOMER_ID.matcher(t).find();
            boolean dob = DOB.matcher(t).find();
            if (dob && customerId) return Optional.of(new Parsed(StatementPasswordRule.NAME4_DDMM, StatementPasswordRule.NAME4_CUSTOMERID9));
            if (customerId) return Optional.of(new Parsed(StatementPasswordRule.NAME4_CUSTOMERID9, null));
            if (dob) return Optional.of(new Parsed(StatementPasswordRule.NAME4_DDMM, null));
        }
        boolean folio = FOLIO_AS_PASSWORD.matcher(t).find();
        if (PAN.matcher(t).find()) return Optional.of(new Parsed(StatementPasswordRule.PAN_UPPER, folio ? StatementPasswordRule.FOLIO_NUMBER : null));
        if (folio) return Optional.of(new Parsed(StatementPasswordRule.FOLIO_NUMBER, null));
        return Optional.empty();
    }
}
