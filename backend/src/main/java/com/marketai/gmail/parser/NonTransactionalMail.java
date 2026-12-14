package com.marketai.gmail.parser;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Mail that is plainly not a transaction, recognised from its subject (and, when known, its body)
 * without a model call: promotions, job alerts, sign-in notices, delivery notices that state no
 * amount, listed-company results and AGM notices, and complaint or dispute threads.
 *
 * <p>Deliberately narrow. Each rule needs wording that marks the mail as that kind, and a mail
 * that states a completed payment ("debited", "payment successful", an order total) is never
 * matched by the promotion, security or delivery rules, so a real charge cannot be dropped by a
 * subject line that happens to sound like an offer. The reason returned is what gets recorded
 * against the email, so the decision can be audited.
 */
public final class NonTransactionalMail {

    private NonTransactionalMail() {}

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    // A completed payment or a charge: any of this and the mail may be a real transaction.
    private static final Pattern PAYMENT_STATED = Pattern.compile(
        "\\b(debited|credited|payment[^.\\n]{0,40}\\b(successful|received|made|done|completed)|paid (via|using|by|to)|"
            + "amount (paid|charged|debited)|order (total|summary|value|amount)|bill (total|amount)|grand total|invoice|"
            + "receipt|txn|transaction (id|no|ref|number)|upi ref|utr|charged to|has been charged|purchase of)\\b", FLAGS);

    private static final Pattern PROMO_SUBJECT = Pattern.compile(
        "\\b(only|just|flat|upto|up to|extra|save|get)\\s+(?:(?:₹|rs\\.?|inr)\\s*)?\\d[\\d,]*\\s*(%|off|cashback|for|on)\\b|"
            + "\\d+\\s*%\\s*off|\\bdiscounts?\\b|\\bcoupons?\\b|\\bfree delivery\\b|\\blimited[- ]time\\b|\\bhurry\\b|"
            + "\\bshop now\\b|\\border now\\b|\\bnew arrivals?\\b|\\bfestive (offers?|sale|deals?)\\b|refer (and|&) earn|"
            + "you('ve| have) won|\\b(mega|big|biggest|flash) sale\\b|\\bsale (is )?(live|on|ends)\\b|don'?t miss|"
            + "ends (today|tonight|soon)|cashback offer|craving", FLAGS);

    private static final Pattern JOB_ALERT = Pattern.compile(
        "\\bnew\\b[^\\n]{0,50}\\bjobs?\\b|\\bjobs? (alert|alerts|posted|matching|recommended|for you|opening)|\\bjob alert|\\bhiring\\b.*\\bapply\\b|"
            + "\\b(is|are) hiring\\b|recommended jobs|\\bvacanc(y|ies)\\b", FLAGS);

    private static final Pattern SECURITY_NOTICE = Pattern.compile(
        "new (sign-?in|log-?in|device|browser) |\\bnew (sign-?in|log-?in)\\b|sign-?in (attempt|alert|from)|security alert|"
            + "verification code|one[- ]time (password|code|pin)|\\botp\\b|password (reset|changed)|reset your password|"
            + "confirm your (email|account)|verify your (email|account|identity)|suspicious (activity|login|sign)|"
            + "login (alert|attempt|from)|two-?factor|2fa|your account (was|has been) (accessed|signed)", FLAGS);

    private static final Pattern DELIVERY = Pattern.compile(
        "\\b(order|package|parcel|shipment|item|delivery)\\b[^\\n]{0,80}\\b(delivered|dispatched|shipped|out for delivery|"
            + "arriving|on its way|on the way|reached|attempted)\\b|\\bdelivered\\b|\\bout for delivery\\b|rate your (order|delivery)", FLAGS);

    private static final Pattern CANCELLATION_NOTICE = Pattern.compile(
        "^\\s*cancel(?:led|ed)?\\s+ticket\\b|\\bticket\\s+cancell?ation\\b", FLAGS);

    private static final Pattern TRAVEL_NOTICE = Pattern.compile(
        "\\bhotel\\s+booking\\s+voucher\\b|\\bprice\\s+(?:change|drop|alert|tracker|update)s?\\b|"
            + "\\bprices?\\s+(?:for|on)\\b[^\\n]{0,80}\\b(?:hotel|flight)s?\\b", FLAGS);

    private static final Pattern COMPANY_NOTICE = Pattern.compile(
        "financial results?|\\bunaudited\\b|\\baudited (financial|results)|\\bagm\\b|annual general meeting|extra-?ordinary general meeting|\\begm\\b|"
            + "e-?voting|postal ballot|board meeting|earnings (call|conference)|analyst(s)?[ /]+(and )?investor|investor (meet|presentation|call)|"
            + "annual report|shareholders'? meeting|outcome of (the )?board|trading window|newspaper (publication|advertisement)|"
            + "integrated filing|corporate governance report|shareholding pattern", FLAGS);

