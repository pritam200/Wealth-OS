package com.marketai.identity.service;

/**
 * The password instruction a locked statement's email gives, worded for whoever it belongs to: "your"
 * for the user, the holder's first name for a family member. Describes the format only, never a value.
 */
public final class PasswordRuleHints {

    private PasswordRuleHints() {}

    /**
     * @param self        whether the statement is the user's own
     * @param holderFirst the holder's first name when not the user's (null words it as "the holder's")
     * @param issuer      the institution's display name ("HDFC Bank"), or null
     * @param accountTail the last digits of the account or folio the email names, or null
     */
    public static String describe(StatementPasswordRule rule, StatementPasswordRule alternate, boolean self,
                                  String holderFirst, String issuer, String accountTail) {
        if (rule == null) return null;
        String whose = self ? "your" : holderFirst != null && !holderFirst.isBlank() ? holderFirst + "'s" : "the holder's";
        String main = phrase(rule, whose, issuer, accountTail);
        if (alternate == null) return main;
        return switch (alternate) {
            case NAME4_CUSTOMERID9 -> main + ", or the same 4 letters + " + whose + " 9-digit " + orBank(issuer) + " Customer ID";
            case NAME4_DDMM -> main + ", or the same 4 letters + " + whose + " birth day and month (DDMM)";
            case FOLIO_NUMBER -> main + " (" + whose + " folio number" + ending(accountTail) + " if no PAN is registered on the folio)";
            default -> main + ", or " + phrase(alternate, whose, issuer, accountTail);
        };
    }

    private static String phrase(StatementPasswordRule rule, String whose, String issuer, String tail) {
        String cap = Character.toUpperCase(whose.charAt(0)) + whose.substring(1);
        return switch (rule) {
            case PAN_UPPER -> cap + " PAN in capital letters";
            case NAME4_DDMM -> "First 4 letters of " + whose + " name in capitals + " + whose + " birth day and month (DDMM)";
            case NAME4_CUSTOMERID9 -> "First 4 letters of " + whose + " name in capitals + " + whose + " 9-digit "
                + orBank(issuer) + " Customer ID";
            case ACCOUNT_FIRST6 -> "First 6 digits of " + whose + (issuer != null ? " " + issuer : "") + " account number" + ending(tail);
            case MAILBACK_CUSTOM -> "The password " + (whose.equals("your") ? "you" : whose.replace("'s", "")) + " set when requesting this "
                + (issuer != null ? issuer + " " : "") + "mailback statement";
            case FOLIO_NUMBER -> cap + " folio number" + ending(tail);
        };
    }

    private static String ending(String tail) {
        return tail == null || tail.isBlank() ? "" : " ending " + tail;
    }

    private static String orBank(String issuer) {
        return issuer == null ? "bank" : issuer;
    }
}
