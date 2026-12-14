package com.marketai.gmail.service;

import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.ledger.EmailFinancialEvent;
import com.marketai.gmail.ledger.EmailFinancialEventRepository;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.mf.service.ConfirmedFolios;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whose money an event is, as far as the user has said: mail from an address the user excluded (a family member's
 * bank alerts) belongs to someone else, and so does any account those alerts name or any folio explicitly disowned
 * via {@code app.mf.family-folio-suffixes}. Rules about SIP mandates, debits and credits key on the account/folio,
 * never on a truncated merchant string or scheme name, so that a debit or redemption from a family member's account
 * or folio can never be attributed to, booked against or counted in the user's holdings.
 */
@Component
@RequiredArgsConstructor
public class ExcludedAccounts {

    private static final Pattern LAST4 = Pattern.compile("(\\d{4})\\s*$");
    private static final Pattern MASKED_ACCOUNT = Pattern.compile(
        "(?i)(?:a/c|acct|account)(?:\\s+(?:no\\.?|number))?\\s*[:\\-]?\\s*[Xx*\\u2022]+\\s*(\\d{4})\\b");
    private static final Pattern FOLIO_TAIL = Pattern.compile(
        "(?i)folio\\s*(?:no\\.?|number)?\\s*[:\\-]?\\s*[Xx*\\u2022]*\\s*\\d*(\\d{4})(?:/\\d+)?\\b");

    private final ExcludedSenderRepository excludedSenders;
    private final EmailFinancialEventRepository events;

    @Autowired(required = false)
    private ConfirmedFolios confirmedFolios;

    @Value("${app.mf.family-folio-suffixes:4720}")
    private String familyFolioSuffixes = "4720";

    /** @param brands lower-case first labels of the excluded sender domains ("axis" for alerts@axis.bank.in) */
    public record Scope(Set<String> domains, Set<String> brands, Set<String> accountTails) {
        public static final Scope NONE = new Scope(Set.of(), Set.of(), Set.of());

        public boolean any() { return !domains.isEmpty() || !accountTails.isEmpty(); }

        public boolean coversProvider(String provider) {
            if (provider == null || provider.isBlank()) return false;
            String norm = provider.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            for (String d : domains) {
                String dn = d.replaceAll("[^a-z0-9]", "");
                if (norm.equals(dn)) return true;
                String brand = d.split("\\.")[0].toLowerCase(Locale.ROOT);
                if (norm.startsWith(brand) && (!dn.contains("bank") || norm.contains("bank"))) return true;
            }
            return false;
        }

        public boolean coversSender(String sender) {
            if (sender == null) return false;
            String s = sender.toLowerCase(Locale.ROOT);
            return domains.stream().anyMatch(s::contains);
        }

        /** Whether an account number or folio string ends in one of the excluded family tails. */
        public boolean coversTail(String accountOrFolio) {
            String tail = last4Of(accountOrFolio);
            return tail != null && accountTails.contains(tail);
        }

        /** Whether free text (subject/body/evidence) names an excluded family account or folio tail. */
        public boolean coversText(String text) {
            String tail = tailInText(text);
            return tail != null && accountTails.contains(tail);
        }

        /** The event came from an excluded sender, or sits on an account or disowned folio those exclusions name. */
        public boolean covers(EmailFinancialEvent e) {
            if (e == null) return false;
            if (coversProvider(e.getStatementProvider())) return true;
            String tail = tailOf(e);
            if (tail != null && accountTails.contains(tail)) return true;
            return coversText(e.getEvidence());
        }
    }

    /**
     * Disowned family folio suffixes currently active (configured via {@code app.mf.family-folio-suffixes},
     * minus any suffix explicitly claimed as the user's own in {@code app.mf.own-folio-suffixes}).
     */
    public Set<String> familyFolioSuffixes() {
        Set<String> out = new LinkedHashSet<>();
        if (familyFolioSuffixes == null || familyFolioSuffixes.isBlank()) return out;
        for (String token : familyFolioSuffixes.split("[,\\s]+")) {
            String suffix = token.replaceAll("[^0-9A-Za-z]", "");
            if (suffix.length() < 4) continue;
            if (confirmedFolios != null && confirmedFolios.matches(suffix)) continue;
            out.add(suffix.length() > 4 ? suffix.substring(suffix.length() - 4) : suffix);
        }
        return out;
    }

    /** The scope for one user; empty only when nothing address-like and no disowned family folio is excluded. */
    public Scope scope(Long userId) {
        if (userId == null) return Scope.NONE;
        Set<String> domains = new HashSet<>();
        for (ExcludedSender es : excludedSenders.findByUserIdOrderByCreatedAtDesc(userId)) {
            String p = es.getPattern() == null ? "" : es.getPattern().trim().toLowerCase(Locale.ROOT);
            int at = p.indexOf('@');
            if (at >= 0 && at < p.length() - 3 && p.indexOf('.', at) > 0) domains.add(p.substring(at + 1));
        }
        Set<String> tails = new HashSet<>(familyFolioSuffixes());
        if (!domains.isEmpty()) {
            Scope bare = new Scope(domains, Set.of(), Set.of());
            List<String> providers = events.findStatementProviders(userId).stream().filter(bare::coversProvider).toList();
            if (!providers.isEmpty()) {
                for (EmailFinancialEvent e : events.findByUserIdAndStatementProviderIn(userId, providers)) {
                    String t = tailOf(e);
                    if (t != null) tails.add(t);
                }
            }
        }
        if (domains.isEmpty() && tails.isEmpty()) return Scope.NONE;
        return new Scope(domains, Set.of(), tails);
    }

    /** Last four digits of an account or folio label (stripping any trailing "/subfolio"). */
    public static String last4Of(String accountOrFolio) {
        if (accountOrFolio == null || accountOrFolio.isBlank()) return null;
        String trimmed = accountOrFolio.trim();
        int slash = trimmed.indexOf('/');
        String base = slash > 0 ? trimmed.substring(0, slash).trim() : trimmed;
        Matcher m = LAST4.matcher(base);
        return m.find() ? m.group(1) : null;
    }

    /** Last four digits of a masked account or folio mentioned inside free text. */
    public static String tailInText(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher acct = MASKED_ACCOUNT.matcher(text);
        if (acct.find()) return acct.group(1);
        Matcher folio = FOLIO_TAIL.matcher(text);
        if (folio.find()) return folio.group(1);
        return null;
    }

    /** Last four digits of the account or folio an event is on, from its account field or its text. */
    public static String tailOf(EmailFinancialEvent e) {
        String acctTail = last4Of(e.getAccount());
        if (acctTail != null) return acctTail;
        return tailInText(e.getEvidence());
    }
}
