package com.marketai.identity.service;

import com.marketai.document.classify.IssuerDomainRegistry;

import java.util.List;
import java.util.Map;

/**
 * Statement-password formats an issuer publishes for itself, so a locked statement from that
 * issuer is tried with them even when the email text did not name the format. Each entry is the
 * issuer's own documented rule, one strategy per rule; nothing here widens into permutations.
 */
public final class IssuerPasswordRules {

    private static final Map<String, List<PasswordStrategy>> RULES = Map.of(
        // HDFC Bank card e-statements: first 4 letters of the embossed name in capitals + DDMM of birth.
        "HDFC Bank", List.of(PasswordStrategy.NAME_FIRST4_UPPER_PLUS_DDMM));

    private IssuerPasswordRules() {}

    /** The documented strategies for the issuer behind this sender/provider domain; empty when none. */
    public static List<PasswordStrategy> forDomain(String senderOrProviderDomain) {
        if (senderOrProviderDomain == null || senderOrProviderDomain.isBlank()) return List.of();
        return IssuerDomainRegistry.issuerFor(senderOrProviderDomain.trim().toLowerCase(java.util.Locale.ROOT))
            .map(i -> RULES.getOrDefault(i, List.of()))
            .orElse(List.of());
    }

    /**
     * The rule an issuer's statement emails of this kind state, used only when the email body itself
     * could not be read for one ({@link EmailPasswordRuleParser} comes first). Keyed on the sending
     * address, since one institution writes different rules from different mailers: CAMS mails its own
     * consolidated statements from donotreply@ (a password the investor chose) and fund houses'
     * statements of account from enq_*@ (the PAN).
     *
     * @param sender the From header or bare address
     */
    public static StatementPasswordRule fallbackRule(String sender, String subject) {
        if (sender == null || sender.isBlank()) return null;
        String s = sender.toLowerCase(java.util.Locale.ROOT);
        String subj = subject == null ? "" : subject.toLowerCase(java.util.Locale.ROOT);
        if (s.contains("camsonline.") || s.contains("kfintech.")) {
            if (subj.contains("mailback") || s.contains("donotreply@camsonline")) return StatementPasswordRule.MAILBACK_CUSTOM;
            if (subj.contains("statement of account")) return StatementPasswordRule.PAN_UPPER;
            return null;
        }
        if (s.contains("corporatenetbanking") && s.contains("hdfcbank")) return StatementPasswordRule.ACCOUNT_FIRST6;
        if (s.contains("statements@axis.bank.in") || s.contains("statements@axisbank.com")) return StatementPasswordRule.NAME4_CUSTOMERID9;
        return null;
    }

    /**
     * Document-scoped published strategies followed by any issuer-wide rules for this domain,
     * deduplicated in priority order (e.g. Mirae/m.Stock contract notes -> uppercase PAN).
     */
    public static List<PasswordStrategy> forDocument(String senderOrProviderDomain, String subject, String documentType) {
        List<PasswordStrategy> contractNote = BrokerPdfPasswordCandidates.forContractNote(
            senderOrProviderDomain, subject, documentType);
        List<PasswordStrategy> domainRules = forDomain(senderOrProviderDomain);
        if (contractNote.isEmpty()) return domainRules;
        if (domainRules.isEmpty()) return contractNote;
        java.util.ArrayList<PasswordStrategy> out = new java.util.ArrayList<>(contractNote);
        for (PasswordStrategy s : domainRules) {
            if (!out.contains(s)) out.add(s);
        }
        return java.util.Collections.unmodifiableList(out);
    }
}
