package com.marketai.scheduled.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a fund house's or bank's "your SIP is due" notice for the three facts a schedule needs:
 * the fund, the instalment amount and the due date. These notices state no completed
 * transaction, so the transaction extractor correctly finds nothing in them; they are the
 * clearest evidence a SIP exists, though, and each sender words them the same way every month.
 * Pure and deterministic: a notice that does not match one of the known wordings returns empty,
 * and nothing is ever guessed.
 */
public final class SipNoticeParser {

    public record Notice(String fundName, BigDecimal amount, LocalDate dueDate) { }

    private static final String AMT = "(?:Rs\\.?|INR|₹)\\s*([\\d,]+(?:\\.\\d+)?)";
    private static final String DMY = "(\\d{2}-\\d{2}-\\d{4})";
    private static final String DMON = "(\\d{2}-[A-Za-z]{3}-\\d{4})";

    /** SBI MF: "SIP instalment of Rs. 4000 in SBI BFS FUND- Reg Plan-Growth under Folio 123, Frequency Monthly is due on 05-DEC-2026" */
    private static final Pattern SBI = Pattern.compile(
        "SIP\\s+instal?l?ment\\s+of\\s+" + AMT + "\\s+in\\s+(.+?)\\s+under\\s+folio.{0,120}?is\\s+due\\s+on\\s+" + DMON,
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Axis Bank: "your SIP of INR 5000 in HDFC Flexi Cap Fund - Regular Plan - IDCW is due on 01-12-2026" */
    private static final Pattern AXIS = Pattern.compile(
        "your\\s+SIP\\s+of\\s+" + AMT + "\\s+in\\s+(.+?)\\s+is\\s+due\\s+on\\s+" + DMY,
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** ICICI Prudential: "SIP amount of Rs.11000 for installment dated 04-DEC-2026 under folio 123, <fund> is due for debit" */
    private static final Pattern ICICI = Pattern.compile(
        "SIP\\s+amount\\s+of\\s+" + AMT + "\\s+for\\s+instal?l?ment\\s+dated\\s+" + DMON
            + "\\s+under\\s+folio\\s+[^,]{1,40},\\s*(.+?)\\s+is\\s+due\\s+for\\s+debit",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** HDFC MF: a labelled block — Installment Date, SIP registered under, Installment Amount (Rs.). */
    private static final Pattern HDFC = Pattern.compile(
        "Installment\\s+Date\\s*:\\s*" + DMON + ".{0,200}?SIP\\s+registered\\s+under\\s*:\\s*(.+?)\\s*"
            + "Installment\\s+Amount\\s*\\(Rs\\.?\\)\\s*:\\s*([\\d,]+(?:\\.\\d+)?)",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * Axis Bank, a SIP just set up: "23-11-2026 … Scheme name: <fund> Amount: INR 5000.0 … Debit date: 1st of
     * every month". The first debit is the next such day on or after the mail's date.
     */
    private static final Pattern AXIS_REGISTERED = Pattern.compile(
        "(\\d{2}-\\d{2}-\\d{4}).{0,400}?initiating a Systematic Investment Plan.{0,600}?Scheme name\\s*:\\s*(.+?)\\s*"
            + "Amount\\s*:\\s*" + AMT + ".{0,300}?Debit date\\s*:\\s*(\\d{1,2})(?:st|nd|rd|th)?\\s+of every month",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * ICICI Prudential, a SIP request submitted: "Transaction Date Time 2026-10-03, 15:21 … <fund> SIP Instalment
     * Amount ₹ 8000.0 SIP Period 360 SIP Date 2 SIP Frequency Monthly".
     */
    private static final Pattern ICICI_REGISTERED = Pattern.compile(
        "Transaction\\s+Date\\s+Time\\s*(\\d{4}-\\d{2}-\\d{2}).{0,200}?Transaction\\s+Details\\s*(.+?)\\s*"
            + "SIP\\s+Instal?l?ment\\s+Amount\\s*" + AMT + ".{0,200}?SIP\\s+Date\\s*(\\d{1,2})\\s+SIP\\s+Frequency\\s*Monthly",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final DateTimeFormatter D_MON = new DateTimeFormatterBuilder()
        .parseCaseInsensitive().appendPattern("dd-MMM-yyyy").toFormatter(Locale.ENGLISH);
    private static final DateTimeFormatter D_NUM = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private SipNoticeParser() { }

    public static Optional<Notice> parse(String text) {
        if (text == null || text.isBlank()) return Optional.empty();
        Matcher m = SBI.matcher(text);
        if (m.find()) return build(m.group(2), m.group(1), m.group(3));
        m = AXIS.matcher(text);
        if (m.find()) return build(m.group(2), m.group(1), m.group(3));
        m = ICICI.matcher(text);
        if (m.find()) return build(m.group(3), m.group(1), m.group(2));
        m = HDFC.matcher(text);
        if (m.find()) return build(m.group(2), m.group(3), m.group(1));
        m = AXIS_REGISTERED.matcher(text);
        if (m.find()) return registered(m.group(2), m.group(3), m.group(4), LocalDate.parse(m.group(1), D_NUM));
        m = ICICI_REGISTERED.matcher(text);
        if (m.find()) return registered(m.group(2), m.group(3), m.group(4), LocalDate.parse(m.group(1)));
        return Optional.empty();
    }

    /** A newly registered SIP: its first debit is the stated day of the month on or after the registration date. */
    private static Optional<Notice> registered(String fund, String amount, String dayOfMonth, LocalDate registeredOn) {
        try {
            int day = Integer.parseInt(dayOfMonth);
            if (day < 1 || day > 28) return Optional.empty();
            LocalDate first = registeredOn.withDayOfMonth(day);
            if (first.isBefore(registeredOn)) first = first.plusMonths(1);
            return build(fund, amount, first.format(D_NUM));
        } catch (NumberFormatException | DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static Optional<Notice> build(String fund, String amount, String date) {
        try {
            String name = fund.replaceAll("\\s+", " ").trim().replaceAll("[.,;]+$", "");
            BigDecimal amt = new BigDecimal(amount.replace(",", ""));
            LocalDate due = date.matches("\\d{2}-\\d{2}-\\d{4}") ? LocalDate.parse(date, D_NUM) : LocalDate.parse(date, D_MON);
            if (name.length() < 4 || name.length() > 150 || amt.signum() <= 0) return Optional.empty();
            return Optional.of(new Notice(name, amt, due));
        } catch (NumberFormatException | DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
