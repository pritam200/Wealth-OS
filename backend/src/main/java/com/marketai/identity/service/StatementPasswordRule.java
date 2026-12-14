package com.marketai.identity.service;

/**
 * The password rule a locked statement's own email states, in the issuer's terms. Read from the email
 * body by {@link EmailPasswordRuleParser}; {@link IssuerPasswordRules#fallbackRule} supplies one only
 * when the body is unavailable or says nothing recognisable.
 *
 * <p>Unlike {@link PasswordStrategy}, which lists what can be derived from the identity vault, this
 * also names rules nothing in the app can produce (a customer ID, a password the holder chose), so the
 * screen can say exactly what to type instead of "format unknown".
 */
public enum StatementPasswordRule {

    /** The holder's PAN in capitals (CAMS / KFintech statements of account, most brokers). */
    PAN_UPPER,

    /** First four letters of the holder's name in capitals + day and month of birth (DDMM). */
    NAME4_DDMM,

    /** First four letters of the holder's name in capitals + the bank's 9-digit customer ID. */
    NAME4_CUSTOMERID9,

    /** First six digits of the account number the email names (HDFC corporate NetBanking advices). */
    ACCOUNT_FIRST6,

    /** A password the holder set when requesting the statement (CAMS mailback); never derivable. */
    MAILBACK_CUSTOM,

    /** The folio number (registrars' fallback when no PAN is registered on the folio). */
    FOLIO_NUMBER;

    /** The vault strategy that produces this rule's password for the user themselves, or null when none does. */
    public PasswordStrategy identityStrategy() {
        return switch (this) {
            case PAN_UPPER -> PasswordStrategy.PAN_UPPERCASE;
            case NAME4_DDMM -> PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM;
            default -> null;
        };
    }

    /** Whether a saved password described by {@code hint} was learned under this same rule. */
    public boolean sameRuleAs(String hint) {
        if (hint == null || hint.isBlank()) return false;
        String h = hint.trim();
        if (h.equals(name())) return true;
        PasswordStrategy s = identityStrategy();
        return s != null && (h.equals(s.name()) || h.equalsIgnoreCase(s.describe()));
    }

    public static StatementPasswordRule parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
