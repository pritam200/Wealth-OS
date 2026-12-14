package com.marketai.learning;

import com.marketai.gmail.ledger.FinancialEventLedger;

import java.util.regex.Pattern;

/**
 * Hides identifiers in text that is kept for learning while leaving the amounts and dates the learning is about.
 * Long digit runs are cut to their last four by the ledger's masker; shorter ones are cut when they follow a word
 * that says they are an account, folio, card or reference number.
 */
public final class LearningMask {

    private static final Pattern LABELLED_ID = Pattern.compile(
        "(?i)\\b(a/c|acct?|account|folio|card|ref(?:erence)?|utr|txn|transaction id|id)(\\s*(?:no\\.?|number|#|:|-)?\\s*)([x*•]*)(\\d{5,})");
    private static final Pattern MASKED_RUN = Pattern.compile("(?i)\\b[x*•]{2,}\\d+");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    private LearningMask() { }

    public static String mask(String s) {
        if (s == null) return null;
        String out = FinancialEventLedger.mask(s);
        out = LABELLED_ID.matcher(out).replaceAll(m -> {
            String d = m.group(4);
            return m.group(1) + m.group(2) + "••••" + d.substring(d.length() - 4);
        });
        out = MASKED_RUN.matcher(out).replaceAll(m -> {
            String g = m.group();
            return "••••" + g.substring(Math.max(0, g.length() - 4));
        });
        return EMAIL.matcher(out).replaceAll("•••@•••");
    }
}
