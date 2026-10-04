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
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ200: the base of the REST stores (Elasticsearch/OpenSearch, ClickHouse HTTP, DynamoDB, Neo4j HTTP). One JDK
 * {@link HttpClient} per data source, no vendor SDK.
 *
 * <p>What every HTTP store shares:
 * <ul>
 * <li>{@link DbConfig#url()} is the base URL ({@code http://localhost:9200}). User info in it
 *     ({@code http://u:p@host}) is taken as the credentials when {@code user}/{@code password} are empty, and is
 *     never sent in the URL.</li>
 * <li>Redirects are not followed, so an {@code Authorization} header never reaches another host.</li>
 * <li>Writes ({@link #execute}) are refused unless the data source sets the option {@code allowWrites=true}
 *     (Δ201 fixtures) and the query isn't read-only.</li>
 * <li>Secret options ({@link #SECRET_OPTIONS}) are registered with {@link DbMask} and the global
 *     {@code Redactor}; error bodies are masked and cut to {@link #MAX_ERROR_BODY} characters.</li>
 * </ul>
 * Tests swap the network for a {@link Transport} (a lambda, or the JDK HttpServer).
 */
public abstract class HttpDbProvider implements DbProvider {

    /** Option keys whose values are secrets: masked everywhere, never logged. */
    public static final Set<String> SECRET_OPTIONS = Set.of("apiKey", "sessionToken", "secretKey", "token");

    static final int MAX_ERROR_BODY = 600;

    /** Shared, lenient JSON mapper (unknown fields are fine: stores add fields between versions). */
    static final ObjectMapper JSON = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** One HTTP exchange. Implementations must not follow redirects. */
    @FunctionalInterface
    public interface Transport {
        Response send(Request request) throws IOException, InterruptedException;
    }

    /** An outgoing request; headers are in insertion order. */
    public static final class Request {
        public final String method;
        public final URI uri;
        public final Map<String, String> headers;
        public final byte[] body;
        public final Duration timeout;

        public Request(String method, URI uri, Map<String, String> headers, byte[] body, Duration timeout) {
            this.method = method;
            this.uri = uri;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.body = body == null ? new byte[0] : body;
            this.timeout = timeout;
        }

        public String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /** A response; header names are lower-case. */
    public static final class Response {
        public final int status;
        public final Map<String, List<String>> headers;
        public final byte[] body;

        public Response(int status, Map<String, List<String>> headers, byte[] body) {
            this.status = status;
            Map<String, List<String>> h = new LinkedHashMap<>();
            if (headers != null) {
                for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                    if (e.getKey() != null) h.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
                }
            }
            this.headers = Collections.unmodifiableMap(h);
            this.body = body == null ? new byte[0] : body;
        }

        public String header(String name) {
            List<String> v = headers.get(name.toLowerCase(Locale.ROOT));
            return v == null || v.isEmpty() ? null : v.get(0);
        }

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private Transport transport;
    private final boolean injected;
    protected DbConfig config;
    /** Base URL without user info and without a trailing slash. */
    protected URI base;
    protected String user;
    protected String password;
    private volatile boolean open;

    protected HttpDbProvider(Transport transport) {
        this.transport = transport;
        this.injected = transport != null;
    }

    /** Store-specific checks and settings, after the common ones. */
    protected abstract void configure(DbConfig cfg);

    @Override
    public final void open(DbConfig cfg) {
        this.config = cfg;
        for (String k : SECRET_OPTIONS) {
            String v = cfg.options().get(k);
            if (v != null) {
                DbMask.register(v);
                com.gatf.secret.Redactor.register(v);
            }
        }
        parseBase(cfg);
        DbMask.register(password);
        if (user != null && password != null) {
            // an echoed Authorization header must not leak the credentials either
            DbMask.register(basicAuth().substring("Basic ".length()));
        }
        configure(cfg);
        if (!injected) transport = jdkTransport(Duration.ofSeconds(Math.max(1, intOption(cfg, "connectTimeoutSec", 10))));
        open = true;
    }

    /**
     * A URL for messages: everything between {@code ://} and the <b>last</b> {@code @} is masked, so an unencoded
     * password with '/', '@' or a space in it can't leak even when the URL doesn't parse.
     */
    public static String safeUrl(String url) {
        if (url == null) return null;
        int s = url.indexOf("://");
        int at = url.lastIndexOf('@');
        String out = s >= 0 && at > s ? url.substring(0, s + 3) + DbMask.MASK + url.substring(at) : url;
        return DbMask.mask(out);
    }

    private void parseBase(DbConfig cfg) {
        URI u;
        try {
            u = new URI(cfg.url().trim());
        } catch (URISyntaxException e) {
            throw new DbException(kind() + " data source " + cfg.name() + ": invalid URL " + safeUrl(cfg.url()));
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || u.getHost() == null) {
            throw new DbException(kind() + " data source " + cfg.name() + ": the URL must be http(s)://host[:port] (got "
                    + safeUrl(cfg.url()) + ")");
        }
        if (u.getRawQuery() != null || u.getRawFragment() != null) {
            throw new DbException(kind() + " data source " + cfg.name() + ": put settings in options, not in the URL query");
        }
        this.user = blankToNull(cfg.user());
        this.password = blankToNull(cfg.password());
        String info = u.getRawUserInfo();
        if (info != null) {
            int c = info.indexOf(':');
            String iu = decode(c < 0 ? info : info.substring(0, c));
            String ip = c < 0 ? null : decode(info.substring(c + 1));
            DbMask.register(ip);
            if (user == null) user = blankToNull(iu);
            if (password == null) password = blankToNull(ip);
        }
        int port = u.getPort();
        // a default port is dropped so the Host header (and the SigV4 signature) match what the client sends
        if (port == 80 && scheme.equals("http") || port == 443 && scheme.equals("https")) port = -1;
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        try {
            this.base = new URI(scheme, null, u.getHost(), port, null, null, null);
            if (!path.isEmpty()) this.base = URI.create(this.base.toString() + path);
        } catch (URISyntaxException e) {
            throw new DbException(kind() + " data source " + cfg.name() + ": invalid URL " + safeUrl(cfg.url()));
        }
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s;
    }

    protected static int intOption(DbConfig cfg, String key, int dflt) {
        String v = cfg.option(key, null);
        if (v == null) return dflt;
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new DbException("Data source " + cfg.name() + ": option " + key + " must be a number");
        }
    }

    protected static boolean boolOption(DbConfig cfg, String key, boolean dflt) {
        String v = cfg.option(key, null);
        return v == null ? dflt : Boolean.parseBoolean(v.trim());
    }

    /** {@code Authorization: Basic ...} when a user is set; null otherwise. */
    protected String basicAuth() {
        if (user == null) return null;
        String up = user + ":" + (password == null ? "" : password);
        return "Basic " + Base64.getEncoder().encodeToString(up.getBytes(StandardCharsets.UTF_8));
    }

    protected void checkOpen() {
        if (!open) throw new DbException(kind() + " data source is not open");
    }

    /** Refuses a write unless {@code allowWrites=true} and the query isn't read-only. */
    protected void checkWritable(DbQuery q) {
        checkOpen();
        if (q.readOnly()) throw new DbException("Read-only data source access: refused write " + q);
        if (!boolOption(config, "allowWrites", false)) {
            throw new DbException(kind() + " data source " + config.name()
                    + ": writes are off; set the option allowWrites=true to run fixtures and hooks");
        }
    }

    /** The per-request timeout: the query's, else the data source's {@code queryTimeoutSec}; null = none. */
    protected Duration timeout(DbQuery q) {
        int s = q.timeoutSec() >= 0 ? q.timeoutSec() : config.queryTimeoutSec();
        return s > 0 ? Duration.ofSeconds(s) : null;
    }

    /** {@code base + path}; {@code path} must start with '/' and is already encoded. */
    protected URI uri(String pathAndQuery) {
        return URI.create(base.toString() + pathAndQuery);
    }

    /** Sends and returns the response, or throws a masked {@link DbException} on an I/O failure. */
    protected Response send(String method, URI uri, Map<String, String> headers, byte[] body, Duration timeout, String what) {
        checkOpen();
        try {
            return transport.send(new Request(method, uri, headers, body, timeout));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DbException(what + " on " + config.name() + " was interrupted");
        } catch (IOException | RuntimeException e) {
            throw new DbException(what + " on " + config.name() + " (" + safeUrl(config.url()) + ") failed", e);
        }
    }

    /** Fails with the status and a masked, shortened body unless 2xx. */
    protected Response expectOk(Response r, String what) {
        if (!r.ok()) {
            throw new DbException(what + " on " + config.name() + " failed: HTTP " + r.status + " " + errorBody(r));
        }
        return r;
    }

    static String errorBody(Response r) {
        String t = r.text().replaceAll("\\s+", " ").trim();
        if (t.length() > MAX_ERROR_BODY) t = t.substring(0, MAX_ERROR_BODY) + "...";
        return DbMask.mask(t);
    }

    protected JsonNode json(Response r, String what) {
        try {
            JsonNode n = JSON.readTree(r.body);
            if (n == null || n.isMissingNode()) throw new IOException("empty body");
            return n;
        } catch (IOException e) {
            throw new DbException(what + " on " + config.name() + ": the store did not return JSON: " + errorBody(r));
        }
    }

    static byte[] bytes(JsonNode n) {
        try {
            return JSON.writeValueAsBytes(n);
        } catch (IOException e) {
            throw new DbException("could not serialise a request body");
        }
    }

    static JsonNode parse(String json, String what) {
        try {
            JsonNode n = JSON.readTree(json);
            if (n == null || n.isMissingNode()) throw new IOException("empty");
            return n;
        } catch (IOException e) {
            throw new DbException(what + " is not valid JSON: " + DbMask.mask(json));
        }
    }

    /** A JSON value as a plain Java value (Map, List, String, Integer/Long/BigInteger, Double, Boolean, null). */
    static Object toJava(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        return JSON.convertValue(n, Object.class);
    }

    /** Rows from maps, columns as the union of keys in first-seen order. */
    static DbResult result(List<Map<String, Object>> rows, long t0) {
        Set<String> cols = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) cols.addAll(r.keySet());
        return new DbResult(new ArrayList<>(cols), rows, (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public String describe() {
        if (config == null) return kind() + " (not open)";
        return kind() + " " + config.name() + " " + safeUrl(config.url()) + (user != null ? " user=" + user : "")
                + (password != null ? " password=" + DbMask.MASK : "");
    }

    @Override
    public void close() {
        open = false;
        Transport t = transport;
        if (!injected) {
            transport = null;
            if (t instanceof AutoCloseable) {
                try {
                    ((AutoCloseable) t).close();
                } catch (Exception ignore) {
                    // already closed
                }
            }
        }
    }

    /** The real transport: one JDK HttpClient, HTTP/1.1, no redirects. */
    static Transport jdkTransport(Duration connectTimeout) {
        return new JdkTransport(connectTimeout);
    }

    private static final class JdkTransport implements Transport, AutoCloseable {
        private final HttpClient client;

        JdkTransport(Duration connectTimeout) {
            this.client = HttpClient.newBuilder().connectTimeout(connectTimeout)
                    .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
        }

        @Override
        public Response send(Request req) throws IOException, InterruptedException {
            HttpRequest.Builder b = HttpRequest.newBuilder(req.uri).method(req.method, req.body.length == 0
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(req.body));
            if (req.timeout != null) b.timeout(req.timeout);
            for (Map.Entry<String, String> h : req.headers.entrySet()) {
                if (!h.getKey().equalsIgnoreCase("host")) b.header(h.getKey(), h.getValue());
            }
            HttpResponse<byte[]> r = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new Response(r.statusCode(), r.headers().map(), r.body());
        }

        @Override
        public void close() {
            client.close();
        }
    }
}
