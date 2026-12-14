package com.marketai.charges.service;

import com.marketai.charges.domain.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * A charge found in a source record, before it is stored. The detection steps (classify, pair GST,
 * analyse) read and fill this in turn; none of them touch the database.
 */
public class ChargeCandidate {
    public ChargeSourceType sourceType;
    public Long sourceId;
    public LocalDate date;
    public String institution;
    public String accountMask;
    public String accountLabel;
    public Long cardId;
    public String description;
    /** The amount of the source line itself. */
    public BigDecimal amount = BigDecimal.ZERO;

    public ChargeCategory category;
    public String ruleId;
    public String evidence;
    public double confidence;
    public boolean gstLine;
    public String patternKey;
    public ChargeStatus status = ChargeStatus.DETECTED;

    public BigDecimal base = BigDecimal.ZERO;
    public BigDecimal gst = BigDecimal.ZERO;
    public final StringBuilder gstSources = new StringBuilder();
    /** Set on a GST line that was merged into a base charge, which then represents it. */
    public boolean mergedIntoBase;

    public boolean recurring;
    public boolean expected;
    public final Map<ChargeFlag, String> flags = new EnumMap<>(ChargeFlag.class);

    public Long statementId;
    /** The source records this charge was read from, used to find the statement it came from. */
    public final java.util.List<LinkRef> linkRefs = new java.util.ArrayList<>();
    /** For a card statement line already matched to an expense: that expense. */
    public Long matchedExpenseId;
    /** What the user saw when the charge was flagged as one of their own cards, if it is one. */
    public boolean accountKnown;

    public record LinkRef(com.marketai.statement.domain.LinkedEntityType type, Long id) {}

    public BigDecimal total() { return base.add(gst); }

    public String sourceKey() { return sourceType + ":" + sourceId; }

    public boolean counts() { return status.counts() && !mergedIntoBase; }

    /** Institution and account, lower-cased, used to decide that two charges belong to the same account. */
    public String accountKey() {
        String mask = accountMask == null ? "" : accountMask.trim();
        return instKey(institution) + "|" + mask;
    }

    private static final java.util.Set<String> FILLER = java.util.Set.of("bank", "ltd", "limited", "credit", "card", "cards",
        "financial", "services", "securities", "finance", "of", "the", "and", "co", "pvt", "private");

    /** "HDFC Bank Ltd" and "HDFC" are one institution: lower-case, filler words dropped, first word kept. */
    public static String instKey(String institution) {
        if (institution == null) return "";
        for (String tok : institution.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!tok.isEmpty() && !FILLER.contains(tok)) return tok;
        }
        return "";
    }

    public void addGstSource(String key) {
        if (gstSources.length() > 0) gstSources.append(',');
        gstSources.append(key);
    }
}
