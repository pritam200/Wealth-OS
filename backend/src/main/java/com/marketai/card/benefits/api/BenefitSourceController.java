package com.marketai.card.benefits.api;

import com.marketai.auth.entity.User;
import com.marketai.auth.service.AdminAccess;
import com.marketai.card.benefits.api.BenefitDtos.SourceDto;
import com.marketai.card.benefits.api.BenefitDtos.SourceRequest;
import com.marketai.card.benefits.domain.CardBenefitSource;
import com.marketai.card.benefits.domain.DocumentKind;
import com.marketai.card.benefits.domain.SourceFormat;
import com.marketai.card.benefits.fetch.FetchPolicy;
import com.marketai.card.benefits.product.CardProductRegistry;
import com.marketai.card.benefits.repo.CardBenefitSourceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * The official sources the refresh reads, editable by an administrator. A URL is accepted only if
 * it passes the same allowlist the fetcher enforces, so this endpoint cannot be used to point the
 * server at an arbitrary site.
 */
@RestController
@RequestMapping("/api/cards/benefits/sources")
public class BenefitSourceController {

    private final CardBenefitSourceRepository sources;
    private final FetchPolicy policy;
    private final AdminAccess admin;

    public BenefitSourceController(CardBenefitSourceRepository sources, FetchPolicy policy, AdminAccess admin) {
        this.sources = sources; this.policy = policy; this.admin = admin;
    }

    @GetMapping
    public List<SourceDto> list(@AuthenticationPrincipal User user) {
        admin.require(user);
        return sources.findAllByOrderByIssuerAscProductKeyAscIdAsc().stream().map(BenefitSourceController::dto).toList();
    }

    @PostMapping
    public SourceDto create(@AuthenticationPrincipal User user, @RequestBody SourceRequest req) {
        admin.require(user);
        CardBenefitSource s = CardBenefitSource.builder().seeded(false).urlVerified(false).build();
        apply(s, req, true);
        return dto(sources.save(s));
    }

    @PutMapping("/{id}")
    public SourceDto update(@AuthenticationPrincipal User user, @PathVariable Long id, @RequestBody SourceRequest req) {
        admin.require(user);
        CardBenefitSource s = sources.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String oldUrl = s.getUrl();
        apply(s, req, false);
        if (!s.getUrl().equals(oldUrl)) {
            s.setContentHash(null); s.setEtag(null); s.setLastModifiedHeader(null);
            s.setUrlVerified(req.urlVerified() != null && req.urlVerified()); s.setLastOutcome(null); s.setLastError(null); s.setConsecutiveFailures(0);
        }
        s.setSeeded(false);
        return dto(sources.save(s));
    }

    @DeleteMapping("/{id}")
    public void delete(@AuthenticationPrincipal User user, @PathVariable Long id) {
        admin.require(user);
        // Disabled, not deleted: a deleted seed would be re-created at the next start.
        sources.findById(id).ifPresent(s -> { s.setEnabled(false); s.setUpdatedAt(Instant.now()); sources.save(s); });
    }

    private void apply(CardBenefitSource s, SourceRequest r, boolean creating) {
        if (r == null) throw bad("Request body is required");
        if (creating || r.issuer() != null) {
            String issuer = r.issuer() == null ? "" : r.issuer().trim().toUpperCase(Locale.ROOT);
            if (!CardProductRegistry.ISSUER_DOMAINS.containsKey(issuer)) throw bad("Unknown issuer; one of " + CardProductRegistry.ISSUER_DOMAINS.keySet());
            s.setIssuer(issuer);
        }
        if (r.productKey() != null) {
            String pk = r.productKey().isBlank() ? null : r.productKey().trim().toUpperCase(Locale.ROOT);
            if (pk != null && CardProductRegistry.byKey(pk).filter(p -> p.issuer().equals(s.getIssuer())).isEmpty()) {
                throw bad("Unknown product for " + s.getIssuer());
            }
            s.setProductKey(pk);
        }
        if (creating || r.url() != null) {
            if (r.url() == null) throw bad("url is required");
            URI uri;
            try { uri = URI.create(r.url().trim()); } catch (IllegalArgumentException e) { throw bad("Not a valid URL"); }
            String domain = r.allowedDomain() != null ? r.allowedDomain().trim().toLowerCase(Locale.ROOT)
                : s.getAllowedDomain() != null ? s.getAllowedDomain() : CardProductRegistry.ISSUER_DOMAINS.get(s.getIssuer());
            policy.rejectStatic(uri, domain).ifPresent(why -> { throw bad("URL refused: " + why); });
            s.setUrl(r.url().trim());
            s.setAllowedDomain(domain);
            if (r.sourceType() == null && creating) {
                s.setSourceType(uri.getPath() != null && uri.getPath().toLowerCase(Locale.ROOT).endsWith(".pdf") ? SourceFormat.PDF : SourceFormat.HTML);
            }
        } else if (r.allowedDomain() != null) {
            String domain = r.allowedDomain().trim().toLowerCase(Locale.ROOT);
            policy.rejectStatic(URI.create(s.getUrl()), domain).ifPresent(why -> { throw bad("Domain refused: " + why); });
            s.setAllowedDomain(domain);
        }
        if (r.sourceType() != null) s.setSourceType(parse(SourceFormat.class, r.sourceType()));
        if (creating || r.documentKind() != null) {
            s.setDocumentKind(r.documentKind() == null ? DocumentKind.PRODUCT_PAGE : parse(DocumentKind.class, r.documentKind()));
        }
        if (r.label() != null) s.setLabel(r.label().length() > 200 ? r.label().substring(0, 200) : r.label());
        if (r.enabled() != null) s.setEnabled(r.enabled());
        // The refresh only requests a verified URL, so an admin confirms an address is official by sending true.
        if (r.urlVerified() != null) s.setUrlVerified(r.urlVerified());
        s.setUpdatedAt(Instant.now());
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String v) {
        try { return Enum.valueOf(type, v.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw bad("Invalid " + type.getSimpleName() + ": " + v); }
    }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }

    private static SourceDto dto(CardBenefitSource s) {
        return new SourceDto(s.getId(), s.getIssuer(), s.getProductKey(), s.getDocumentKind().name(), s.getLabel(), s.getUrl(),
            s.getSourceType().name(), s.getAllowedDomain(), s.isEnabled(), s.isUrlVerified(), s.isSeeded(),
            s.getLastFetchedAt(), s.getLastChangedAt(), s.getHttpStatus(), s.getLastOutcome(), s.getLastError(), s.getConsecutiveFailures());
    }
}
