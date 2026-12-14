package com.marketai.card.benefits.fetch;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A scripted transport: URL to response, with a log of what was asked. No network. */
class FakeTransport implements HttpTransport {

    final Map<String, Object> responses = new HashMap<>();
    final List<URI> requested = new ArrayList<>();
    final List<Map<String, String>> requestHeaders = new ArrayList<>();

    FakeTransport on(String url, int status, Map<String, String> headers, byte[] body) {
        responses.put(url, new Response(status, headers, body));
        return this;
    }

    FakeTransport ok(String url, String contentType, byte[] body) {
        return on(url, 200, Map.of("content-type", contentType), body);
    }

    FakeTransport redirect(String from, String to) {
        return on(from, 302, Map.of("location", to), new byte[0]);
    }

    FakeTransport fail(String url, IOException e) {
        responses.put(url, e);
        return this;
    }

    @Override
    public Response get(URI uri, Map<String, String> headers, int maxBytes) throws IOException {
        requested.add(uri);
        requestHeaders.add(headers);
        Object r = responses.get(uri.toString());
        if (r == null) return new Response(404, Map.of(), new byte[0]);
        if (r instanceof IOException e) throw e;
        Response res = (Response) r;
        if (res.body().length > maxBytes) throw new TooLargeException(maxBytes);
        return res;
    }
}
