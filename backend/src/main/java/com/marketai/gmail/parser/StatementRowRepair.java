package com.marketai.gmail.parser;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Repairs the one mistake a model makes reading a bank statement that prints each row's figures at
 * its end — "<amount> <running balance>" on the last line of a row that wraps over several lines:
 * it reports the neighbouring row's amount. The row's own figures are right there in the evidence
 * the model quoted, and the running balance settles which way the money moved, so both are read
 * from the statement itself and nothing is guessed: if the balances do not agree, the row is left
 * exactly as it was and goes to review as before.
 */
public final class StatementRowRepair {

    private StatementRowRepair() {}

    private static final String MONEY = "\\d[\\d,]*\\.\\d{2}";
    private static final Pattern TRAILING_PAIR = Pattern.compile("(" + MONEY + ")\\s+(" + MONEY + ")\\s*$");
    /** Matches both "<amt> <bal>" (ICICI/HDFC) and "- <amt> - <bal>" / "- - <amt> <bal>" (SBI YONO). */
    private static final Pattern ANY_ROW_PAIR = Pattern.compile(
        "(?m)(?:^|[ \\t]|-[ \\t]+)(" + MONEY + ")(?:[ \\t]+-)?[ \\t]+(" + MONEY + ")[ \\t]*$");
    private static final Pattern ROW_END = Pattern.compile(
        "(?m)(?:^|[ \\t]|-[ \\t]+)(" + MONEY + ")(?:[ \\t]+-)?[ \\t]+(" + MONEY + ")[ \\t]*$");
    private static final Pattern BROUGHT_FORWARD = Pattern.compile("(?m)\\bB/F\\s+(" + MONEY + ")[ \\t]*$");
    private static final Pattern LEADING_DATE = Pattern.compile(
        "(?m)^[ \\t]*(\\d{1,2})[-/](\\d{1,2})[-/](\\d{2,4})\\b");

    public record RowFigures(LocalDate date, BigDecimal amount, BigDecimal balance) {}

    /**
     * Sets {@code amount_inr} and {@code transaction_type} from the row's own printed figures when the
     * amount the model gave is not among them.
     *
     * @return true when the transaction was changed
     */
    public static boolean repair(ObjectNode txn, String evidence, String sourceText) {
        if (txn == null || evidence == null || sourceText == null) return false;
        Matcher own = TRAILING_PAIR.matcher(evidence.trim());
        if (!own.find()) return false;
        BigDecimal amount = money(own.group(1));
        BigDecimal balance = money(own.group(2));

        int start = locate(sourceText, evidence.trim());
        if (start < 0) return false;
        BigDecimal previous = balanceBefore(sourceText, start);
        if (previous == null) return false;

        String direction = directionFor(previous, amount, balance);
        if (direction == null) return false;

        txn.put("amount_inr", amount);
        txn.put("transaction_type", direction);
        return true;
    }

