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
package com.gatf.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.glassfish.grizzly.http.server.Request;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.perf.PerfSummary;
import com.gatf.executor.perf.live.LiveLoadHub;
import com.gatf.executor.perf.metrics.LoadMetrics;
import com.gatf.executor.perf.metrics.MetricsTransport;

/**
 * Δ195: the /loadlive endpoint on a real Grizzly server, fed by the real Δ170 pipeline: token rule, SSE framing,
 * resume with Last-Event-ID, the JSON fallback, the Δ188 Host/Origin wrapper, and the read-only config lookup.
 */
class GatfLoadLiveHandlerTest {

    static final ObjectMapper OM = new ObjectMapper();
    static final String TOKEN = "tok-195";
    static final MetricsTransport NO_NETWORK = (u, h, b, t) -> {
        throw new AssertionError("no push");
    };

    static HttpServer server;
    static int port;
    static LiveLoadHub hub;

    @BeforeAll
    static void start() throws Exception {
        hub = new LiveLoadHub(500, 0);
        UiGuard.setPolicy(UiSecurity.Policy.forBind("127.0.0.1", null, null, null));
        server = new HttpServer();
        NetworkListener nl = new NetworkListener("loadlive-test", "127.0.0.1", 0);
        server.addListener(nl);
        // two workers only: open streams must not hold them (they are suspended), or the console would starve
        nl.getTransport().setWorkerThreadPoolConfig(org.glassfish.grizzly.threadpool.ThreadPoolConfig.defaultConfig()
                .setCorePoolSize(2).setMaxPoolSize(2));
        GatfLoadLiveHandler h = new GatfLoadLiveHandler((Request r) -> TOKEN.equals(r.getParameter("token")),
                r -> "p95 < 300ms; rps >= 50; error_rate <= 1%", hub, 100L);
        server.getServerConfiguration().addHttpHandler(h, "/loadlive");
        UiGuard.guardAll(server.getServerConfiguration());   // as GatfConfigToolUtil.execute() does
        server.start();
        port = nl.getPort();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutdownNow();
        UiGuard.setPolicy(null);
        // wave-2 merge: the shared hub lingers subscribed; release it so later tests see an idle LoadMetricsBus
        com.gatf.executor.perf.live.LiveLoadHub.shared().unsubscribeNow();
    }

    static HttpURLConnection open(String path, String... headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) java.net.URI.create("http://127.0.0.1:" + port + path).toURL().openConnection(Proxy.NO_PROXY);
        c.setReadTimeout(10000);
        for (int i = 0; i + 1 < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
        return c;
    }

    static String body(HttpURLConnection c) throws Exception {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }

    /** Runs one load case through the real Δ170 session (the hub must be subscribed) and returns its summary. */
    static Map<String, Object> runCase(String name) throws Exception {
        LoadMetrics.Case c = new LoadMetrics.Case();
        c.scenario = name;
        c.method = "POST";
        c.url = "http://127.0.0.1:9/" + name + "?apikey=k-195-should-not-leak";
        c.tool = "wperfk";
        c.users = 4;
        LoadMetrics.Session s = LoadMetrics.begin(null, c, NO_NETWORK, System::currentTimeMillis, k -> null, x -> {});
        assertTrue(s.isActive());
        Thread.sleep(150);   // the engine "runs": the start sample reaches the listeners
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("tool", "wperfk");
        r.put("total_requests", 4200L);
        r.put("rps", 1399.7d);
        r.put("lat_avg_ms", 2.75d);
        r.put("lat_p50_ms", 2.1d);
        r.put("lat_p90_ms", 4.4d);
        r.put("lat_p99_ms", 9.9d);
        r.put("lat_max_ms", 31.0d);
        r.put("transport_errors", 1L);
        r.put("non_2xx", 6L);
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(PerfSummary.normalize("wperfk", r));
        s.end(rs);
        return r;
    }

