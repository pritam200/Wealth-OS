package com.marketai.charges.service;

import com.marketai.charges.domain.ChargeCategory;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides, from the words of one narration, whether it is a bank or institution charge and which
 * kind. Rules are plain regular expressions over a normalised narration, tried in order; the first
 * to match wins and its id and the matched words are returned, so every result can be explained.
 *
 * <p>Two things keep it from calling ordinary spending a charge. A narration must contain a charge
 * word next to a bank-specific term ("ANNUAL FEE", "SMS CHRG"), not just a fee word; and narrations
 * about schools, restaurants, rent and the like are never classified. A weak match (only a generic
 * "CHARGES" or "FEE") returns low confidence, which the caller shows as a possible charge for the
 * user to confirm instead of counting it.
 */
public final class ChargeClassifier {

    private ChargeClassifier() {}

    /** Where the narration came from, which changes which rules are trusted. */
    public enum Origin { EXPENSE, CARD_LINE, BANK_ROW, BROKER }

    public static final double DETECTED_THRESHOLD = 0.7;

    public record Match(ChargeCategory category, String ruleId, String evidence, double confidence, boolean gstLine) {
        public boolean possible() { return confidence < DETECTED_THRESHOLD; }
    }

    private record Rule(String id, ChargeCategory category, Pattern pattern, double confidence, Set<Origin> only,
                        boolean needsCardContext, boolean ambiguousForExpense, boolean gst) {}

    private static final String C = "(?:CHG|CHGS|CHRG|CHRGS|CHARGE|CHARGES|CHARGED)";
    private static final String F = "(?:FEE|FEES)";
    private static final String CF = "(?:CHG|CHGS|CHRG|CHRGS|CHARGE|CHARGES|CHARGED|FEE|FEES)";
    private static final Set<Origin> BANKISH = EnumSet.of(Origin.CARD_LINE, Origin.BANK_ROW, Origin.BROKER);
    private static final Set<Origin> BROKERISH = EnumSet.of(Origin.BANK_ROW, Origin.BROKER);
    private static final Set<Origin> NOT_EXPENSE = EnumSet.of(Origin.CARD_LINE, Origin.BANK_ROW, Origin.BROKER);

    private static final Pattern NOT_A_BANK_CHARGE = Pattern.compile("\\b(?:SCHOOL|TUITION|COLLEGE|EXAM|EXAMS|UNIVERSITY|"
        + "COACHING|ADMISSION|HOSPITAL|CLINIC|DOCTOR|CONSULTATION|HOTEL|RESORT|RESTAURANT|CAFE|DELIVERY|SHIPPING|COURIER|"
        + "TOLL|PARKING|SOCIETY|FLAT|RENT|PROPERTY|REGISTRATION|GYM|CLUB|WEDDING|ADVOCATE|LAWYER|CONVENIENCE|PLATFORM|"
        + "CLASSES|TRAINING|COURSE)\\b");

    private static final Pattern CARD_WORDS = Pattern.compile("\\b(?:CARD|CREDIT|CC|VISA|MASTERCARD|RUPAY|AMEX|DINERS)\\b");
    private static final Pattern FUND_WORDS = Pattern.compile("\\b(?:MF|MUTUAL|FUND|FUNDS|SIP|NAV|SCHEME|FOLIO)\\b");

    private static final List<Rule> RULES = new ArrayList<>();

    private static void rule(String id, ChargeCategory cat, String regex, double conf) {
        RULES.add(new Rule(id, cat, Pattern.compile(regex), conf, Set.of(), false, false, false));
    }

    private static void rule(String id, ChargeCategory cat, String regex, double conf, Set<Origin> only) {
        RULES.add(new Rule(id, cat, Pattern.compile(regex), conf, only, false, false, false));
    }

    private static void cardRule(String id, ChargeCategory cat, String regex, double conf) {
        RULES.add(new Rule(id, cat, Pattern.compile(regex), conf, Set.of(), true, false, false));
    }

    private static void ambiguousRule(String id, ChargeCategory cat, String regex, double conf) {
        RULES.add(new Rule(id, cat, Pattern.compile(regex), conf, Set.of(), false, true, false));
    }

