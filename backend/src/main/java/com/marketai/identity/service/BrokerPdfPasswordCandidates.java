package com.marketai.identity.service;

import com.marketai.document.classify.DocTypes;
import com.marketai.document.classify.IssuerDomainRegistry;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The password a broker publishes for its own contract notes, applied to contract notes only.
 *
 * <p>m.Stock (Mirae Asset) mails each day's contract note as an encrypted PDF and says in the
 * email: "Use your PAN (in uppercase) to open it." That is the broker's documented rule, so it is
 * tried first for those documents. It is deliberately not offered for anything else, including the
 * same broker's statements and every bank's statements: a PAN tried on a document it was never
 * meant for is a wrong attempt that can only count against the sender's retry limits.
 *
 * <p>Upstox has no entry: its digital contract notes follow a rule stated in the email text, which
 * the email classifier already maps to a strategy for that statement.
 */
public final class BrokerPdfPasswordCandidates {

    /** Issuers (by {@link IssuerDomainRegistry} name) whose contract notes open with the uppercase PAN. */
    private static final Set<String> PAN_CONTRACT_NOTE_ISSUERS = Set.of("m.Stock");

    /** Additional Mirae Asset broker domains whose contract notes follow the same uppercase-PAN rule. */
    private static final Set<String> MIRAE_BROKER_DOMAINS = Set.of("miraeassetcm.com", "miraeasset.com");

    private BrokerPdfPasswordCandidates() {}

    /**
     * The strategies to try before any other for this document, in order; empty when the document
     * is not a contract note from a broker with a published rule.
     *
     * @param senderDomain the sender's domain, or the provider key derived from it
     * @param subject      the email's subject
     * @param documentType the subject-line document kind, when one was recognised
     */
    public static List<PasswordStrategy> forContractNote(String senderDomain, String subject, String documentType) {
        if (senderDomain == null || senderDomain.isBlank()) return List.of();
        if (!isContractNote(subject, documentType)) return List.of();
        String d = senderDomain.trim().toLowerCase(Locale.ROOT);
        boolean panBroker = IssuerDomainRegistry.issuerFor(d)
            .map(PAN_CONTRACT_NOTE_ISSUERS::contains).orElse(false)
            || isMiraeBrokerDomain(d);
        return panBroker ? List.of(PasswordStrategy.PAN_UPPERCASE) : List.of();
    }

    private static boolean isMiraeBrokerDomain(String domain) {
        for (String root : MIRAE_BROKER_DOMAINS) {
            if (domain.equals(root) || domain.endsWith("." + root)) return true;
        }
        return false;
    }

    static boolean isContractNote(String subject, String documentType) {
        if (DocTypes.CONTRACT_NOTE.equalsIgnoreCase(documentType)) return true;
        return subject != null && subject.toLowerCase(Locale.ROOT).contains("contract note");
    }
}
