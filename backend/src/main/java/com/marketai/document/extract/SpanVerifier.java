package com.marketai.document.extract;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks that every extracted field's source span genuinely occurs in the document.
 *
 * <p>This is the grounding check. Schema-constrained decoding guarantees an LLM returns
 * well-formed JSON; it guarantees nothing about whether the values were read from the document
 * or invented in a plausible shape. Verifying the span mechanically closes that gap without
 * trusting anything the model says about itself.
 *
 * <p>Whitespace is normalised before comparison because PDF text extraction routinely
 * introduces line breaks and runs of spaces inside a value that is visually contiguous.
 * Nothing else is relaxed: the characters must be present, in order, in the source.
 */
public final class SpanVerifier {

    private SpanVerifier() {}

    public record Result(boolean allFound, List<String> unfoundFields, int checked) {
        public double score() {
            if (checked == 0) return 0.0;
            return (double) (checked - unfoundFields.size()) / checked;
        }
    }

    /** Collapses runs of whitespace so extraction line-wrapping does not cause false negatives. */
    static String normalise(String s) {
        // Non-breaking and narrow spaces too: some statements separate every word with them.
        return s == null ? "" : s.replaceAll("[\\s\\u00A0\\u2007\\u202F]+", " ").trim();
    }

    /** Whether {@code span} appears verbatim in {@code sourceText} (whitespace-insensitive). */
    public static boolean appearsIn(String sourceText, String span) {
        return span != null && !span.isBlank() && found(normalise(sourceText), normalise(span));
    }

    private static boolean found(String haystack, String span) {
        return haystack.contains(span) || inStatementLayout(haystack, span);
    }

