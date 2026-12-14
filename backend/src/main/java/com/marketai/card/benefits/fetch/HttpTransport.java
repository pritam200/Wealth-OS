package com.marketai.card.benefits.fetch;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

/** One HTTP GET, no redirects followed, body capped. An interface so tests need no network. */
public interface HttpTransport {

    /** @param headers response headers, names lower-cased */
    record Response(int status, Map<String, String> headers, byte[] body) {
        public String header(String name) { return headers.get(name.toLowerCase(java.util.Locale.ROOT)); }
    }

    /** Thrown when the body exceeds the cap. */
    class TooLargeException extends IOException {
        public TooLargeException(int max) { super("response larger than " + max + " bytes"); }
    }

    Response get(URI uri, Map<String, String> requestHeaders, int maxBytes) throws IOException;
}
