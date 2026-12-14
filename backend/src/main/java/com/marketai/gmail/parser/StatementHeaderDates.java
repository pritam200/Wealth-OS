package com.marketai.gmail.parser;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The dates a statement states once in its header ("Statement Date: 30-Nov-2026", "Statement Period: 01-Nov-2026 to
 * 30-Nov-2026"), which rows that print no year or no date of their own are dated from once a person has confirmed
 * that this is what such a statement means.
 */
public final class StatementHeaderDates {

    public record Header(String kind, LocalDate date) { }

    public static final String STATEMENT_DATE = "STATEMENT_DATE";
    public static final String PERIOD_START = "PERIOD_START";
    public static final String PERIOD_END = "PERIOD_END";

    private static final Pattern PERIOD = Pattern.compile(
        "(?:statement\\s+(?:period|from)|for\\s+the\\s+period|period)\\s*[:\\-–]?\\s*(?:from\\s+)?" + DocumentDates.DATE
            + "\\s*(?:to|till|until|-|–)\\s*" + DocumentDates.DATE, Pattern.CASE_INSENSITIVE);
    private static final Pattern STATEMENT = Pattern.compile(
        "statement\\s+date\\s*[:\\-–]?\\s*" + DocumentDates.DATE, Pattern.CASE_INSENSITIVE);

    private StatementHeaderDates() { }

    public static List<Header> find(String text) {
        List<Header> out = new ArrayList<>();
        if (text == null) return out;
        Matcher p = PERIOD.matcher(text);
        if (p.find()) {
            LocalDate from = DocumentDates.parseDate(p.group(1));
            LocalDate to = DocumentDates.parseDate(p.group(2));
            if (from != null) out.add(new Header(PERIOD_START, from));
            if (to != null) out.add(new Header(PERIOD_END, to));
        }
        Matcher s = STATEMENT.matcher(text);
        if (s.find()) {
            LocalDate d = DocumentDates.parseDate(s.group(1));
            if (d != null) out.add(new Header(STATEMENT_DATE, d));
        }
        return out;
    }

    public static java.util.Optional<LocalDate> pick(String text, String kind) {
        return find(text).stream().filter(h -> h.kind().equals(kind)).map(Header::date).findFirst();
    }
}
