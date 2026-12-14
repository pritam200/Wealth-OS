package com.marketai.gmail.holder;

import com.marketai.ai.audit.repository.AiAuditTrailRepository;
import com.marketai.auth.entity.User;
import com.marketai.auth.repository.UserRepository;
import com.marketai.dataplatform.domain.FinancialAccount;
import com.marketai.dataplatform.repo.FinancialAccountRepository;
import com.marketai.gmail.entity.ExcludedSender;
import com.marketai.gmail.entity.PendingPdf;
import com.marketai.gmail.repository.ExcludedSenderRepository;
import com.marketai.gmail.repository.PendingPdfRepository;
import com.marketai.gmail.service.ExcludedAccounts;
import com.marketai.identity.service.EmailPasswordRuleParser;
import com.marketai.identity.service.FinancialIdentityService;
import com.marketai.identity.service.IssuerPasswordRules;
import com.marketai.identity.service.StatementPasswordRule;
import com.marketai.mf.service.ConfirmedFolios;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Records, on each locked statement, whose it is and which password rule its email states, and sets a
 * family member's statement aside ({@link #FAMILY_HELD}) so it is never tried with a password, never
 * counted as locked and never imported. Reads only what the app already holds: the email body the
 * classifier was shown (kept in the AI audit trail), the user's profile, accounts and exclusions. No
 * Gmail call and no model call.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LockedStatementHolderService {

    /** A family member's statement: kept and listed, never unlocked or imported. */
    public static final String FAMILY_HELD = "FAMILY_HELD";

    static final List<String> LOCKED = List.of("NEEDS_PASSWORD", "PASSWORD_FAILED");
    static final String CLASSIFY_TASK = "EMAIL_LLM_CLASSIFY";
    /** Statements one mailback request sends arrive within minutes of each other. */
    static final Duration MAILBACK_SESSION = Duration.ofMinutes(30);

    private static final Pattern DIGIT_RUN = Pattern.compile("(\\d{3,})(?!.*\\d)");

    private final PendingPdfRepository pendingPdfs;
    private final AiAuditTrailRepository audit;
    private final UserRepository users;
    private final FinancialIdentityService identity;
    private final ExcludedSenderRepository excludedSenders;
    private final ExcludedAccounts excludedAccounts;
    private final FinancialAccountRepository accounts;
    @Autowired(required = false)
    private ConfirmedFolios confirmedFolios;

    /** Everything about the user the detector compares an email with. */
    public StatementHolderDetector.Profile profile(Long userId) {
        String name = users.findById(userId).map(User::getName).orElse(null);
        Set<String> own = new HashSet<>();
        for (FinancialAccount a : accounts.findByOwnerUserId(userId)) {
            if (a.getOwnership() != null && "FAMILY".equals(a.getOwnership().name())) continue;
            String t = lastDigits(a.getMaskedNumber());
            if (t == null) t = lastDigits(a.getAccountKey());
            if (t != null) own.add(t);
        }
        if (confirmedFolios != null) own.addAll(confirmedFolios.suffixes());
        Set<String> family = new HashSet<>(excludedAccounts.scope(userId).accountTails());
        Map<String, String> excluded = new HashMap<>();
        for (ExcludedSender es : excludedSenders.findByUserIdOrderByCreatedAtDesc(userId)) {
            if (es.getPattern() != null) excluded.put(es.getPattern().trim().toLowerCase(Locale.ROOT), es.getLabel());
        }
        return new StatementHolderDetector.Profile(name, m -> identity.panMatchesMasked(userId, m), own, family, excluded);
    }

    /**
     * Checks whether an email or parsed transaction belongs to a family member, keyed strictly on
     * holder identity, folio number, bank account, or excluded sender — never on scheme name.
     */
    public Optional<String> familyHolderReason(Long userId, String sender, String subject, String filename,
                                               String body, String folio, String account) {
        if (userId == null) return Optional.empty();
        ExcludedAccounts.Scope scope = excludedAccounts.scope(userId);
        if (scope.coversSender(sender)) {
            return Optional.of("Sent from an excluded family sender — not imported into your portfolio.");
        }
        if (scope.coversTail(folio)) {
            return Optional.of("Folio ending " + ExcludedAccounts.last4Of(folio)
                + " belongs to a family member — not imported into your portfolio.");
        }
        if (scope.coversTail(account)) {
            return Optional.of("Account ending " + ExcludedAccounts.last4Of(account)
                + " belongs to a family member — not imported into your portfolio.");
        }
        if (scope.coversText(subject) || scope.coversText(body)) {
            String tail = ExcludedAccounts.tailInText(subject);
            if (tail == null) tail = ExcludedAccounts.tailInText(body);
            return Optional.of("References family account or folio ending " + tail
                + " — not imported into your portfolio.");
        }
        StatementHolderDetector.Detection d = StatementHolderDetector.detect(
            new StatementHolderDetector.Input(sender, subject, filename, body), profile(userId));
        if (d.role() == HolderRole.FAMILY) {
            return Optional.of("Belongs to a family member (" + String.join("; ", d.evidence())
                + ") — not imported into your portfolio.");
        }
        return Optional.empty();
    }

    /** The email body the classifier was last shown for this message (header lines included), if kept. */
    public Optional<String> storedBody(Long userId, String gmailMessageId) {
        if (gmailMessageId == null) return Optional.empty();
        return audit.findFirstByUserIdAndReferenceIdAndTaskOrderByIdDesc(userId, gmailMessageId, CLASSIFY_TASK)
            .map(a -> a.getPrompt()).filter(p -> p != null && !p.isBlank());
    }

    /** Annotates a statement being queued, from its email body. Does not save it. */
    public void annotateNew(Long userId, PendingPdf pdf, String body) {
        annotate(userId, pdf, body, profile(userId));
        inheritFromMailbackSession(userId, pdf);
    }

    /**
     * Annotates locked and family-held statements.
     *
     * @param all re-detect every one; otherwise only those never annotated
     * @return how many changed
     */
    public int annotateLocked(Long userId, boolean all) {
        List<String> statuses = new ArrayList<>(LOCKED);
        statuses.add(FAMILY_HELD);
        List<PendingPdf> rows = pendingPdfs.findByUserIdAndStatusInOrderByCreatedAtDesc(userId, statuses).stream()
            .filter(p -> all || p.getHolderRole() == null).toList();
        if (rows.isEmpty()) return 0;
        StatementHolderDetector.Profile profile = profile(userId);
        int changed = 0;
        List<PendingPdf> touched = new ArrayList<>();
        for (PendingPdf pdf : rows) {
            try {
                if (annotate(userId, pdf, storedBody(userId, pdf.getGmailMessageId()).orElse(null), profile)) touched.add(pdf);
            } catch (RuntimeException e) {
                log.warn("Could not work out the holder of pending statement {}: {}", pdf.getId(), e.getMessage());
            }
        }
        for (PendingPdf pdf : rows) {
            if (inheritFromMailbackSession(userId, pdf) && !touched.contains(pdf)) touched.add(pdf);
        }
        for (PendingPdf pdf : touched) {
            pendingPdfs.save(pdf);
            changed++;
        }
        return changed;
    }

    /** Sets holder and rule fields from the email; moves a family member's locked statement to {@link #FAMILY_HELD}. */
    public boolean annotate(Long userId, PendingPdf pdf, String body, StatementHolderDetector.Profile profile) {
        StatementHolderDetector.Detection d = StatementHolderDetector.detect(
            new StatementHolderDetector.Input(pdf.getSender(), pdf.getSubject(), pdf.getFilename(), body), profile);
        EmailPasswordRuleParser.Parsed parsed = EmailPasswordRuleParser.parse(body).orElse(null);
        StatementPasswordRule rule = parsed != null ? parsed.rule() : IssuerPasswordRules.fallbackRule(pdf.getSender(), pdf.getSubject());
        StatementPasswordRule alt = parsed != null ? parsed.alternate() : null;
        String before = fingerprint(pdf);
        pdf.setHolderRole(d.role().name());
        pdf.setHolderNameHash(StatementHolderDetector.nameHash(userId, d.addressee()));
        pdf.setHolderFirstName(d.role() == HolderRole.FAMILY ? d.firstName() : null);
        pdf.setHolderAccountTail(d.accountTail());
        pdf.setPasswordRule(rule == null ? null : rule.name());
        pdf.setPasswordRuleAlt(alt == null ? null : alt.name());
        pdf.setHolderKey(StatementHolderDetector.holderKey(userId, d, rule));
        applyRole(pdf, d.evidence());
        return !before.equals(fingerprint(pdf));
    }

    /**
     * A mailback statement whose own email names nobody takes the holder of a statement the same mailback
     * request sent minutes apart, when every such statement whose holder is known agrees.
     */
    boolean inheritFromMailbackSession(Long userId, PendingPdf pdf) {
        if (!HolderRole.UNKNOWN.name().equals(pdf.getHolderRole())) return false;
        if (!StatementPasswordRule.MAILBACK_CUSTOM.name().equals(pdf.getPasswordRule())) return false;
        if (pdf.getSender() == null || pdf.getCreatedAt() == null) return false;
        List<PendingPdf> session = pendingPdfs.findByUserIdAndSenderAndCreatedAtBetween(userId, pdf.getSender(),
            pdf.getCreatedAt().minus(MAILBACK_SESSION), pdf.getCreatedAt().plus(MAILBACK_SESSION));
        PendingPdf source = null;
        for (PendingPdf other : session) {
            if (Objects.equals(other.getId(), pdf.getId()) || Objects.equals(other.getGmailMessageId(), pdf.getGmailMessageId())) continue;
            if (!StatementPasswordRule.MAILBACK_CUSTOM.name().equals(other.getPasswordRule())) continue;
            HolderRole r = HolderRole.parse(other.getHolderRole());
            if (r == null || r == HolderRole.UNKNOWN) continue;
            if (source != null && (!source.getHolderRole().equals(other.getHolderRole())
                    || !Objects.equals(source.getHolderKey(), other.getHolderKey()))) return false;
            source = other;
        }
        if (source == null) return false;
        pdf.setHolderRole(source.getHolderRole());
        pdf.setHolderKey(source.getHolderKey());
        pdf.setHolderNameHash(source.getHolderNameHash());
        pdf.setHolderFirstName(source.getHolderFirstName());
        applyRole(pdf, List.of("Sent by the same mailback request as " + source.getFilename() + ", whose holder is known"));
        return true;
    }

    /**
     * The full number of one of the user's own accounts or folios ending in {@code tail}, when the app holds
     * it unmasked. Used only to derive a password the email's rule names; never logged or returned by an API.
     */
    public Optional<String> fullNumberEnding(Long userId, String tail) {
        if (tail == null || tail.isBlank()) return Optional.empty();
        for (FinancialAccount a : accounts.findByOwnerUserId(userId)) {
            if (a.getOwnership() != null && "FAMILY".equals(a.getOwnership().name())) continue;
            for (String v : new String[]{a.getAccountKey(), a.getMaskedNumber()}) {
                if (v == null || v.matches(".*[Xx*\\u2022].*")) continue;
                String digits = v.replaceAll("\\D", "");
                if (digits.length() >= 7 && digits.endsWith(tail)) return Optional.of(digits);
            }
        }
        return Optional.empty();
    }

    private static void applyRole(PendingPdf pdf, List<String> evidence) {
        boolean family = HolderRole.FAMILY.name().equals(pdf.getHolderRole());
        if (family && LOCKED.contains(pdf.getStatus())) {
            pdf.setStatus(FAMILY_HELD);
            pdf.setResultSummary(truncate(familySummary(pdf.getHolderFirstName(), evidence)));
        } else if (family && FAMILY_HELD.equals(pdf.getStatus())) {
            pdf.setResultSummary(truncate(familySummary(pdf.getHolderFirstName(), evidence)));
        } else if (!family && FAMILY_HELD.equals(pdf.getStatus())) {
            pdf.setStatus("NEEDS_PASSWORD");
            pdf.setResultSummary(null);
        }
    }

    static String familySummary(String firstName, List<String> evidence) {
        String who = firstName != null ? firstName + " (a family member)" : "a family member";
        return "A statement of " + who + ", not yours: it is not unlocked or imported into your portfolio. "
            + String.join("; ", evidence) + ".";
    }

    private static String fingerprint(PendingPdf p) {
        return String.join("|", String.valueOf(p.getHolderRole()), String.valueOf(p.getHolderKey()), String.valueOf(p.getHolderFirstName()),
            String.valueOf(p.getHolderAccountTail()), String.valueOf(p.getPasswordRule()), String.valueOf(p.getPasswordRuleAlt()),
            String.valueOf(p.getStatus()), String.valueOf(p.getHolderNameHash()), String.valueOf(p.getResultSummary()));
    }

    private static String lastDigits(String value) {
        if (value == null) return null;
        Matcher m = DIGIT_RUN.matcher(value);
        if (!m.find()) return null;
        String d = m.group(1);
        return d.length() > 4 ? d.substring(d.length() - 4) : d;
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 490 ? s : s.substring(0, 490);
    }
}
