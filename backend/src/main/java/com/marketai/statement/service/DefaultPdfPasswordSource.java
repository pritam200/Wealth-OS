package com.marketai.statement.service;

import com.marketai.document.classify.ClassificationCandidate;
import com.marketai.document.classify.IssuerDomainRegistry;
import com.marketai.gmail.entity.SavedPdfPassword;
import com.marketai.gmail.repository.SavedPdfPasswordRepository;
import com.marketai.gmail.security.PasswordCipher;
import com.marketai.identity.service.FinancialIdentityService;
import com.marketai.identity.service.IssuerPasswordRules;
import com.marketai.identity.service.PasswordStrategy;
import com.marketai.statement.domain.Statement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The passwords the app already holds: the ones the user saved for this institution's statements,
 * then the ones the usual conventions give from the PAN and date of birth they entered. Nothing is
 * logged and nothing new is stored.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DefaultPdfPasswordSource implements PdfPasswordSource {

    private static final List<PasswordStrategy> DERIVED = List.of(
        PasswordStrategy.PAN_UPPERCASE,
        PasswordStrategy.PAN_FIRST4_PLUS_DOB_DDMMYYYY,
        PasswordStrategy.PAN_UPPERCASE_PLUS_DOB_DDMMYYYY,
        PasswordStrategy.DOB_DDMMYYYY);

    private final SavedPdfPasswordRepository saved;
    private final PasswordCipher cipher;
    private final FinancialIdentityService identity;

    @Override
    public List<String> candidates(Long userId, Statement statement, String sender) {
        List<String> out = new ArrayList<>();
        String domain = domainOf(sender);
        String issuer = domain == null ? null : IssuerDomainRegistry.issuerFor(domain).orElse(null);
        try {
            for (SavedPdfPassword sp : saved.findByUserIdOrderByUpdatedAtDescCreatedAtDesc(userId)) {
                String k = sp.getProviderKey();
                if (k == null) continue;
                boolean sameDomain = domain != null && (k.equalsIgnoreCase(domain) || k.endsWith("." + domain) || domain.endsWith("." + k));
                boolean sameIssuer = issuer != null && issuer.equals(IssuerDomainRegistry.issuerFor(k).orElse(null));
                if (!sameDomain && !sameIssuer) continue;
                try {
                    String pw = cipher.decrypt(sp.getEncryptedPassword());
                    if (pw != null && !pw.isBlank() && !out.contains(pw)) out.add(pw);
                } catch (RuntimeException e) {
                    log.debug("A saved password could not be decrypted for user {}", userId);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Saved PDF passwords unavailable for user {}: {}", userId, e.getMessage());
        }
        List<PasswordStrategy> strategies = new ArrayList<>(IssuerPasswordRules.forDomain(domain));
        for (PasswordStrategy s : DERIVED) if (!strategies.contains(s)) strategies.add(s);
        for (PasswordStrategy s : strategies) {
            try {
                identity.derivePassword(userId, s).ifPresent(pw -> { if (!out.contains(pw)) out.add(pw); });
            } catch (RuntimeException ignored) { /* identity not set up: just no candidate */ }
        }
        return out;
    }

    private static String domainOf(String sender) {
        if (sender == null || sender.isBlank()) return null;
        try {
            return ClassificationCandidate.email(sender, null, null).senderDomain();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
