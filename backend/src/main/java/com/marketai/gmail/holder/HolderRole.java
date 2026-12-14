package com.marketai.gmail.holder;

/** Whose statement a locked document is, as far as its email shows. */
public enum HolderRole {
    /** The user's own. */
    SELF,
    /** Someone else in the household (the inbox also receives a parent's or spouse's statements). */
    FAMILY,
    /** Nothing in the email says. */
    UNKNOWN;

    public static HolderRole parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
