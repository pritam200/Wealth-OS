package com.marketai.statement.service;

import com.marketai.document.classify.ClassificationCandidate;
import com.marketai.document.classify.IssuerDomainRegistry;
import com.marketai.statement.domain.StatementType;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out what a statement is from what is known about it: its file name, the email subject and
 * sender, and the text of its first page when the document could be opened. Deterministic and
 * conservative — a field it cannot determine stays null (the type stays OTHER) rather than being
 * guessed, and only the last four characters of an account or card number are ever kept.
 */
public final class StatementClassifier {

    private StatementClassifier() {}

    /** Everything known up front. Any field may be null. */
    public record Hints(String filename, String subject, String sender, String text) {
        public static Hints of(String filename, String subject, String sender, String text) {
            return new Hints(filename, subject, sender, text);
        }
    }

    public record Meta(StatementType type, String institution, String accountMask,
                       LocalDate periodStart, LocalDate periodEnd, LocalDate statementDate) {}

    public static Meta classify(Hints h) {
        String filename = nz(h.filename());
        String subject = nz(h.subject());
        String text = nz(h.text());
        String head = text.length() > 6000 ? text.substring(0, 6000) : text;

        StatementType type = typeOf(filename + " " + subject, head);
        String institution = institutionOf(h.sender(), filename, subject, head);
        String mask = maskOf(filename + "\n" + subject + "\n" + head);

        LocalDate[] period = periodOf(head);
        LocalDate statementDate = labelledDate(head, STATEMENT_DATE);
        if (period[0] == null) {
            YearMonth ym = monthHint(subject + " " + filename);
            if (ym != null) { period = new LocalDate[]{ym.atDay(1), ym.atEndOfMonth()}; }
        }
        return new Meta(type, institution, mask, period[0], period[1], statementDate);
    }

    // ------------------------------------------------------------------ type

    private static final Map<StatementType, List<Pattern>> TYPE_PATTERNS = new LinkedHashMap<>();

    private static void type(StatementType t, String... regexes) {
        List<Pattern> ps = new ArrayList<>();
        for (String r : regexes) ps.add(Pattern.compile(r, Pattern.CASE_INSENSITIVE));
        TYPE_PATTERNS.put(t, ps);
    }

    static {
        type(StatementType.CREDIT_CARD,
            "credit\\s*card\\s*(statement|bill)", "card\\s*statement", "total\\s*amount\\s*due", "minimum\\s*(amount\\s*)?due",
            "card\\s*(no|number|ending)", "payment\\s*due\\s*date", "credit\\s*limit");
        type(StatementType.MF_CAS,
            "consolidated\\s*account\\s*statement", "\\bcas\\b", "\\bcams\\b", "kfin(tech)?|karvy", "mf\\s*central",
            "mutual\\s*fund", "\\bfolio\\b", "\\bnav\\b");
        type(StatementType.DEMAT,
            "demat", "statement\\s*of\\s*holdings?", "\\bnsdl\\b", "\\bcdsl\\b", "\\bdp\\s*id\\b", "client\\s*id", "\\bbo\\s*id\\b");
        type(StatementType.BROKER,
            "contract\\s*note", "trade\\s*(book|summary|confirmation)", "ledger\\s*statement", "holdings?\\s*statement",
            "zerodha|groww|upstox|angel\\s*(one|broking)|icici\\s*direct|m\\.?stock|dhan|5paisa|kotak\\s*securities|hdfc\\s*securities|sharekhan|motilal");
        type(StatementType.LOAN,
            "loan\\s*(account\\s*)?statement", "home\\s*loan", "personal\\s*loan", "car\\s*loan", "amorti[sz]ation", "\\bemi\\b",
            "principal\\s*outstanding", "loan\\s*account");
        type(StatementType.FD,
            "fixed\\s*deposit", "\\bfd\\s*(statement|advice|receipt)", "term\\s*deposit", "deposit\\s*receipt", "recurring\\s*deposit");
        type(StatementType.BANK,
            "(bank|account)\\s*statement", "statement\\s*of\\s*account", "savings\\s*account", "current\\s*account",
            "e-?statement", "opening\\s*balance", "closing\\s*balance", "withdrawal", "narration");
    }