    /**
     * Repairs a row whose quoted evidence was stitched across a chunk boundary (for instance, the
     * model prepended the next row's date because the real date landed at the bottom of the previous
     * chunk). Only triggers when the exact "<amount> <running balance>" pair occurs once in
     * {@code sourceText}, the preceding running balance reconciles with it, and a date line starts
     * the row right after the previous row's end.
     */
    public static boolean repairSplitRow(ObjectNode txn, String evidence, String sourceText) {
        if (txn == null || evidence == null || sourceText == null) return false;
        Matcher own = TRAILING_PAIR.matcher(evidence.trim());
        String amtStr, balStr;
        if (own.find()) {
            amtStr = own.group(1);
            balStr = own.group(2);
        } else {
            Matcher any = ANY_ROW_PAIR.matcher(evidence);
            if (!any.find()) return false;
            amtStr = any.group(1);
            balStr = any.group(2);
        }
        BigDecimal amount = money(amtStr);
        BigDecimal balance = money(balStr);

        Pattern pairPattern = Pattern.compile(Pattern.quote(amtStr) + "(?:[ \\t]+-)?[ \\t]+" + Pattern.quote(balStr) + "(?![\\d,.])");
        Matcher hits = pairPattern.matcher(sourceText);
        if (!hits.find()) return false;
        int pairStart = hits.start();
        int pairEnd = hits.end();
        if (hits.find()) return false; // ambiguous — printed more than once

        // Locate the end of the previous row so we slice only this single row.
        String before = sourceText.substring(0, pairStart);
        BigDecimal previous = null;
        int prevEnd = 0;
        Matcher m = ROW_END.matcher(before);
        while (m.find()) {
            previous = money(m.group(2));
            prevEnd = m.end();
        }
        Matcher bf = BROUGHT_FORWARD.matcher(before);
        while (bf.find()) {
            if (bf.end() > prevEnd) {
                previous = money(bf.group(1));
                prevEnd = bf.end();
            }
        }
        if (previous == null) return false;
        String direction = directionFor(previous, amount, balance);
        if (direction == null) return false;

        String slice = sourceText.substring(prevEnd, pairEnd);
        Matcher dm = LEADING_DATE.matcher(slice);
        if (!dm.find()) return false;
        LocalDate rowDate = parseDmy(dm.group(1), dm.group(2), dm.group(3));
        if (rowDate == null) return false;
        String repairedEvidence = slice.substring(dm.start()).trim();
        if (repairedEvidence.isEmpty()) return false;

        txn.put("amount_inr", amount);
        txn.put("transaction_type", direction);
        txn.put("transaction_date", rowDate.toString());
        txn.put("evidence", repairedEvidence);
        return true;
    }

    /** Extracts the leading DD-MM-YYYY date and "<amount> <balance>" pair from a statement row's evidence. */
    public static Optional<RowFigures> extractRowFigures(String evidence) {
        if (evidence == null || evidence.isBlank()) return Optional.empty();
        Matcher own = TRAILING_PAIR.matcher(evidence.trim());
        String amtStr, balStr;
        if (own.find()) {
            amtStr = own.group(1);
            balStr = own.group(2);
        } else {
            Matcher any = ANY_ROW_PAIR.matcher(evidence);
            if (!any.find()) return Optional.empty();
            amtStr = any.group(1);
            balStr = any.group(2);
        }
        BigDecimal amount = money(amtStr);
        BigDecimal balance = money(balStr);
        LocalDate date = null;
        Matcher dm = LEADING_DATE.matcher(evidence);
        if (dm.find()) date = parseDmy(dm.group(1), dm.group(2), dm.group(3));
        return Optional.of(new RowFigures(date, amount, balance));
    }

    private static String directionFor(BigDecimal previous, BigDecimal amount, BigDecimal balance) {
        if (previous.subtract(amount).compareTo(balance) == 0) return "DEBIT";
        if (previous.add(amount).compareTo(balance) == 0) return "CREDIT";
        return null;
    }

    private static LocalDate parseDmy(String d, String m, String y) {
        try {
            int day = Integer.parseInt(d);
            int month = Integer.parseInt(m);
            int year = Integer.parseInt(y);
            if (y.length() == 2) year += 2000;
            return LocalDate.of(year, month, day);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The running balance printed just before the row that starts at {@code start}. */
    static BigDecimal balanceBefore(String text, int start) {
        String before = text.substring(0, start);
        BigDecimal found = null;
        int foundAt = -1;
        Matcher m = ROW_END.matcher(before);
        while (m.find()) {
            found = money(m.group(2));
            foundAt = m.end();
        }
        Matcher bf = BROUGHT_FORWARD.matcher(before);
        while (bf.find()) {
            if (bf.end() > foundAt) {
                found = money(bf.group(1));
                foundAt = bf.end();
            }
        }
        return found;
    }

    /** Where the evidence starts in the text, tolerating the whitespace a PDF's line breaks change. */
    static int locate(String text, String evidence) {
        int exact = text.indexOf(evidence);
        if (exact >= 0) return exact;
        String[] tokens = evidence.trim().split("\\s+");
        if (tokens.length == 0) return -1;
        StringBuilder rx = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            if (i > 0) rx.append("\\s+");
            rx.append(Pattern.quote(tokens[i]));
        }
        Matcher m = Pattern.compile(rx.toString()).matcher(text);
        return m.find() ? m.start() : -1;
    }

    private static BigDecimal money(String s) {
        return new BigDecimal(s.replace(",", ""));
    }
}