    static {
        RULES.add(new Rule("gst.tax-code", ChargeCategory.GST_ON_CHARGES,
            Pattern.compile("\\b(?:IGST|CGST|SGST|UTGST)\\b"), 0.95, Set.of(), false, false, true));
        RULES.add(new Rule("gst.on-charges", ChargeCategory.GST_ON_CHARGES,
            Pattern.compile("\\bGST (?:ON|AT|CHG|CHGS|CHRG|CHARGES?|DEBIT|DR)\\b|\\bSERVICE TAX\\b|\\bGST (?:AMT|AMOUNT)\\b"),
            0.9, Set.of(), false, false, true));

        rule("min-balance", ChargeCategory.MIN_BALANCE_PENALTY,
            "\\b(?:MIN|MINIMUM) (?:AVG |AVERAGE )?(?:BAL|BALANCE)(?: [A-Z]+){0,3}? " + CF + "\\b"
                + "|\\b(?:MIN|MINIMUM) (?:AVG |AVERAGE )?(?:BAL|BALANCE) (?:PENALTY|PENAL)\\b"
                + "|\\b(?:AMB|MAB|AQB|QAB|NMB)(?: NON MAINT[A-Z]*)? (?:" + CF + "|PENALTY|PENAL)\\b"
                + "|\\bNON ?MAINT(?:ENANCE)? (?:OF )?(?:MIN|MINIMUM|AMB|AVG|AVERAGE)\\b", 0.92);

        rule("debit-card-fee", ChargeCategory.DEBIT_CARD_ANNUAL_FEE,
            "\\b(?:DEBIT CARD|DCARD|D CARD|ATM CARD|ATM DEBIT CARD|DC)(?: [A-Z]+){0,2}? "
                + "(?:ANNUAL|ANN|YEARLY|AMC|RENEWAL|ISSUANCE|REPLACEMENT|" + CF + ")\\b", 0.88);

        cardRule("card-joining-fee", ChargeCategory.CREDIT_CARD_JOINING_FEE,
            "\\b(?:JOINING|JOIN|ISSUANCE|ENROLMENT|ENROLLMENT|WELCOME|ACTIVATION|ONE TIME MEMBERSHIP|FIRST YEAR)"
                + "(?: (?:ANNUAL|MEMBERSHIP|CARD))? " + CF + "\\b", 0.85);

        cardRule("card-annual-fee", ChargeCategory.CREDIT_CARD_ANNUAL_FEE,
            "\\b(?:ANNUAL(?: MEMBERSHIP)?|YEARLY|ANN|RENEWAL|MEMBERSHIP RENEWAL|CARD ANNUAL|CARD RENEWAL) " + F + "\\b"
                + "|\\bANNUAL MEMBERSHIP\\b|\\bMEMBERSHIP RENEWAL\\b|\\bCARD RENEWAL\\b|\\bANNUAL " + C + "\\b", 0.88);

        rule("demat-amc", ChargeCategory.DEMAT_AMC,
            "\\b(?:DEMAT|DP|CDSL|NSDL|BO)(?: ACCOUNT| ACCT)? (?:AMC|ANNUAL MAINT[A-Z]*|ANNUAL|MAINT[A-Z]*)\\b"
                + "|\\bAMC " + CF + "\\b|\\bDP AMC\\b|\\bANNUAL MAINT[A-Z]* " + CF + "\\b", 0.9);
        rule("demat-charges", ChargeCategory.DEMAT_AMC, "\\bDEMAT " + CF + "\\b", 0.75, BANKISH);

        rule("late-payment", ChargeCategory.LATE_PAYMENT_FEE,
            "\\b(?:LATE|LT) (?:PAYMENT|PMT|PAY)(?: [A-Z]+)?? (?:" + CF + "|PENALTY)\\b|\\bLATE (?:" + CF + "|PENALTY)\\b"
                + "|\\bLPF\\b|\\bPENAL (?:" + CF + "|INTEREST)\\b|\\bOVERDUE (?:" + CF + "|INTEREST|PENALTY)\\b"
                + "|\\bDELAYED PAYMENT " + CF + "\\b", 0.92);

        rule("interest-charged", ChargeCategory.INTEREST_CHARGES,
            "\\b(?:FINANCE|FIN|INTEREST|INT|INTT) " + C + "\\b|\\bINTEREST (?:CHARGED|DEBITED|DEBIT)\\b"
                + "|\\bINTEREST ON (?:OUTSTANDING|OVERDUE|REVOLVING|CASH ADVANCE|UNPAID)\\b"
                + "|\\bREVOLVING (?:CREDIT )?(?:INTEREST|FINANCE)\\b", 0.9);

        rule("forex-markup", ChargeCategory.FOREIGN_CURRENCY_MARKUP,
            "\\b(?:FOREIGN CURR[A-Z]*|FOREIGN EXCHANGE|FOREX|FCY|FX|CROSS CURR[A-Z]*|INTL|INTERNATIONAL|DCC)"
                + "(?: [A-Z]+){0,2}? (?:MARKUP|MARK UP|TXN FEE|TRANSACTION FEE|COMMISSION|" + CF + ")\\b"
                + "|\\bCURRENCY CONVERSION (?:" + CF + "|MARKUP)\\b|\\bMARKUP (?:" + CF + ")\\b", 0.9);

        rule("atm-charge", ChargeCategory.ATM_WITHDRAWAL_CHARGE,
            "\\bATM(?: [A-Z]+){0,3}? " + CF + "\\b|\\bEXCESS ATM\\b", 0.9);

        rule("cash-withdrawal-fee", ChargeCategory.CASH_WITHDRAWAL_FEE,
            "\\bCASH (?:WITHDRAWAL|WDL|ADVANCE|ADV|HANDLING|DEPOSIT|TXN|TRANSACTION)(?: [A-Z]+)?? " + CF + "\\b", 0.88);

        rule("fund-transfer-charge", ChargeCategory.FUND_TRANSFER_CHARGE,
            "\\b(?:IMPS|NEFT|RTGS)(?: [A-Z]+)?? (?:" + CF + "|COMM|COMMISSION)\\b"
                + "|\\b" + CF + " (?:FOR|ON) (?:IMPS|NEFT|RTGS)\\b", 0.88);

        rule("upi-charge", ChargeCategory.UPI_CHARGE,
            "\\bUPI(?: [A-Z]+)?? (?:" + CF + "|MDR)\\b|\\bMDR " + CF + "\\b", 0.85);

        rule("sms-alert", ChargeCategory.SMS_ALERT_CHARGE,
            "\\bSMS(?: [A-Z]+){0,2}? " + CF + "\\b|\\bALERTS? " + CF + "\\b|\\bSMS ALERTS?\\b", 0.9);

        rule("cheque-return", ChargeCategory.CHEQUE_RETURN,
            "\\b(?:CHQ|CHEQUE|CHECK|CHEQ)(?: [A-Z]+)?? (?:RTN|RETURN|RETURNED|BOUNCE|BOUNCED|DISHONOU?R(?:ED)?)"
                + "(?: [A-Z]+){0,2}? (?:" + CF + "|PENALTY)\\b", 0.92);
        rule("cheque-return-bare", ChargeCategory.CHEQUE_RETURN,
            "\\b(?:CHQ|CHEQUE|CHEQ) (?:RTN|RETURN|RETURNED|BOUNCE|BOUNCED|DISHONOU?R(?:ED)?)\\b", 0.55, BROKERISH);

        rule("nach-return", ChargeCategory.NACH_ECS_RETURN,
            "\\b(?:NACH|ECS|ACH|ENACH|MANDATE|AUTO DEBIT|EMI|SI|STANDING INSTRUCTION)(?: [A-Z]+){0,2}? "
                + "(?:RTN|RETURN|RETURNED|BOUNCE|BOUNCED|DISHONOU?R(?:ED)?|FAIL|FAILED|FAILURE|REJECT|REJECTED|UNPAID)"
                + "(?: [A-Z]+){0,2}? (?:" + CF + "|PENALTY)\\b", 0.92);
        rule("nach-return-bare", ChargeCategory.NACH_ECS_RETURN,
            "\\b(?:NACH|ECS|ACH) (?:RTN|RETURN|RETURNED|BOUNCE|BOUNCED)\\b", 0.55, BROKERISH);

        rule("loan-charge", ChargeCategory.LOAN_CHARGE,
            "\\b(?:PREPAYMENT|PRE PAYMENT|FORECLOSURE|PART ?PAYMENT|FLOATING RATE CONVERSION|CERSAI|PRE ?CLOSURE|"
                + "LOAN)(?: [A-Z]+)?? (?:" + CF + "|PENALTY)\\b|\\bBOUNCE " + CF + "\\b", 0.85);

        ambiguousRule("processing-fee", ChargeCategory.PROCESSING_FEE,
            "\\b(?:PROC|PROCESSING|PROCESS|ADMIN|ADMINISTRATION|ADMINISTRATIVE|SETUP|SET UP|SERVICING) " + CF + "\\b", 0.85);

        rule("brokerage", ChargeCategory.BROKERAGE_STATUTORY,
            "\\b(?:STT|SECURITIES TRANSACTION TAX|SEBI (?:TURNOVER|FEE|" + CF + ")|BROKERAGE|DP (?:" + CF + ")|CTT|IPFT)\\b",
            0.88);
        rule("statutory-levies", ChargeCategory.BROKERAGE_STATUTORY,
            "\\b(?:STAMP DUTY|EXCHANGE TXN|EXCH TXN|EXCHANGE TRANSACTION|TRANSACTION CHARGES?|CLEARING CHARGES?)\\b",
            0.85, BROKERISH);

        rule("account-maintenance", ChargeCategory.ACCOUNT_MAINTENANCE,
            "\\b(?:ACCOUNT|ACCT|SB|SAVINGS|CASA)(?: [A-Z]+)?? (?:MAINT|MAINTENANCE|MAINTAINANCE)\\b"
                + "|\\b(?:ACCOUNT|ACCT) " + CF + "\\b|\\b(?:QUARTERLY|QTRLY|HALF YEARLY|ANNUAL) (?:ACCOUNT )?" + C + "\\b",
            0.9);
        rule("maintenance-charges", ChargeCategory.ACCOUNT_MAINTENANCE,
            "\\bMAINT(?:ENANCE)? " + CF + "\\b", 0.8, NOT_EXPENSE);

        rule("other-bank-deduction", ChargeCategory.OTHER_BANK_DEDUCTION,
            "\\b(?:BANK|DEBIT ADJ|DEBIT ADJUSTMENT|STATEMENT|DUPLICATE STATEMENT|PASSBOOK|CHEQUE BOOK|CHQ BOOK|DD|"
                + "DEMAND DRAFT|STOP PAYMENT|SIGNATURE|CERTIFICATE|ABB|COLLECTION|LOCKER|SWIFT|OVERLIMIT|OVER LIMIT|"
                + "INOPERATIVE|DORMANT) " + CF + "\\b", 0.85);
        rule("service-charge", ChargeCategory.OTHER_BANK_DEDUCTION,
            "\\b(?:SERVICE|MISC|MISCELLANEOUS|OTHER) " + CF + "\\b", 0.75, NOT_EXPENSE);

        rule("generic-fee-or-charge", ChargeCategory.OTHER_BANK_DEDUCTION,
            "\\b(?:CHG|CHGS|CHRG|CHRGS|CHARGES|FEE|FEES)\\b", 0.5, BANKISH);
        rule("generic-abbreviation", ChargeCategory.OTHER_BANK_DEDUCTION,
            "\\b(?:CHG|CHGS|CHRG|CHRGS)\\b", 0.5, EnumSet.of(Origin.EXPENSE));
    }

