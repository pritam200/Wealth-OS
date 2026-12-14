package com.marketai.card.benefits.fetch;

import com.marketai.card.benefits.CardBenefitsProperties;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Decides whether the refresh may request a URL. The rules are deliberately narrower than "any
 * public site": https only, the standard port, no credentials in the URL, a host on the allowlist
 * (or a subdomain of an entry), the host inside the source's own allowed domain, and every address
 * it resolves to a public one. The same check runs on every redirect hop, so an allowed page cannot
 * bounce the fetcher to another site or to an internal address.
 *
 * <p>Residual risk: the name is resolved here and again by the HTTP client, so a hostile DNS server
 * could answer differently the second time. With only the bank domains allowlisted that needs the
 * bank's own DNS to be hostile; the address check is a second layer, not the first.
 */
@Component
public class FetchPolicy {

    private final List<String> allowedDomains;
    private final HostResolver resolver;

    @org.springframework.beans.factory.annotation.Autowired
    public FetchPolicy(CardBenefitsProperties props) {
        this(props.getAllowedDomains(), HostResolver.SYSTEM);
    }

    public FetchPolicy(List<String> allowedDomains, HostResolver resolver) {
        this.allowedDomains = allowedDomains.stream().map(d -> d.trim().toLowerCase(Locale.ROOT)).filter(d -> !d.isEmpty()).toList();
        this.resolver = resolver;
    }

    /** Empty when the URL may be fetched; otherwise why not. Includes the DNS check. */
    public Optional<String> reject(URI uri, String sourceDomain) {
        Optional<String> r = rejectStatic(uri, sourceDomain);
        if (r.isPresent()) return r;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        try {
            InetAddress[] addresses = resolver.resolve(host);
            if (addresses == null || addresses.length == 0) return Optional.of("host did not resolve");
            for (InetAddress a : addresses) {
                if (!isPublic(a)) return Optional.of("host resolves to a non-public address");
            }
        } catch (UnknownHostException e) {
            return Optional.of("host did not resolve");
        }
        return Optional.empty();
    }

    /** The checks that need no network: scheme, port, credentials, host and domain. Used to validate a source before saving it. */
    public Optional<String> rejectStatic(URI uri, String sourceDomain) {
        if (uri == null) return Optional.of("no URL");
        if (!"https".equalsIgnoreCase(uri.getScheme())) return Optional.of("only https URLs are fetched");
        if (uri.getUserInfo() != null) return Optional.of("URLs with credentials are refused");
        if (uri.getPort() != -1 && uri.getPort() != 443) return Optional.of("only the standard https port is allowed");
        String host = uri.getHost();
        if (host == null || host.isBlank()) return Optional.of("URL has no host");
        host = host.toLowerCase(Locale.ROOT);
        if (isIpLiteral(host)) return Optional.of("IP addresses are not allowed as hosts");
        if (!onAllowlist(host)) return Optional.of("host " + host + " is not on the allowed-domain list");
        if (sourceDomain == null || sourceDomain.isBlank() || !within(host, sourceDomain.trim().toLowerCase(Locale.ROOT))) {
            return Optional.of("host " + host + " is outside the source's allowed domain");
        }
        return Optional.empty();
    }

    /** Whether {@code domain} is itself on the allowlist (or inside an entry) — for validating a source before saving it. */
    public boolean domainAllowed(String domain) {
        return domain != null && !domain.isBlank() && onAllowlist(domain.trim().toLowerCase(Locale.ROOT));
    }

    private boolean onAllowlist(String host) {
        return allowedDomains.stream().anyMatch(d -> within(host, d));
    }

    private static boolean within(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("[0-9.]+") || host.startsWith("[");
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xFF, o1 = b[1] & 0xFF;
            if (o0 == 0) return false;                              // 0.0.0.0/8
            if (o0 == 100 && o1 >= 64 && o1 <= 127) return false;  // CGNAT, includes cloud metadata ranges
            if (o0 == 169 && o1 == 254) return false;
            if (o0 >= 224) return false;                            // multicast, reserved, broadcast
            if (o0 == 192 && o1 == 0 && (b[2] & 0xFF) == 0) return false;
            if (o0 == 198 && (o1 == 18 || o1 == 19)) return false;  // benchmarking
        } else if (b.length == 16) {
            if ((b[0] & 0xFE) == 0xFC) return false;                // unique local fc00::/7
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { mapped = false; break; }
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
                byte[] v4 = {b[12], b[13], b[14], b[15]};
                try { return isPublic(InetAddress.getByAddress(v4)); } catch (UnknownHostException e) { return false; }
            }
        }
        return true;
    }
}