    private static final Pattern THREAD_PREFIX = Pattern.compile("^\\s*((re|fw|fwd)\\s*:\\s*)+", FLAGS);
    private static final Pattern DISPUTE_WORDS = Pattern.compile(
        "\\b(escalat\\w*|dispute[sd]?|complaint|grievance|ombudsman|legal notice)\\b|"
            + "\\b(amount|payment|money|refund)\\s+(is\\s+|was\\s+|has\\s+)?(not|yet to be)\\s+(been\\s+)?(credited|received|reflect\\w*)", FLAGS);

    /** A depository's periodic holdings statement: it lists balances and states no payment. */
    private static final Pattern DEMAT_STATEMENT = Pattern.compile(
        "\\b(quarterly|monthly|annual)?\\s*demat account statement\\b|\\bstatement of (demat )?holdings\\b|\\bholding statement\\b", FLAGS);

    private static final Pattern INVOICE_SUBJECT = Pattern.compile("\\b(gst|tax) invoice\\b", FLAGS);
    private static final Pattern DISPUTE_SUBJECT = Pattern.compile(
        "formal escalation|dispute regarding|regarding (the |my )?dispute|complaint regarding|grievance regarding", FLAGS);

    // An amount with a currency mark, or a figure with paise.
    private static final Pattern AMOUNT = Pattern.compile("(rs\\.?|inr|₹)\\s?\\d|\\d[\\d,]*\\.\\d{2}(?!\\d)", FLAGS);

    /**
     * Why this mail is not a transaction, or empty when it might be one.
     *
     * @param body the mail's text when known (may be null for an item already in the review queue,
     *             where its quoted evidence is passed instead)
     */
    public static Optional<String> reasonFor(String from, String subject, String body) {
        String s = subject == null ? "" : subject.trim();
        if (s.isEmpty()) return Optional.empty();
        String text = body == null ? "" : body;
        boolean paymentStated = PAYMENT_STATED.matcher(text).find();

        if (isDisputeThread(s)) {
            return Optional.of("Not a transaction — a complaint, escalation or dispute thread; no payment is stated in it.");
        }
        if (DEMAT_STATEMENT.matcher(s).find()) {
            return Optional.of("Not a transaction — a depository's statement of holdings; the trades are booked from the contract notes.");
        }
        if (COMPANY_NOTICE.matcher(s).find() && !paymentStated) {
            return Optional.of("Not a transaction — a listed company's results, meeting or filing notice.");
        }
        if (JOB_ALERT.matcher(s).find() && !paymentStated) {
            return Optional.of("Not a transaction — a job alert.");
        }
        if (SECURITY_NOTICE.matcher(s).find() && !paymentStated) {
            return Optional.of("Not a transaction — a sign-in, verification or security notice.");
        }
        if (DELIVERY.matcher(s).find() && !paymentStated && !AMOUNT.matcher(text).find()) {
            return Optional.of("Not a transaction — a delivery notice that states no amount.");
        }
        if (CANCELLATION_NOTICE.matcher(s).find() && !paymentStated && !AMOUNT.matcher(text).find()) {
            return Optional.of("Not a transaction — a ticket cancellation notice that states no payment or refund amount.");
        }
        if (TRAVEL_NOTICE.matcher(s).find() && !paymentStated) {
            return Optional.of("Not a transaction — a travel voucher or price-change notice with no payment stated.");
        }
        if (PROMO_SUBJECT.matcher(s).find() && !paymentStated && !isBankSender(from)) {
            return Optional.of("Not a transaction — a marketing or promotional email; no payment was made.");
        }
        return Optional.empty();
    }

    /** A reply or forward whose subject is about a complaint, escalation or dispute, or names one outright. */
    static boolean isDisputeThread(String subject) {
        if (DISPUTE_SUBJECT.matcher(subject).find()) return true;
        return THREAD_PREFIX.matcher(subject).find() && DISPUTE_WORDS.matcher(subject).find();
    }

    /** Whether the subject is a reply or forward about a complaint, escalation or dispute. */
    public static boolean isDisputeThreadSubject(String subject) {
        return subject != null && isDisputeThread(subject);
    }

    /** A tax invoice for a charge the bank has already debited: the invoice itself moves no money. */
    public static boolean isInvoiceSubject(String subject) {
        return subject != null && INVOICE_SUBJECT.matcher(subject).find();
    }

    private static boolean isBankSender(String from) {
        if (from == null) return false;
        String f = from.toLowerCase(Locale.ROOT);
        int at = f.lastIndexOf('@');
        if (at < 0) return false;
        return BankAlertParsers.isBank(f.substring(at + 1).replaceAll("[>\\s]", ""));
    }
}
