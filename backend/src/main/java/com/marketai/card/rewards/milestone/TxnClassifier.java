package com.marketai.card.rewards.milestone;

import com.marketai.card.service.CardCatalog;
import com.marketai.expense.entity.ExpenseCategory;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Sorts a transaction into the buckets issuers include or exclude from milestone spend. It reads only
 * the category and the merchant / description text, so it errs toward the narrower reading: a line it
 * cannot place is an ordinary purchase, and a line that looks like a fee is never counted.
 */
public final class TxnClassifier {

    private TxnClassifier() {}

    private static final Pattern FEE = Pattern.compile(
        "\\b(annual|membership|joining|renewal|processing|late payment|late|over ?limit|convenience|finance|interest|"
            + "foreclosure|pre-?closure|forex mark-?up|markup|statement|cheque|check return|redemption|rental|surcharge|"
            + "sms alert|duplicate)\\s+(fee|fees|charge|charges)\\b"
            + "|\\b(igst|cgst|sgst)\\b|\\bfinance charges?\\b|\\binterest (charged|debited)\\b|\\bfee reversal\\b");
    private static final Pattern RENT = Pattern.compile("\\brent\\b");
    private static final Pattern CASH = Pattern.compile("\\b(atm|cash withdrawal|cash advance|cash on call)\\b");
    private static final Pattern EMI = Pattern.compile(
        "\\b(emi|smartemi|easyemi|dial an emi|dial-an-emi|converted to emi|loan on card|balance transfer)\\b");

    /** Credits that are money moving, not a purchase being undone. */
    private static final Pattern PAYMENT_LIKE = Pattern.compile(
        "\\b(payment|thank you|neft|imps|rtgs|autopay|auto debit|received|bbps|cred club|bill desk|billdesk|repayment)\\b");
    private static final Pattern REWARD_LIKE = Pattern.compile(
        "\\b(cashback|cash back|reward|redemption|points|statement credit|gyftr)\\b");
    private static final Pattern FEE_CREDIT = Pattern.compile(
        "\\b(fee|fees|charge|charges|interest|gst|waiver|waived)\\b");

    public static TxnKind kind(ExpenseCategory category, String text) {
        String t = lower(text);
        if (category == ExpenseCategory.BANK_CHARGES || FEE.matcher(t).find()) return TxnKind.FEE;
        if (CASH.matcher(t).find()) return TxnKind.CASH;
        if (category == ExpenseCategory.EMI || EMI.matcher(t).find()) return TxnKind.EMI;
        return TxnKind.SPEND;
    }

    /** Whether a statement credit is a refund of a purchase rather than a payment, reward or fee credit. */
    public static boolean isPurchaseRefund(String text) {
        String t = lower(text);
        return !PAYMENT_LIKE.matcher(t).find() && !REWARD_LIKE.matcher(t).find() && !FEE_CREDIT.matcher(t).find();
    }

    /** Earn-engine category for an expense: the merchant first, then the expense category. */
    public static String category(ExpenseCategory category, String merchant, String text) {
        String t = lower(text);
        if (RENT.matcher(t).find()) return "Rent";
        String byMerchant = CardCatalog.merchantToCategory(merchant == null || merchant.isBlank() ? text : merchant);
        if (byMerchant != null) return byMerchant;
        if (category == null) return "Other";
        return switch (category) {
            case FOOD, FOOD_DELIVERY, RESTAURANT_OUTING -> "Dining";
            case GROCERIES -> "Groceries";
            case FUEL -> "Fuel";
            case TRAVEL -> "Travel";
            case BILLS -> "Utilities";
            case ENTERTAINMENT -> "Entertainment";
            case UPI -> "UPI";
            default -> "Other";
        };
    }

    /** Category for a statement line, which carries its own free-text category. */
    public static String lineCategory(String category, String merchant) {
        String byMerchant = CardCatalog.merchantToCategory(merchant);
        if (byMerchant != null) return byMerchant;
        if (category == null) return "Other";
        for (String c : CardCatalog.CATEGORIES) if (c.equalsIgnoreCase(category)) return c;
        return category.equalsIgnoreCase("Food") ? "Dining" : "Other";
    }

    private static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
