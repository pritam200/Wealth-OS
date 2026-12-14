package com.marketai.card.benefits.fetch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Fetch policy: allowlist and SSRF guard")
class FetchPolicyTest {

    private static final String DOMAIN = "indusind.bank.in";

    private static InetAddress ip(String literal) {
        try { return InetAddress.getByName(literal); } catch (UnknownHostException e) { throw new IllegalStateException(e); }
    }

    /** Resolves every name from the table; anything absent does not resolve. */
    private static FetchPolicy policy(Map<String, String> dns) {
        return new FetchPolicy(List.of("hdfcbank.com", "indusind.bank.in"), host -> {
            String a = dns.get(host);
            if (a == null) throw new UnknownHostException(host);
            return new InetAddress[] {ip(a)};
        });
    }

    private final FetchPolicy ok = policy(Map.of("www.indusind.bank.in", "203.0.113.10", "indusind.bank.in", "203.0.113.10"));

    @Test
    void allowsHttpsOnAnAllowedDomainAndItsSubdomains() {
        assertThat(ok.reject(URI.create("https://www.indusind.bank.in/in/en/personal/cards/credit-card/legend-credit-card.html"), DOMAIN)).isEmpty();
        assertThat(ok.reject(URI.create("https://indusind.bank.in/x.pdf"), DOMAIN)).isEmpty();
    }

    @Test
    void refusesPlainHttp() {
        assertThat(ok.reject(URI.create("http://www.indusind.bank.in/x"), DOMAIN)).hasValueSatisfying(s -> assertThat(s).contains("https"));
    }

    @Test
    void refusesHostsOffTheAllowlist() {
        assertThat(ok.reject(URI.create("https://evil.example.com/x"), DOMAIN)).isPresent();
        assertThat(ok.reject(URI.create("https://indusind.com/x"), DOMAIN)).isPresent();
    }

    @Test
    void refusesLookalikeDomains() {
        assertThat(ok.reject(URI.create("https://indusind.bank.in.evil.com/x"), DOMAIN)).isPresent();
        assertThat(ok.reject(URI.create("https://notindusind.bank.in/x"), DOMAIN)).isPresent();
        assertThat(ok.reject(URI.create("https://evil.com/?https://www.indusind.bank.in/"), DOMAIN)).isPresent();
    }

    @Test
    void refusesCredentialsAndOddPorts() {
        assertThat(ok.reject(URI.create("https://user:pw@www.indusind.bank.in/x"), DOMAIN)).isPresent();
        assertThat(ok.reject(URI.create("https://www.indusind.bank.in:8443/x"), DOMAIN)).isPresent();
    }

    @Test
    void refusesIpLiteralsEvenIfAllowlisted() {
        assertThat(policy(Map.of()).reject(URI.create("https://127.0.0.1/x"), "127.0.0.1")).isPresent();
        assertThat(ok.reject(URI.create("https://169.254.169.254/latest/meta-data"), DOMAIN)).isPresent();
        assertThat(ok.reject(URI.create("https://[::1]/x"), DOMAIN)).isPresent();
    }

    @Test
    void refusesAnAllowedNameThatResolvesToAPrivateAddress() {
        for (String privateIp : List.of("127.0.0.1", "10.1.2.3", "192.168.0.5", "172.16.4.4", "169.254.169.254",
            "100.100.100.200", "0.0.0.0", "fd00::1", "::1", "::ffff:10.0.0.1")) {
            FetchPolicy p = policy(Map.of("www.indusind.bank.in", privateIp));
            assertThat(p.reject(URI.create("https://www.indusind.bank.in/x"), DOMAIN))
                .as(privateIp).hasValueSatisfying(s -> assertThat(s).contains("non-public"));
        }
    }

    @Test
    void refusesWhenAnyOfSeveralAddressesIsPrivate() {
        FetchPolicy p = new FetchPolicy(List.of("indusind.bank.in"),
            host -> new InetAddress[] {ip("203.0.113.10"), ip("10.0.0.1")});
        assertThat(p.reject(URI.create("https://www.indusind.bank.in/x"), DOMAIN)).isPresent();
    }

    @Test
    void refusesAHostThatDoesNotResolve() {
        assertThat(policy(Map.of()).reject(URI.create("https://www.indusind.bank.in/x"), DOMAIN)).isPresent();
    }

    @Test
    void aSourceCannotWidenItsOwnDomainBeyondTheGlobalAllowlist() {
        FetchPolicy p = policy(Map.of("evil.example.com", "203.0.113.9"));
        assertThat(p.reject(URI.create("https://evil.example.com/x"), "evil.example.com")).isPresent();
        assertThat(p.domainAllowed("evil.example.com")).isFalse();
        assertThat(p.domainAllowed("www.hdfcbank.com")).isTrue();
    }

    @Test
    void aSourceCannotUseAnotherAllowlistedBanksHost() {
        FetchPolicy p = policy(Map.of("www.hdfcbank.com", "203.0.113.11"));
        assertThat(p.reject(URI.create("https://www.hdfcbank.com/x"), DOMAIN))
            .hasValueSatisfying(s -> assertThat(s).contains("outside the source's allowed domain"));
    }
}
