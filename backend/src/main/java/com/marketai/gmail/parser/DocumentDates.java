package com.marketai.gmail.parser;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dates a document states in words, for the cases where the extractor returned none it can prove. */
public final class DocumentDates {

    private DocumentDates() {}

    static final String DATE =
        "(\\d{1,2}[-/. ](?:\\d{1,2}|[A-Za-z]{3,9})[-/. ,]+\\d{2,4}|[A-Za-z]{3,9}\\.? \\d{1,2},? \\d{4})";

    private static final Pattern PAYMENT_DATE = Pattern.compile(
        "(?:payment date|date of payment|date of credit|paid on|credited (?:to your [a-z ]+ )?on|payable on|value date|"
            + "pay-?out date|record date)\\s*[:\\-–]?\\s*(?:is |was |will be )?" + DATE, Pattern.CASE_INSENSITIVE);

    private static final Pattern DIVIDEND_PAID = Pattern.compile(
        "dividend(?:(?!\\.\\s)[^\\n]){0,160}\\b(paid|credited|payment|remitted|disbursed|released)\\b|"
            + "\\b(paid|credited|payment|remitted|disbursed)\\b(?:(?!\\.\\s)[^\\n]){0,160}dividend", Pattern.CASE_INSENSITIVE);

    private static final List<DateTimeFormatter> FORMATS = List.of(
        DateTimeFormatter.ofPattern("d-M-uuuu"), DateTimeFormatter.ofPattern("d/M/uuuu"), DateTimeFormatter.ofPattern("d.M.uuuu"),
        DateTimeFormatter.ofPattern("d M uuuu"), DateTimeFormatter.ofPattern("d-M-uu"), DateTimeFormatter.ofPattern("d/M/uu"),
        DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d-MMM-uu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMM d uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMMM d uuuu", Locale.ENGLISH));

    /** The payment (or, failing that, record) date a dividend notice states, if it states one. */
    public static Optional<LocalDate> dividendDate(String text) {
        if (text == null) return Optional.empty();
        LocalDate record = null;
        Matcher m = PAYMENT_DATE.matcher(text);
        while (m.find()) {
            LocalDate d = parse(m.group(1));
            if (d == null) continue;
            if (m.group().toLowerCase(Locale.ROOT).startsWith("record date")) {
                if (record == null) record = d;
            } else {
                return Optional.of(d);
            }
        }
        return Optional.ofNullable(record);
    }

    /** Whether the text says a dividend was paid, credited or is being paid out. */
    public static boolean statesDividendPayment(String text) {
        return text != null && DIVIDEND_PAID.matcher(text).find();
    }

    /** The date written in {@code raw}, in any of the formats Indian documents use, or null. */
    public static LocalDate parseDate(String raw) {
        return raw == null ? null : parse(raw);
    }

    static LocalDate parse(String raw) {
        String v = raw.trim().replaceAll("\\s+", " ").replaceAll("(?i)\\b(\\d{1,2})(st|nd|rd|th)\\b", "$1");
        String titled = v.length() > 3 ? titleMonth(v) : v;
        for (DateTimeFormatter f : FORMATS) {
            try {
                return LocalDate.parse(titled, f);
            } catch (Exception ignored) {
                // next format
            }
        }
        return null;
    }

    /** "19-NOV-2026" → "19-Nov-2026": the month name must be capitalised the English way to parse. */
    private static String titleMonth(String v) {
        Matcher m = Pattern.compile("[A-Za-z]{3,9}").matcher(v);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String w = m.group();
            m.appendReplacement(out, Character.toUpperCase(w.charAt(0)) + w.substring(1).toLowerCase(Locale.ROOT));
        }
        m.appendTail(out);
        return out.toString();
    }
}