    /**
     * Two things statement PDFs do that a quote of the same line does not: wrap a word across
     * lines ("HD" / "FC" for HDFC), and print a long reference the quote then masks ("••••9622"
     * for the digits ending 9622). So whitespace may appear anywhere, and a run of two or more
     * mask characters stands for digits (or the PDF's own masking). A "|" the quote uses to show
     * a table's columns is layout too. Every other character must still be there, in order.
     */
    static boolean inStatementLayout(String haystack, String span) {
        String s = span.replaceAll("[\\s\\u00A0\\u2007\\u202F|]+", "");
        if (s.isEmpty()) return false;
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int j = i;
            while (j < s.length() && isMask(s.charAt(j))) j++;
            if (j - i >= 2) {
                re.append("[\\d•*xX]+\\s*");
                i = j;
                continue;
            }
            re.append(java.util.regex.Pattern.quote(String.valueOf(s.charAt(i)))).append("\\s*");
            i++;
        }
        return java.util.regex.Pattern.compile(re.toString()).matcher(haystack).find();
    }

    private static boolean isMask(char c) {
        return c == '•' || c == '*';
    }

    public static Result verify(String sourceText, List<ExtractedField> fields) {
        if (fields == null || fields.isEmpty()) {
            // No fields is not the same as all fields verified. A caller that extracted nothing
            // has nothing grounded, and scoring it 1.0 would read as perfect confidence.
            return new Result(false, List.of(), 0);
        }
        String haystack = normalise(sourceText);
        List<String> unfound = new ArrayList<>();

        for (ExtractedField f : fields) {
            if (!found(haystack, normalise(f.sourceSpan()))) {
                unfound.add(f.name());
            }
        }
        return new Result(unfound.isEmpty(), List.copyOf(unfound), fields.size());
    }

    private static final java.util.regex.Pattern NUMBER = java.util.regex.Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    /**
     * Whether {@code amount} is one of the figures written in {@code span} ("₹1,23,456.00",
     * "Rs 250", "INR 499.98" all count). Verifying that the cited line exists is not enough on
     * its own: the model could quote a real line and still report a different figure.
     */
    public static boolean containsAmount(String span, java.math.BigDecimal amount) {
        if (span == null || amount == null) return false;
        java.util.regex.Matcher m = NUMBER.matcher(span);
        while (m.find()) {
            String digits = m.group().replace(",", "");
            try {
                if (new java.math.BigDecimal(digits).compareTo(amount.abs()) == 0) return true;
            } catch (NumberFormatException ignored) {
                // not a number after all
            }
        }
        return false;
    }

    private static final String MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec";
    // A year-less "10.09" is as likely an amount as a date, so a dot separator needs the year.
    // Horizontal spaces around the separator are tolerated when a year is present ("19/ 11/ 2026"),
    // and an optional space before an ordinal ("27 th November, 2026") or a 5-digit doubled-digit
    // year typo from an RTA ("20266") is accepted only when day, month and the repaired year match.
    private static final java.util.regex.Pattern DAY_MONTH_YEAR = java.util.regex.Pattern.compile(
        "(?<![\\d.])(\\d{1,2})(?:[ \\t]*[-/.][ \\t]*(\\d{1,2})[ \\t]*[-/.][ \\t]*(\\d{2,5})|[-/](\\d{1,2}))(?![\\d.])");
    private static final java.util.regex.Pattern ISO = java.util.regex.Pattern.compile(
        "(?<!\\d)(\\d{4})[ \\t]*[-/.][ \\t]*(\\d{1,2})[ \\t]*[-/.][ \\t]*(\\d{1,2})(?!\\d)");
    private static final java.util.regex.Pattern DAY_MON = java.util.regex.Pattern.compile(
        "(?<!\\d)(\\d{1,2})(?:[ \\t]*(?:st|nd|rd|th))?[\\s\\-/.,]*(" + MONTHS + ")[a-z]*\\.?(?:[\\s\\-/.,']*(\\d{2,5}))?(?!\\d)");
    private static final java.util.regex.Pattern MON_DAY = java.util.regex.Pattern.compile(
        "(" + MONTHS + ")[a-z]*\\.?[\\s\\-/]*(\\d{1,2})(?:[ \\t]*(?:st|nd|rd|th))?(?:[\\s,]*(\\d{4,5}))?(?!\\d)");

    /**
     * Whether {@code span} states {@code date} — "10-09-2026", "10/09/26", "2026-09-10",
     * "10 Sep 2026", "Sep 10, 2026", or a year-less "10-Sep" as statement tables print it
     * (the year then comes from the statement period). A numeric date is accepted in either
     * day/month order, since the document's convention isn't known here.
     */
    public static boolean containsDate(String span, java.time.LocalDate date) {
        if (span == null || date == null) return false;
        String text = span.toLowerCase(java.util.Locale.ROOT);
        java.util.regex.Matcher m = ISO.matcher(text);
        while (m.find()) {
            if (matches(date, i(m.group(3)), i(m.group(2)), m.group(1))) return true;
        }
        m = DAY_MONTH_YEAR.matcher(text);
        while (m.find()) {
            int a = i(m.group(1)), b = i(m.group(2) != null ? m.group(2) : m.group(4));
            if (matches(date, a, b, m.group(3)) || matches(date, b, a, m.group(3))) return true;
        }
        m = DAY_MON.matcher(text);
        while (m.find()) {
            if (matches(date, i(m.group(1)), monthOf(m.group(2)), m.group(3))) return true;
        }
        m = MON_DAY.matcher(text);
        while (m.find()) {
            if (matches(date, i(m.group(2)), monthOf(m.group(1)), m.group(3))) return true;
        }
        return false;
    }

    private static boolean matches(java.time.LocalDate date, int day, int month, String year) {
        if (day != date.getDayOfMonth() || month != date.getMonthValue()) return false;
        if (year == null || year.isEmpty()) return true;
        if (year.length() == 5) {
            return isDoubledDigitYearTypo(year, date.getYear());
        }
        int y = i(year);
        if (year.length() == 2) y += 2000;
        return y == date.getYear();
    }

    /** True when a 5-digit year token is a single doubled-digit typo of {@code targetYear} (e.g. "20266" for 2026). */
    private static boolean isDoubledDigitYearTypo(String token, int targetYear) {
        String expected = String.valueOf(targetYear);
        if (expected.length() != 4 || token.length() != 5) return false;
        for (int idx = 0; idx < 4; idx++) {
            if (token.charAt(idx) == token.charAt(idx + 1)) {
                String collapsed = token.substring(0, idx) + token.substring(idx + 1);
                if (collapsed.equals(expected)) return true;
            }
        }
        return false;
    }

    private static int monthOf(String mon) {
        return MONTHS.indexOf(mon.substring(0, 3)) / 4 + 1;
    }

    private static int i(String s) {
        return Integer.parseInt(s);
    }
}
