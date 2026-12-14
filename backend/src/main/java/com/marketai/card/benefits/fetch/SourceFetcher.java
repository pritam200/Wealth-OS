package com.marketai.card.benefits.fetch;

import com.marketai.card.benefits.CardBenefitsProperties;
import com.marketai.card.benefits.domain.CardBenefitSource;
import com.marketai.card.benefits.domain.SourceFormat;
import com.marketai.card.benefits.domain.SourceOutcome;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fetches one official source: allowlist and address checks on every hop, a polite gap between
 * requests to a host, a conditional GET when the last read gave a validator, and a hash of the
 * readable text so an unchanged page costs no extraction. It reports what happened and writes
 * nothing; the refresh service records the result on the source row.
 *
 * <p>A source whose URL is not verified is refused before anything else, with no DNS lookup and
 * no request: a guessed address is never contacted.
 *
 * <p>A page with no readable text (script-rendered) or a scanned PDF is {@code UNUSABLE}, never an
 * error: the run goes on and the source shows why it gave nothing.
 */
@Component
public class SourceFetcher {

    /** Sleeps between requests; a seam so tests do not wait. */
    @FunctionalInterface
    public interface Sleeper { void sleep(long millis) throws InterruptedException; }

    /** Why a source whose URL was never confirmed official is not requested. */
    public static final String UNVERIFIED_URL = "skipped: unverified URL";

    private final FetchPolicy policy;
    private final HttpTransport transport;
    private final SourceTextExtractor extractor;
    private final CardBenefitsProperties.Fetch cfg;
    private final Sleeper sleeper;
    private final Map<String, Long> lastRequestByHost = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public SourceFetcher(FetchPolicy policy, HttpTransport transport, SourceTextExtractor extractor,
                         CardBenefitsProperties props) {
        this(policy, transport, extractor, props, Thread::sleep);
    }

    public SourceFetcher(FetchPolicy policy, HttpTransport transport, SourceTextExtractor extractor,
                         CardBenefitsProperties props, Sleeper sleeper) {
        this.policy = policy; this.transport = transport; this.extractor = extractor;
        this.cfg = props.getFetch(); this.sleeper = sleeper;
    }

    public FetchResult fetch(CardBenefitSource src) {
        return fetch(src, false);
    }

    /** @param ignoreValidators read the full document even if it is unchanged since the last read */
    public FetchResult fetch(CardBenefitSource src, boolean ignoreValidators) {
        if (!src.isUrlVerified()) {
            return FetchResult.of(SourceOutcome.BLOCKED, null, UNVERIFIED_URL, src.getUrl());
        }
        URI uri;
        try {
            uri = URI.create(src.getUrl().trim());
        } catch (IllegalArgumentException e) {
            return FetchResult.of(SourceOutcome.BLOCKED, null, "not a valid URL", src.getUrl());
        }
        for (int hop = 0; hop <= cfg.getMaxRedirects(); hop++) {
            var rejection = policy.reject(uri, src.getAllowedDomain());
            if (rejection.isPresent()) {
                return FetchResult.of(SourceOutcome.BLOCKED, null, (hop > 0 ? "redirect refused: " : "") + rejection.get(), uri.toString());
            }
            HttpTransport.Response res;
            try {
                politePause(uri.getHost());
                res = transport.get(uri, requestHeaders(src, hop == 0 && !ignoreValidators), cfg.getMaxBytes());
            } catch (HttpTransport.TooLargeException e) {
                return FetchResult.of(SourceOutcome.BLOCKED, null, e.getMessage(), uri.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return FetchResult.of(SourceOutcome.FAILED, null, "interrupted", uri.toString());
            } catch (IOException e) {
                return FetchResult.of(SourceOutcome.FAILED, null, "request failed: " + shorten(e), uri.toString());
            }

            int status = res.status();
            if (status == 304) {
                return new FetchResult(SourceOutcome.UNCHANGED, 304, null, src.getContentHash(),
                    src.getEtag(), src.getLastModifiedHeader(), "not modified", uri.toString());
            }
            if (status >= 300 && status < 400) {
                String loc = res.header("location");
                if (loc == null || loc.isBlank()) {
                    return FetchResult.of(SourceOutcome.FAILED, status, "redirect without a location", uri.toString());
                }
                try {
                    uri = uri.resolve(loc.trim());
                } catch (IllegalArgumentException e) {
                    return FetchResult.of(SourceOutcome.FAILED, status, "redirect to an invalid URL", uri.toString());
                }
                continue;
            }
            if (status != 200) {
                return FetchResult.of(SourceOutcome.FAILED, status, "HTTP " + status, uri.toString());
            }
            return read(src, res, uri, ignoreValidators);
        }
        return FetchResult.of(SourceOutcome.BLOCKED, null, "too many redirects", uri.toString());
    }

    private FetchResult read(CardBenefitSource src, HttpTransport.Response res, URI finalUri, boolean ignoreValidators) {
        String contentType = res.header("content-type");
        boolean pdf = isPdf(res.body(), contentType);
        String text;
        try {
            text = pdf ? extractor.pdf(res.body()) : extractor.html(res.body(), contentType);
        } catch (IOException | RuntimeException e) {
            return FetchResult.of(SourceOutcome.UNUSABLE, 200, "could not read the document: " + shorten(e), finalUri.toString());
        }
        int min = pdf ? cfg.getMinPdfChars() : cfg.getMinHtmlChars();
        if (text.length() < min) {
            return FetchResult.of(SourceOutcome.UNUSABLE, 200, pdf
                ? "PDF has almost no extractable text (scanned image?)"
                : "page has almost no readable text — it is probably rendered by JavaScript", finalUri.toString());
        }
        String hash = sha256(text);
        String etag = res.header("etag");
        String lastModified = res.header("last-modified");
        if (!ignoreValidators && hash.equals(src.getContentHash())) {
            return new FetchResult(SourceOutcome.UNCHANGED, 200, null, hash, etag, lastModified,
                "content identical to the last read", finalUri.toString());
        }
        return new FetchResult(SourceOutcome.FETCHED, 200, text, hash, etag, lastModified, null, finalUri.toString());
    }

    private Map<String, String> requestHeaders(CardBenefitSource src, boolean firstHop) {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", cfg.getUserAgent());
        h.put("Accept", src.getSourceType() == SourceFormat.PDF ? "application/pdf,*/*;q=0.5" : "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5");
        h.put("Accept-Language", "en-IN,en;q=0.9");
        if (firstHop && src.getContentHash() != null) {
            if (src.getEtag() != null) h.put("If-None-Match", src.getEtag());
            if (src.getLastModifiedHeader() != null) h.put("If-Modified-Since", src.getLastModifiedHeader());
        }
        return h;
    }

    private void politePause(String host) throws InterruptedException {
        String key = host.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Long last = lastRequestByHost.get(key);
        if (last != null) {
            long wait = cfg.getMinIntervalMillis() - (now - last);
            if (wait > 0) sleeper.sleep(wait);
        }
        lastRequestByHost.put(key, System.currentTimeMillis());
    }

    private static boolean isPdf(byte[] body, String contentType) {
        if (body.length >= 4 && body[0] == '%' && body[1] == 'P' && body[2] == 'D' && body[3] == 'F') return true;
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("pdf")) return true;
        return false;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String shorten(Exception e) {
        String m = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return m.length() > 200 ? m.substring(0, 200) : m;
    }
}
