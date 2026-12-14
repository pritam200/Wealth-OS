package com.marketai.gmail.parser;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads CDSL and NSDL demat movement alerts (e.g. CDSL's "Transactions In Your Demat Account" or
 * NSDL's demat debit/credit alert notices): one row per security moved into or out of the demat
 * account. Nothing is booked from it — the contract notes book the trades — but each row is the
 * depository's own record that a trade settled, so it is kept to check the trades against.
 */
public final class DepositoryMovementParser {

    private DepositoryMovementParser() {}

    public record Movement(int rowNo, String companyName, String isin, BigDecimal quantity, boolean credit, LocalDateTime movedAt) {}

    public record Notice(String accountSuffix, List<Movement> movements) {}

    private static final Pattern ROW = Pattern.compile(
        "(?m)^\\s*(\\d+)\\s*\\|\\s*(.+?)\\s*\\|\\s*(IN[A-Z0-9]{9}[0-9])\\s*\\|\\s*(\\d[\\d,]*(?:\\.\\d+)?)\\s*\\|\\s*(Credit|Debit)\\s*\\|\\s*(\\d{2}/\\d{2}/\\d{4} \\d{2}:\\d{2}:\\d{2})\\s*$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_ROW = Pattern.compile("(?m)^\\s*\\d+\\s*\\|");
    private static final Pattern ACCOUNT = Pattern.compile("(?i)demat account ending with \\*?(\\d{4,})");
    private static final Pattern NSDL_ACCOUNT = Pattern.compile(
        "(?i)(?:demat account(?:\\s+no\\.?|\\s+number)?\\s*(?:ending with|bearing)?\\s*[:#-]?\\s*[xX*]*(\\d{4,})|client\\s*id\\s*[:#-]?\\s*[xX*]*(\\d{4,}))");
    private static final Pattern NSDL_PIPE_ROW = Pattern.compile(
        "(?m)^\\s*(?:(\\d+)\\s*\\|\\s*)?(.+?)\\s*\\|\\s*(IN[A-Z0-9]{9}[0-9])\\s*\\|\\s*(\\d[\\d,]*(?:\\.\\d+)?)\\s*\\|\\s*(Credit|Debit|Cr|Dr)\\s*\\|\\s*(\\d{2}[/-]\\d{2}[/-]\\d{4}(?: \\d{2}:\\d{2}(?::\\d{2})?)?)\\s*$",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern NSDL_PROSE_ROW = Pattern.compile(
        "(?i)(?:ISIN[:\\s-]*(IN[A-Z0-9]{9}[0-9]).{0,120}?(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?:shares?|units?).{0,60}?(credited|debited)"
        + "|(credited|debited)\\s+(?:with\\s+)?(\\d[\\d,]*(?:\\.\\d+)?)\\s*(?:shares?|units?)\\s+(?:of\\s+(.+?)\\s+)?\\(?ISIN[:\\s-]*(IN[A-Z0-9]{9}[0-9])\\)?)",
        Pattern.DOTALL);
    private static final Pattern NSDL_DATE = Pattern.compile("(\\d{2}[/-]\\d{2}[/-]\\d{4})(?:\\s+(\\d{2}:\\d{2}(?::\\d{2})?))?");
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm:ss");

    /** The rows of a notice, or null when the text is not one (no rows, or the account isn't named). */
    public static Notice parse(String text) {
        if (text == null) return null;
        Matcher a = ACCOUNT.matcher(text);
        if (a.find()) {
            String digits = a.group(1);
            List<Movement> out = new ArrayList<>();
            Matcher m = ROW.matcher(text);
            while (m.find()) {
                try {
                    out.add(new Movement(Integer.parseInt(m.group(1)), m.group(2).trim(), m.group(3).toUpperCase(),
                        new BigDecimal(m.group(4).replace(",", "")), m.group(5).equalsIgnoreCase("Credit"),
                        LocalDateTime.parse(m.group(6), AT)));
                } catch (Exception e) {
                    return null;   // a row in the table that doesn't read is a layout this doesn't know
                }
            }
            // A numbered row that didn't read is a layout this doesn't know; part of a notice is not kept.
            int rows = 0;
            for (Matcher any = ANY_ROW.matcher(text); any.find(); ) rows++;
            if (rows != out.size()) return null;
            if (!out.isEmpty()) return new Notice(digits.substring(digits.length() - 4), out);
            // If it looked like CDSL ("demat account ending with") with numbered rows that didn't match,
            // do not fall through into looser NSDL heuristics.
            if (rows > 0 || text.toLowerCase(java.util.Locale.ROOT).contains("cdsl")) return null;
        }
        return parseNsdl(text);
    }

    private static Notice parseNsdl(String text) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (!lower.contains("nsdl") && !lower.contains("dp id") && !lower.contains("demat")) return null;
        Matcher a = NSDL_ACCOUNT.matcher(text);
        if (!a.find()) return null;
        String digits = a.group(1) != null ? a.group(1) : a.group(2);
        if (digits == null || digits.length() < 4) return null;
        String suffix = digits.substring(digits.length() - 4);

        List<Movement> out = new ArrayList<>();
        Matcher pipe = NSDL_PIPE_ROW.matcher(text);
        int idx = 1;
        while (pipe.find()) {
            LocalDateTime dt = parseNsdlDateTime(pipe.group(6));
            if (dt == null) return null;
            int rowNo = pipe.group(1) != null ? Integer.parseInt(pipe.group(1)) : idx++;
            String dir = pipe.group(5);
            boolean credit = dir.equalsIgnoreCase("Credit") || dir.equalsIgnoreCase("Cr");
            out.add(new Movement(rowNo, pipe.group(2).trim(), pipe.group(3).toUpperCase(),
                new BigDecimal(pipe.group(4).replace(",", "")), credit, dt));
        }
        if (!out.isEmpty()) return new Notice(suffix, out);

        LocalDateTime fallbackDt = LocalDateTime.now().withSecond(0).withNano(0);
        Matcher dm = NSDL_DATE.matcher(text);
        if (dm.find()) {
            LocalDateTime parsedDt = parseNsdlDateTime(dm.group(0));
            if (parsedDt != null) fallbackDt = parsedDt;
        }
        Matcher prose = NSDL_PROSE_ROW.matcher(text);
        while (prose.find()) {
            if (prose.group(1) != null) {
                String isin = prose.group(1).toUpperCase();
                BigDecimal qty = new BigDecimal(prose.group(2).replace(",", ""));
                boolean credit = prose.group(3).equalsIgnoreCase("credited");
                out.add(new Movement(idx++, isin, isin, qty, credit, fallbackDt));
            } else if (prose.group(4) != null) {
                boolean credit = prose.group(4).equalsIgnoreCase("credited");
                BigDecimal qty = new BigDecimal(prose.group(5).replace(",", ""));
                String company = prose.group(6) != null ? prose.group(6).trim() : prose.group(7).toUpperCase();
                String isin = prose.group(7).toUpperCase();
                out.add(new Movement(idx++, company, isin, qty, credit, fallbackDt));
            }
        }
        return out.isEmpty() ? null : new Notice(suffix, out);
    }

    private static LocalDateTime parseNsdlDateTime(String raw) {
        if (raw == null) return null;
        String normalized = raw.trim().replace('-', '/');
        String[] patterns = {"dd/MM/uuuu HH:mm:ss", "dd/MM/uuuu HH:mm", "dd/MM/uuuu"};
        for (String p : patterns) {
            try {
                DateTimeFormatter fmt = DateTimeFormatter.ofPattern(p);
                if (p.equals("dd/MM/uuuu")) {
                    return java.time.LocalDate.parse(normalized, fmt).atStartOfDay();
                }
                return LocalDateTime.parse(normalized, fmt);
            } catch (Exception ignored) { }
        }
        return null;
    }
}
