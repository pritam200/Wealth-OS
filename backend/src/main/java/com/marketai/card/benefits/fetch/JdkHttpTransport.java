package com.marketai.card.benefits.fetch;

import com.marketai.card.benefits.CardBenefitsProperties;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The real transport. Never follows redirects: {@link SourceFetcher} re-checks each hop itself. */
@Component
public class JdkHttpTransport implements HttpTransport {

    private final HttpClient client;
    private final Duration readTimeout;

    public JdkHttpTransport(CardBenefitsProperties props) {
        CardBenefitsProperties.Fetch f = props.getFetch();
        this.client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(f.getConnectTimeoutSeconds()))
            .build();
        this.readTimeout = Duration.ofSeconds(f.getReadTimeoutSeconds());
    }

    @Override
    public Response get(URI uri, Map<String, String> requestHeaders, int maxBytes) throws IOException {
        HttpRequest.Builder req = HttpRequest.newBuilder(uri).timeout(readTimeout).GET();
        requestHeaders.forEach(req::header);
        try {
            HttpResponse<InputStream> res = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            Map<String, String> headers = new HashMap<>();
            res.headers().map().forEach((k, v) -> { if (!v.isEmpty()) headers.put(k.toLowerCase(Locale.ROOT), v.get(0)); });
            try (InputStream in = res.body()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > maxBytes) throw new TooLargeException(maxBytes);
                    out.write(buf, 0, n);
                }
                return new Response(res.statusCode(), headers, out.toByteArray());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }
}