    /**
     * Classifies one narration. {@code bankChargeHint} is true for an expense the mail parser already
     * filed as a bank charge: it lets a charge with no recognisable wording still count.
     */
    public static Optional<Match> classify(String narration, Origin origin, boolean bankChargeHint) {
        String text = normalise(narration);
        if (text.isEmpty()) return Optional.empty();
        if (NOT_A_BANK_CHARGE.matcher(text).find()) return Optional.empty();
        boolean cardContext = origin == Origin.CARD_LINE || CARD_WORDS.matcher(text).find();
        boolean fundContext = FUND_WORDS.matcher(text).find();

        for (Rule r : RULES) {
            if (!r.only().isEmpty() && !r.only().contains(origin)) continue;
            Matcher m = r.pattern().matcher(text);
            if (!m.find()) continue;
            double conf = r.confidence();
            if (r.needsCardContext() && !cardContext) conf = Math.min(conf, 0.5);
            if (r.ambiguousForExpense() && (origin == Origin.EXPENSE || origin == Origin.CARD_LINE) && !bankChargeHint) conf = Math.min(conf, 0.6);
            if (r.category() == ChargeCategory.BROKERAGE_STATUTORY && fundContext && origin == Origin.EXPENSE) conf = Math.min(conf, 0.5);
            if (bankChargeHint && conf < DETECTED_THRESHOLD && conf >= 0.5) conf = 0.75;
            return Optional.of(new Match(r.category(), r.id(), "matched “" + m.group().trim() + "”", conf, r.gst()));
        }

        if (origin == Origin.BANK_ROW && !fundContext && Pattern.compile("\\bAMC\\b").matcher(text).find()) {
            return Optional.of(new Match(ChargeCategory.DEMAT_AMC, "amc-bare", "matched “AMC”", 0.55, false));
        }
        if (bankChargeHint) {
            return Optional.of(new Match(ChargeCategory.OTHER_BANK_DEDUCTION, "hint.filed-as-bank-charge",
                "filed as a bank charge when the email was read", 0.75, false));
        }
        return Optional.empty();
    }

    /** Upper-cases and strips a narration down to words, so rules need not care about punctuation. */
    static String normalise(String raw) {
        if (raw == null) return "";
        String s = raw.toUpperCase(Locale.ROOT).replace("A/C", "ACCOUNT").replace("W/D", "WDL");
        s = s.replaceAll("[^A-Z0-9]+", " ").trim();
        return s;
    }

    /**
     * A stable key for "this kind of charge": the narration without digits, dates or reference
     * numbers. A decision made once on "SMS CHRG 0824" applies to "SMS CHRG 0925".
     */
    public static String patternKey(String narration) {
        String s = normalise(narration);
        if (s.isEmpty()) return "";
        List<String> kept = new ArrayList<>();
        for (String tok : s.split(" ")) {
            if (tok.length() < 2) continue;
            if (tok.matches(".*\\d.*")) continue;
            kept.add(tok);
            if (kept.size() >= 8) break;
        }
        String key = String.join(" ", kept);
        return key.length() > 190 ? key.substring(0, 190) : key;
    }
}