    static StatementType typeOf(String nameAndSubject, String text) {
        StatementType best = StatementType.OTHER;
        int bestScore = 0;
        for (var e : TYPE_PATTERNS.entrySet()) {
            int score = 0;
            for (Pattern p : e.getValue()) {
                if (p.matcher(nameAndSubject).find()) score += 3;   // what the sender called it counts most
                if (p.matcher(text).find()) score += 1;
            }
            if (score > bestScore) { best = e.getKey(); bestScore = score; }
        }
        // A weak, text-only guess is not worth showing as a fact.
        return bestScore >= 2 ? best : StatementType.OTHER;
    }

    // ------------------------------------------------------------------ institution

    private static final Map<String, Pattern> INSTITUTIONS = new LinkedHashMap<>();

    private static void inst(String name, String regex) {
        INSTITUTIONS.put(name, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
    }

    static {
        inst("HDFC Bank", "\\bhdfc\\s*bank\\b|\\bhdfcbank\\b");
        inst("ICICI Bank", "\\bicici\\s*bank\\b|\\bicicibank\\b");
        inst("State Bank of India", "\\bstate\\s*bank\\s*of\\s*india\\b|\\bsbi\\s*(card|bank)?\\b|\\bsbicard\\b");
        inst("Axis Bank", "\\baxis\\s*bank\\b|\\baxisbank\\b");
        inst("Kotak Mahindra Bank", "\\bkotak\\b");
        inst("IndusInd Bank", "\\bindusind\\b");
        inst("Yes Bank", "\\byes\\s*bank\\b");
        inst("IDFC FIRST Bank", "\\bidfc\\b");
        inst("Punjab National Bank", "\\bpunjab\\s*national\\b|\\bpnb\\b");
        inst("Bank of Baroda", "\\bbank\\s*of\\s*baroda\\b|\\bbob\\s*card\\b");
        inst("Canara Bank", "\\bcanara\\b");
        inst("Federal Bank", "\\bfederal\\s*bank\\b");
        inst("RBL Bank", "\\brbl\\b");
        inst("AU Small Finance Bank", "\\bau\\s*(small\\s*finance|bank)\\b");
        inst("American Express", "\\bamerican\\s*express\\b|\\bamex\\b");
        inst("Standard Chartered", "\\bstandard\\s*chartered\\b");
        inst("CAMS", "\\bcams\\b|camsonline");
        inst("KFintech", "\\bkfin(tech)?\\b|\\bkarvy\\b");
        inst("MF Central", "\\bmf\\s*central\\b");
        inst("NSDL", "\\bnsdl\\b");
        inst("CDSL", "\\bcdsl\\b");
        inst("Zerodha", "\\bzerodha\\b");
        inst("Groww", "\\bgroww\\b");
        inst("Upstox", "\\bupstox\\b");
        inst("Angel One", "\\bangel\\s*(one|broking)\\b");
        inst("ICICI Direct", "\\bicici\\s*direct\\b");
        inst("m.Stock", "\\bm\\.?stock\\b|\\bmstock\\b");
        inst("Dhan", "\\bdhan\\b");
    }

    public static String institutionOf(String sender, String filename, String subject, String text) {
        if (sender != null && !sender.isBlank()) {
            try {
                String domain = ClassificationCandidate.email(sender, null, null).senderDomain();
                if (domain != null) {
                    var known = IssuerDomainRegistry.issuerFor(domain);
                    if (known.isPresent()) return known.get();
                }
            } catch (RuntimeException ignored) { /* an odd From header is not worth failing a statement over */ }
        }
        String hay = nz(filename) + "\n" + nz(subject) + "\n" + (text == null ? "" : text.length() > 2500 ? text.substring(0, 2500) : text);
        for (var e : INSTITUTIONS.entrySet()) {
            if (e.getValue().matcher(hay).find()) return e.getKey();
        }
        return null;
    }

    // ------------------------------------------------------------------ account / card mask

    private static final Pattern MASKED = Pattern.compile("(?i)(?:[x*•#]{2,}[\\s\\-]*(?:[x*•#]{2,}[\\s\\-]*)*|ending\\s*(?:with|in|:)?\\s*|last\\s*4\\s*digits?\\s*:?\\s*)(\\d{4})(?!\\d)");
    private static final Pattern LABELLED = Pattern.compile(
        "(?i)(?:a/c|acct\\.?|account|card|folio|client)\\s*(?:no\\.?|number|#|id)?\\s*[:\\-]?\\s*([0-9][0-9 \\-]{5,24}[0-9])");

    /** "XXXX1234" from whatever shows the last four digits; null when nothing does. */
    public static String maskOf(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher m = MASKED.matcher(text);
        if (m.find()) return "XXXX" + m.group(1);
        m = LABELLED.matcher(text);
        if (m.find()) {
            String digits = m.group(1).replaceAll("\\D", "");
            if (digits.length() >= 6) return "XXXX" + digits.substring(digits.length() - 4);
        }
        return null;
    }

    /** Last four digits of any account-like string, in the same "XXXX1234" shape. */
    public static String maskNumber(String raw) {
        if (raw == null) return null;
        String digits = raw.replaceAll("\\D", "");
        if (digits.length() < 4) return null;
        return "XXXX" + digits.substring(digits.length() - 4);
    }

    // ------------------------------------------------------------------ dates

    private static final String DATE = "(\\d{1,2}[\\-/ .](?:\\d{1,2}|[A-Za-z]{3,9})[\\-/ .,]*\\d{2,4}|\\d{4}-\\d{2}-\\d{2})";
    private static final Pattern RANGE = Pattern.compile(
        "(?i)(?:period|from|statement\\s*period|for\\s*the\\s*period)?\\s*:?\\s*" + DATE + "\\s*(?:to|till|until|through|[\\-–—])\\s*" + DATE);
    private static final Pattern STATEMENT_DATE = Pattern.compile(
        "(?i)statement\\s*date\\s*[:\\-]?\\s*" + DATE);

    private static final DateTimeFormatter[] FORMATS = {
        DateTimeFormatter.ofPattern("d/M/uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d-M-uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d.M.uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d/M/uu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d-M-uu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM, uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d-MMMM-uuuu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d-MMM-uu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM uu", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("d/MMM/uuuu", Locale.ENGLISH), DateTimeFormatter.ISO_LOCAL_DATE
    };

    static LocalDate parseDate(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replaceAll("\\s+", " ").replaceAll("[,.]+$", "");
        for (DateTimeFormatter f : FORMATS) {
            try {
                LocalDate d = LocalDate.parse(s, f);
                if (d.getYear() >= 1990 && d.getYear() <= LocalDate.now().getYear() + 1) return d;
            } catch (DateTimeParseException ignored) { /* try the next layout */ }
        }
        return null;
    }

    static LocalDate[] periodOf(String text) {
        LocalDate[] none = {null, null};
        if (text == null) return none;
        Matcher m = RANGE.matcher(text);
        while (m.find()) {
            LocalDate a = parseDate(m.group(1)), b = parseDate(m.group(2));
            if (a != null && b != null && !b.isBefore(a) && a.plusYears(2).isAfter(b)) return new LocalDate[]{a, b};
        }
        return none;
    }

    private static LocalDate labelledDate(String text, Pattern p) {
        if (text == null) return null;
        Matcher m = p.matcher(text);
        return m.find() ? parseDate(m.group(1)) : null;
    }

    private static final Pattern MONTH_YEAR = Pattern.compile(
        "(?i)\\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)[\\s_\\-.,']*((?:19|20)\\d{2})\\b");
    private static final Pattern YEAR_MONTH = Pattern.compile("\\b((?:19|20)\\d{2})[-_](0[1-9]|1[0-2])\\b");

    /** "April 2024" / "Apr_2024" / "2024-04" in a subject or file name: the month the statement covers. */
    static YearMonth monthHint(String s) {
        if (s == null) return null;
        Matcher m = MONTH_YEAR.matcher(s);
        if (m.find()) {
            Month month = monthOf(m.group(1));
            if (month != null) return YearMonth.of(Integer.parseInt(m.group(2)), month);
        }
        m = YEAR_MONTH.matcher(s);
        if (m.find()) return YearMonth.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
        return null;
    }

    private static Month monthOf(String name) {
        String p = name.substring(0, 3).toUpperCase(Locale.ENGLISH);
        for (Month m : Month.values()) if (m.name().startsWith(p)) return m;
        return null;
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