    /** Reads SSE events until {@code done} says stop; returns (event, id, data) triples. */
    static List<String[]> readEvents(BufferedReader rd, java.util.function.Predicate<List<String[]>> done) throws Exception {
        List<String[]> evs = new ArrayList<String[]>();
        String ev = "message", id = null;
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = rd.readLine()) != null) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    evs.add(new String[] { ev, id, data.toString() });
                    if (done.test(evs)) return evs;
                }
                ev = "message";
                id = null;
                data.setLength(0);
            } else if (line.startsWith("event: ")) ev = line.substring(7);
            else if (line.startsWith("id: ")) id = line.substring(4);
            else if (line.startsWith("data: ")) data.append(line.substring(6));
        }
        return evs;
    }

    @Test
    void withoutTheTokenItIs401AndNothingIsStreamed() throws Exception {
        HttpURLConnection c = open("/loadlive", "Host", "127.0.0.1:" + port);
        assertEquals(401, c.getResponseCode());
        HttpURLConnection s = open("/loadlive/snapshot?token=wrong", "Host", "127.0.0.1:" + port);
        assertEquals(401, s.getResponseCode());
    }

    /** A raw request, so the test controls Host / Origin exactly as a browser sends them (HttpURLConnection cannot). */
    static int rawStatus(String path, String... headers) throws Exception {
        try (java.net.Socket so = new java.net.Socket("127.0.0.1", port)) {
            so.setSoTimeout(10000);
            StringBuilder b = new StringBuilder("GET " + path + " HTTP/1.1\r\n");
            for (int i = 0; i + 1 < headers.length; i += 2) b.append(headers[i]).append(": ").append(headers[i + 1]).append("\r\n");
            b.append("Connection: close\r\n\r\n");
            so.getOutputStream().write(b.toString().getBytes(StandardCharsets.ISO_8859_1));
            String status = new BufferedReader(new InputStreamReader(so.getInputStream(), StandardCharsets.ISO_8859_1)).readLine();
            return Integer.parseInt(status.split(" ")[1]);
        }
    }

    @Test
    void anotherSitesPageIsRefusedByTheGuard() throws Exception {
        String host = "127.0.0.1:" + port;
        String path = "/loadlive/snapshot?token=" + TOKEN;
        assertEquals(200, rawStatus(path, "Host", host), "same machine, no Origin: allowed");
        assertEquals(403, rawStatus(path, "Host", host, "Origin", "https://evil.example", "Sec-Fetch-Site", "cross-site"));
        assertEquals(403, rawStatus("/loadlive?token=" + TOKEN, "Host", host, "Origin", "https://evil.example"), "the stream too");
        assertEquals(403, rawStatus(path, "Host", "evil.example"), "a foreign Host (DNS rebinding) is refused too");
    }

    @Test
    void onlyGetAndKnownResources() throws Exception {
        HttpURLConnection p = open("/loadlive/snapshot?token=" + TOKEN, "Host", "127.0.0.1:" + port);
        p.setRequestMethod("DELETE");
        assertEquals(405, p.getResponseCode());
        HttpURLConnection u = open("/loadlive/nope?token=" + TOKEN, "Host", "127.0.0.1:" + port);
        assertEquals(404, u.getResponseCode());
        assertTrue(body(u).contains("unknown resource"));
    }

    @Test
    void theStreamSendsHelloThenTheCaseFramesAndTheFinalEqualsTheSummary() throws Exception {
        HttpURLConnection c = open("/loadlive?token=" + TOKEN, "Host", "127.0.0.1:" + port, "Accept", "text/event-stream");
        assertEquals(200, c.getResponseCode());
        assertTrue(c.getContentType().startsWith("text/event-stream"), c.getContentType());
        assertEquals("no-cache, no-store", c.getHeaderField("Cache-Control"));
        try (BufferedReader rd = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            List<String[]> hello = readEvents(rd, evs -> true);
            assertEquals("hello", hello.get(0)[0]);
            JsonNode h = OM.readTree(hello.get(0)[2]);
            assertEquals(3, h.get("thresholds").size());
            assertEquals("p95", h.get("thresholds").get(0).get("metric").asText());
            assertEquals(300d, h.get("thresholds").get(0).get("limit").asDouble(), 1e-9);
            long seq0 = h.get("seq").asLong();

            Map<String, Object> sum = runCase("checkout");
            List<String[]> evs = readEvents(rd, l -> l.stream().anyMatch(e -> e[2].contains("\"final\":true")));
            JsonNode first = OM.readTree(evs.get(0)[2]);
            assertEquals("running", first.get("phase").asText());
            assertEquals(4, first.get("users").asInt());
            assertEquals(Long.parseLong(evs.get(0)[1]), first.get("seq").asLong(), "id is the frame's seq");
            assertTrue(first.get("seq").asLong() > seq0);
            JsonNode fin = OM.readTree(evs.get(evs.size() - 1)[2]);
            assertEquals("POST /checkout", fin.get("endpoint").asText());
            JsonNode r = fin.get("results").get(0);
            assertEquals(((Number) sum.get("total_requests")).longValue(), r.get("requests").asLong());
            assertEquals(((Number) sum.get("rps")).doubleValue(), r.get("rps").asDouble(), 0d);
            assertEquals(((Number) sum.get("lat_avg_ms")).doubleValue(), r.get("avgMs").asDouble(), 0d);
            assertEquals(((Number) sum.get("lat_p50_ms")).doubleValue(), r.get("p50Ms").asDouble(), 0d);
            assertEquals(((Number) sum.get("lat_p90_ms")).doubleValue(), r.get("p90Ms").asDouble(), 0d);
            assertEquals(((Number) sum.get("lat_p99_ms")).doubleValue(), r.get("p99Ms").asDouble(), 0d);
            assertEquals(((Number) sum.get("lat_max_ms")).doubleValue(), r.get("maxMs").asDouble(), 0d);
            assertEquals(1, r.get("transportErrors").asLong());
            assertEquals(6, r.get("httpErrors").asLong());
            for (String[] e : evs) assertFalse(e[2].contains("k-195-should-not-leak"), e[2]);
        } finally {
            c.disconnect();
        }
    }

    @Test
    void aReconnectWithLastEventIdGetsWhatItMissed() throws Exception {
        long before;
        try (@SuppressWarnings("unused") LiveLoadHub.Client keep = hub.attach()) {
            before = hub.lastSeq();
            runCase("missed");
            long until = System.currentTimeMillis() + 5000;
            while (hub.since(before).stream().noneMatch(f -> Boolean.TRUE.equals(f.get("final"))) && System.currentTimeMillis() < until) {
                hub.await(hub.lastSeq(), 100);
            }
        }
        HttpURLConnection c = open("/loadlive?token=" + TOKEN, "Host", "127.0.0.1:" + port, "Last-Event-ID", String.valueOf(before));
        assertEquals(200, c.getResponseCode());
        try (BufferedReader rd = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            List<String[]> evs = readEvents(rd, l -> l.stream().anyMatch(e -> e[2].contains("\"final\":true")));
            assertEquals("hello", evs.get(0)[0]);
            assertEquals(before, OM.readTree(evs.get(0)[2]).get("seq").asLong());
            assertEquals(String.valueOf(before + 1), evs.get(1)[1], "replay starts right after the last id seen");
            assertTrue(evs.get(evs.size() - 1)[2].contains("\"scenario\":\"missed\""));
        } finally {
            c.disconnect();
        }
    }

    @Test
    void theSnapshotFallbackReturnsFramesAfterN() throws Exception {
        long before;
        try (@SuppressWarnings("unused") LiveLoadHub.Client keep = hub.attach()) {
            before = hub.lastSeq();
            runCase("polled");
            long until = System.currentTimeMillis() + 5000;
            while (hub.since(before).stream().noneMatch(f -> Boolean.TRUE.equals(f.get("final"))) && System.currentTimeMillis() < until) {
                hub.await(hub.lastSeq(), 100);
            }
        }
        HttpURLConnection c = open("/loadlive/snapshot?after=" + before + "&token=" + TOKEN, "Host", "127.0.0.1:" + port);
        assertEquals(200, c.getResponseCode());
        JsonNode j = OM.readTree(body(c));
        assertEquals(3, j.get("thresholds").size());
        assertTrue(j.get("frames").size() >= 2);
        assertEquals(before + 1, j.get("frames").get(0).get("seq").asLong());
        HttpURLConnection none = open("/loadlive/snapshot?token=" + TOKEN, "Host", "127.0.0.1:" + port);
        assertEquals(0, OM.readTree(body(none)).get("frames").size(), "no after: nothing older than now");
    }

    @Test
    void openStreamsHoldNoWorkerAndAGoneClientIsDetached() throws Exception {
        List<HttpURLConnection> open = new ArrayList<HttpURLConnection>();
        try {
            for (int i = 0; i < 6; i++) {   // three times the worker pool
                HttpURLConnection c = open("/loadlive?token=" + TOKEN);
                assertEquals(200, c.getResponseCode());
                BufferedReader rd = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                assertEquals("hello", readEvents(rd, evs -> true).get(0)[0]);
                open.add(c);
            }
            assertTrue(hub.clients() >= 6);
            HttpURLConnection other = open("/loadlive/snapshot?token=" + TOKEN);
            other.setReadTimeout(3000);
            assertEquals(200, other.getResponseCode(), "the console still answers while live views are open");
        } finally {
            for (HttpURLConnection c : open) c.disconnect();
        }
        long until = System.currentTimeMillis() + 5000;
        while (hub.clients() > 0 && System.currentTimeMillis() < until) Thread.sleep(50);
        assertEquals(0, hub.clients(), "a closed connection is noticed at the next write (ping) and detached");
        assertEquals(0, GatfLoadLiveHandler.STREAMS.get());
    }

    @Test
    void openAndStepWriteSseAndStopOnAGoneClientOrAStaleId() throws Exception {
        LiveLoadHub h = new LiveLoadHub(10, 0);
        StringWriter w = new StringWriter();
        GatfLoadLiveHandler.Stream st = new GatfLoadLiveHandler.Stream(null, w, h.attach(), Long.MAX_VALUE);
        assertTrue(GatfLoadLiveHandler.open(st, h, new LinkedHashMap<String, Object>(), 999));   // id from before a server restart
        assertTrue(w.toString().startsWith("retry: 3000\n\nevent: hello\ndata: {\"seq\":0}\n\n"), w.toString());
        assertEquals(0, st.last, "a stale id starts fresh");
        assertTrue(GatfLoadLiveHandler.step(st, h, st.lastWrite + 5, 1000));
        assertFalse(w.toString().contains(": ping"), "no ping before pingMs");
        assertTrue(GatfLoadLiveHandler.step(st, h, st.lastWrite + 1000, 1000));
        assertTrue(w.toString().endsWith(": ping\n\n"));
        GatfLoadLiveHandler.Stream old = new GatfLoadLiveHandler.Stream(null, new StringWriter(), h.attach(), 10);
        assertFalse(GatfLoadLiveHandler.step(old, h, 10, 1000), "end of life");
        java.io.Writer broken = new java.io.Writer() {
            @Override
            public void write(char[] b, int o, int l) throws java.io.IOException {
                throw new java.io.IOException("client gone");
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        GatfLoadLiveHandler.Stream gone = new GatfLoadLiveHandler.Stream(null, broken, h.attach(), Long.MAX_VALUE);
        assertFalse(GatfLoadLiveHandler.open(gone, h, new LinkedHashMap<String, Object>(), -1));
        h.unsubscribeNow();   // wave-2 merge: `st` is never closed here, so the hub stayed on the global LoadMetricsBus
    }

    @Test
    void thresholdsAreReadFromTheSelectedConfigWithoutSavingIt(@TempDir Path root) throws Exception {
        GatfConfigToolMojoInt mojo = mojo(root);
        assertNull(GatfLoadLiveHandler.sloThresholds(mojo, null), "no config file: no thresholds");
        Path cfg = root.resolve("gatf-config.json");
        String json = "{\"baseUrl\":\"http://127.0.0.1:9\",\"slo\":{\"thresholds\":\"p99 < 1s\"}}";
        Files.writeString(cfg, json);
        assertEquals("p99 < 1s", GatfLoadLiveHandler.sloThresholds(mojo, null));
        assertEquals(json, Files.readString(cfg), "read only: the config is not written back");
        Files.createDirectories(root.resolve("configs"));
        Files.writeString(root.resolve("configs/load.json"), "{\"slo\":{\"thresholds\":\"rps >= 5\"}}");
        assertEquals("rps >= 5", GatfLoadLiveHandler.sloThresholds(mojo, "configs/load.json"));
        assertEquals("p99 < 1s", GatfLoadLiveHandler.sloThresholds(mojo, "../outside.json"), "a path outside the root falls back");
        assertNotNull(new GatfLoadLiveHandler(mojo));
    }

    @Test
    void resourceAndAfterParsing() {
        assertEquals("", GatfLoadLiveHandler.resource("/loadlive"));
        assertEquals("", GatfLoadLiveHandler.resource("/loadlive/?x=1"));
        assertEquals("snapshot", GatfLoadLiveHandler.resource("/loadlive/snapshot/"));
        assertEquals(-1L, GatfLoadLiveHandler.after(null, -1));
        assertEquals(-1L, GatfLoadLiveHandler.after("abc", -1));
        assertEquals(12L, GatfLoadLiveHandler.after(" 12 ", -1));
    }

    static GatfConfigToolMojoInt mojo(Path root) {
        return new GatfConfigToolMojoInt() {
            @Override
            public void setContext(AcceptanceTestContext context) {}

            @Override
            public AcceptanceTestContext getContext() {
                return null;
            }

            @Override
            public String getRootDir() {
                return root.toString();
            }

            @Override
            public void setRootDir(String rootDir) {}

            @Override
            public void setAuthTestCase(TestCase tc) {}

            @Override
            public boolean isAuthenticated(Request request) {
                return false;
            }
        };
    }
}
