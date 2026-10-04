/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.db;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.sun.net.httpserver.HttpServer;

/**
 * Δ200 R2: a fake REST store on the JDK HttpServer (127.0.0.1, ephemeral port). The providers talk to it through
 * their real JDK HttpClient transport, so URLs, headers, bodies and status handling are exercised end to end.
 */
public final class FakeHttpStore implements AutoCloseable {

    /** One recorded request; header names lower-case. */
    public static final class Seen {
        public final String method;
        public final String pathAndQuery;
        public final Map<String, String> headers;
        public final String body;

        Seen(String method, String pathAndQuery, Map<String, String> headers, String body) {
            this.method = method;
            this.pathAndQuery = pathAndQuery;
            this.headers = headers;
            this.body = body;
        }
    }

    /** A canned reply. */
    public static final class Reply {
        final int status;
        final String body;
        final Map<String, String> headers = new LinkedHashMap<>();

        public Reply(int status, String body) {
            this.status = status;
            this.body = body;
        }

        public Reply header(String k, String v) {
            headers.put(k, v);
            return this;
        }
    }

    public final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private final HttpServer server;
    private volatile Function<Seen, Reply> handler;

    public FakeHttpStore(Function<Seen, Reply> handler) {
        this.handler = handler;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", ex -> {
            Map<String, String> h = new LinkedHashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.isEmpty() ? "" : v.get(0)));
            String pq = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
            Seen s = new Seen(ex.getRequestMethod(), pq, h, new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            seen.add(s);
            Reply r;
            try {
                r = this.handler.apply(s);
            } catch (RuntimeException e) {
                r = new Reply(500, "{\"fake\":\"" + e.getClass().getSimpleName() + "\"}");
            }
            byte[] b = r.body.getBytes(StandardCharsets.UTF_8);
            r.headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
            if (!r.headers.containsKey("Content-Type")) ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(r.status, b.length == 0 ? -1 : b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
    }

    public void handler(Function<Seen, Reply> h) {
        this.handler = h;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Seen last() {
        return seen.get(seen.size() - 1);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
