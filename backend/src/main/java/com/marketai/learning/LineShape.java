package com.marketai.learning;

import com.marketai.gmail.parser.DocumentDates;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** A statement line reduced to its layout: where its dates (D) and figures (N) sit among its words (W). */
public final class LineShape {

    private static final Pattern DATE_TOKEN = Pattern.compile("\\d{1,2}[-/.](?:\\d{1,2}|[A-Za-z]{3})[-/.]\\d{2,4}");
    private static final Pattern AMOUNT_TOKEN = Pattern.compile("(?i)[₹]?(?:rs\\.?)?-?\\d[\\d,]*\\.\\d{1,2}(?:\\s?(?:cr|dr))?");

    private LineShape() { }

    public static String of(String line) {
        if (line == null) return "";
        StringBuilder sb = new StringBuilder();
        char last = 0;
        for (String tok : line.trim().split("\\s+")) {
            char c = DATE_TOKEN.matcher(tok).matches() ? 'D' : AMOUNT_TOKEN.matcher(tok).matches() ? 'N' : 'W';
            if (c == 'W' && last == 'W') continue;
            sb.append(c);
            last = c;
        }
        return sb.length() > 200 ? sb.substring(0, 200) : sb.toString();
    }

    /** The figures on the line, in order of appearance. */
    public static List<BigDecimal> amounts(String line) {
        List<BigDecimal> out = new ArrayList<>();
        if (line == null) return out;
        for (String tok : line.trim().split("\\s+")) {
            if (!AMOUNT_TOKEN.matcher(tok).matches()) continue;
            try {
                out.add(new BigDecimal(tok.replaceAll("(?i)[^0-9.\\-]", "")));
            } catch (NumberFormatException ignored) {
                // not a figure after all
            }
        }
        return out;
    }

    public static List<LocalDate> dates(String line) {
        List<LocalDate> out = new ArrayList<>();
        if (line == null) return out;
        for (String tok : line.trim().split("\\s+")) {
            if (!DATE_TOKEN.matcher(tok).matches()) continue;
            LocalDate d = DocumentDates.parseDate(tok);
            if (d != null) out.add(d);
        }
        return out;
    }
}
