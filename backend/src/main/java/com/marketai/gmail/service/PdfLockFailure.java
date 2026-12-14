package com.marketai.gmail.service;

/**
 * Why a locked statement is still locked. The messages are kept on the statement; the code is the
 * stable form for the screen, which otherwise could only say "saved password failed" for every cause.
 */
public final class PdfLockFailure {

    public static final String WRONG_PASSWORD_MESSAGE =
        "The password that was tried did not open this statement — enter the right one below.";
    public static final String KEY_CHANGED_MESSAGE = "Saved passwords and PAN/date of birth cannot be read: they were "
        + "encrypted with a different key than the server uses now (PDF_PASSWORD_ENC_KEY changed). Restore the old key, "
        + "or enter a password once (and re-save PAN and date of birth under Financial Identity) — locked statements "
        + "are then retried automatically.";
    public static final String KEY_TEMPORARY_MESSAGE = "The server is running with a temporary encryption key "
        + "(PDF_PASSWORD_ENC_KEY is not set and gmail.env was not found), so passwords saved earlier cannot be read. "
        + "Set the key and restart, or enter a password once to save it again — locked statements are then retried "
        + "automatically.";

    /** Lead of the message for a statement whose email states a rule the app could not satisfy itself. */
    public static final String RULE_PREFIX = "Statement locked — its email says the password is: ";

    private PdfLockFailure() {}

    /** A stable code for a PASSWORD_FAILED statement; null for any other status. */
    public static String codeOf(String status, String resultSummary) {
        if (!"PASSWORD_FAILED".equals(status)) return null;
        if (resultSummary == null) return "WRONG_PASSWORD";
        if (resultSummary.startsWith("Saved passwords and PAN/date of birth cannot be read")) return "ENCRYPTION_KEY_CHANGED";
        if (resultSummary.startsWith("The server is running with a temporary encryption key")) return "ENCRYPTION_KEY_TEMPORARY";
        if (resultSummary.contains("PAN, which is not saved yet") || resultSummary.contains("date of birth, which is not")) {
            return "IDENTITY_MISSING";
        }
        if (resultSummary.startsWith("Statement locked — the password format could not be determined")) return "FORMAT_UNKNOWN";
        if (resultSummary.startsWith(RULE_PREFIX) && !resultSummary.contains("It was tried")) return "PASSWORD_NEEDED";
        return "WRONG_PASSWORD";
    }

    public static boolean isKeyProblem(String status, String resultSummary) {
        String code = codeOf(status, resultSummary);
        return code != null && code.startsWith("ENCRYPTION_KEY");
    }
}
