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
package com.gatf.executor.perf.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.perf.PerfSummary;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ170 accept (R2): a load case streams to in-process fixture receivers for OTLP/JSON, Prometheus remote-write and
 * InfluxDB line protocol over real HTTP (JDK client → JDK server); each receiver decodes the wire format independently
 * and the final values equal the normalised PerfSummary keys. A dead exporter and a 500-ing one never fail the case.
 */
class LoadMetricsReceiversTest {

    static final class Receiver implements AutoCloseable {
        final HttpServer server;
        final List<byte[]> bodies = new CopyOnWriteArrayList<byte[]>();
        final List<Map<String, String>> headers = new CopyOnWriteArrayList<Map<String, String>>();

        Receiver(int status) throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", ex -> {
                try (InputStream in = ex.getRequestBody()) {
                    bodies.add(in.readAllBytes());
                }
                Map<String, String> h = new LinkedHashMap<String, String>();
                ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.get(0)));
                h.put(":path", ex.getRequestURI().toString());
                headers.add(h);
                ex.sendResponseHeaders(status, -1);
                ex.close();
            });
            server.start();
        }

        String url(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        public void close() {
            server.stop(0);
        }
    }

    static LoadMetricsExporterConfig ex(String type, String url) {
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType(type);
        c.setUrl(url);
        return c;
    }

    /** What WrkTestCaseExecutor.parse_wrk_output yields for a wperfk run, then the real PerfSummary normalisation. */
    static List<Map<String, Object>> engineResult() {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("tool", "wperfk");
        r.put("tot_requests", "24375");
        r.put("req_sec_tot", "812.47");
        r.put("lat_avg", "4.02");
        r.put("lat_dis_50", "3.10");
        r.put("lat_dis_90", "6.25");
        r.put("lat_dis_99", "11.80");
        r.put("lat_max", "40.20");
        r.put("err_connect", "2");
        r.put("err_timeout", "3");
        r.put("non_2xx_resp", "7");
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(r);
        PerfSummary.normalizeAll("wperfk", rs);
        return rs;
    }

    @Test
    void aLoadCaseStreamsToEachProtocolAndTheFinalValuesMatchTheSummary() throws Exception {
        try (Receiver otlp = new Receiver(200); Receiver prom = new Receiver(204); Receiver influx = new Receiver(204);
                Receiver broken = new Receiver(500)) {
            LoadMetricsConfig cfg = new LoadMetricsConfig();
            cfg.setIntervalMs(250);
            cfg.setRunId("run-170");
            cfg.getTags().put("team", "perf");
            LoadMetricsExporterConfig in = ex("influx", influx.url("/api/v2/write?org=o&bucket=b&precision=ns"));
            in.getHeaders().put("Authorization", "env:INFLUX_TOKEN");
            cfg.setExporters(new LoadMetricsExporterConfig[] { ex("otlp", otlp.url("/v1/metrics")), ex("prometheus", prom.url("/api/v1/write")),
                    in, ex("influx", broken.url("/write")), ex("otlp", "http://127.0.0.1:9/v1/metrics") });   // 500 + nothing listening
            LoadMetrics.Case c = new LoadMetrics.Case();
            c.scenario = "users-list";
            c.method = "GET";
            c.url = "http://api.local:8080/api/users?api_key=k";
            c.tool = "wperfk";
            c.users = 50;
            c.targetRps = 900;
            List<String> log = new CopyOnWriteArrayList<String>();
            List<MetricSnapshot> live = new CopyOnWriteArrayList<MetricSnapshot>();
            List<Map<String, Object>> results;
            try (@SuppressWarnings("unused") AutoCloseable sub = LoadMetricsBus.subscribe(live::add)) {
                LoadMetrics.Session s = LoadMetrics.begin(cfg, c, MetricsTransport.JDK, System::currentTimeMillis,
                        k -> k.equals("INFLUX_TOKEN") ? "Token influx-secret-token-0001" : null, log::add);
                assertTrue(s.isActive());
                Thread.sleep(1100);   // the engine runs: progress is pushed every 250 ms
                results = engineResult();
                long t0 = System.nanoTime();
                s.end(results);
                assertTrue((System.nanoTime() - t0) / 1_000_000 < 5000, "end is bounded");
            }
            Map<String, Object> sum = results.get(0);

            // ---- live: progress pushes arrived before the end
            assertTrue(live.stream().filter(x -> !x.isFinal()).count() >= 3, "running samples: " + live.size());
            assertTrue(otlp.bodies.size() >= 3 && prom.bodies.size() >= 3 && influx.bodies.size() >= 3,
                    otlp.bodies.size() + "/" + prom.bodies.size() + "/" + influx.bodies.size());

            // ---- OTLP
            assertEquals("application/json", otlp.headers.get(0).get("content-type"));
            JsonNode last = new ObjectMapper().readTree(otlp.bodies.get(otlp.bodies.size() - 1));
            Map<String, JsonNode> m = new LinkedHashMap<String, JsonNode>();
            for (JsonNode n : last.at("/resourceMetrics/0/scopeMetrics/0/metrics")) m.put(n.get("name").asText(), n);
            assertEquals(String.valueOf(sum.get("total_requests")), m.get(SummaryMetrics.REQUESTS).at("/sum/dataPoints/0/asInt").asText());
            assertEquals((Double) sum.get("rps"), m.get(SummaryMetrics.RPS).at("/gauge/dataPoints/0/asDouble").asDouble(), 1e-9);
            JsonNode q = m.get(SummaryMetrics.LATENCY).at("/summary/dataPoints/0/quantileValues");
            assertEquals((Double) sum.get("lat_p50_ms"), q.get(0).get("value").asDouble(), 1e-9);
            assertEquals((Double) sum.get("lat_p99_ms"), q.get(2).get("value").asDouble(), 1e-9);
            assertEquals((Double) sum.get("lat_max_ms"), q.get(3).get("value").asDouble(), 1e-9);
            Map<String, String> attrs = new LinkedHashMap<String, String>();
            for (JsonNode a : m.get(SummaryMetrics.RPS).at("/gauge/dataPoints/0/attributes")) attrs.put(a.get("key").asText(), a.at("/value/stringValue").asText());
            assertEquals("run-170", attrs.get("run"));
            assertEquals("users-list", attrs.get("scenario"));
            assertEquals("GET /api/users", attrs.get("endpoint"));
            assertEquals("http://api.local:8080", attrs.get("target"));
            assertEquals("wperfk", attrs.get("tool"));
            assertEquals("perf", attrs.get("team"));

            // ---- Prometheus remote-write
            Map<String, String> ph = prom.headers.get(0);
            assertEquals("snappy", ph.get("content-encoding"));
            assertEquals("application/x-protobuf", ph.get("content-type"));
            List<MetricsWire.Series> series = MetricsWire.writeRequest(MetricsWire.unsnappy(prom.bodies.get(prom.bodies.size() - 1)));
            assertEquals(((Number) sum.get("total_requests")).doubleValue(), MetricsWire.find(series, SummaryMetrics.REQUESTS, Map.of()).last(), 0);
            assertEquals((Double) sum.get("rps"), MetricsWire.find(series, SummaryMetrics.RPS, Map.of()).last(), 1e-9);
            assertEquals((Double) sum.get("lat_p90_ms"), MetricsWire.find(series, SummaryMetrics.LATENCY, Map.of("quantile", "0.9")).last(), 1e-9);
            assertEquals(((Number) sum.get("transport_errors")).doubleValue(),
                    MetricsWire.find(series, SummaryMetrics.ERRORS, Map.of("kind", "transport")).last(), 0);
            assertEquals(((Number) sum.get("non_2xx")).doubleValue(), MetricsWire.find(series, SummaryMetrics.ERRORS, Map.of("kind", "http")).last(), 0);
            // an earlier push carried users while running
            boolean sawUsers = false;
            for (byte[] b : prom.bodies) {
                MetricsWire.Series u = MetricsWire.find(MetricsWire.writeRequest(MetricsWire.unsnappy(b)), SummaryMetrics.ACTIVE_USERS, Map.of());
                if (u != null && u.samples.get(0)[0] == 50) sawUsers = true;
            }
            assertTrue(sawUsers, "active users streamed while running");

            // ---- InfluxDB line protocol
            Map<String, String> ih = influx.headers.get(0);
            assertEquals("Token influx-secret-token-0001", ih.get("authorization"), "env: header resolved and sent");
            assertTrue(ih.get(":path").contains("precision=ns"));
            List<MetricsWire.Line> lines = MetricsWire.influx(new String(influx.bodies.get(influx.bodies.size() - 1), StandardCharsets.UTF_8));
            MetricsWire.Line lat = MetricsWire.findLine(lines, SummaryMetrics.LATENCY, Map.of("run", "run-170"));
            assertNotNull(lat);
            assertEquals((Double) sum.get("lat_p50_ms"), lat.num("p50"), 1e-9);
            assertEquals((Double) sum.get("lat_max_ms"), lat.num("max"), 1e-9);
            assertEquals(((Number) sum.get("total_requests")).doubleValue(), lat.num("count"), 0);
            assertEquals((Double) sum.get("rps"), MetricsWire.findLine(lines, SummaryMetrics.RPS, Map.of()).num("value"), 1e-9);

            // ---- failures never fail the case; stats recorded; no secret anywhere
            @SuppressWarnings("unchecked")
            Map<String, Object> stats = (Map<String, Object>) sum.get("metrics_export");
            assertNotNull(stats, sum.toString());
            assertEquals(0L, stats.get("dropped"));
            assertTrue(((Number) ((Map<?, ?>) stats.get("otlp")).get("pushes")).longValue() >= 3, stats.toString());
            assertEquals(0L, ((Map<?, ?>) stats.get("otlp")).get("failures"), stats.toString());
            assertTrue(((Number) ((Map<?, ?>) stats.get("otlp-2")).get("failures")).longValue() >= 1, "the dead otlp twin: " + stats);
            assertTrue(((Number) ((Map<?, ?>) stats.get("influx-2")).get("failures")).longValue() >= 1, "the 500 receiver: " + stats);
            assertEquals(0L, ((Map<?, ?>) stats.get("influx-2")).get("pushes"), stats.toString());
            String everything = String.join("\n", log) + stats + new String(otlp.bodies.get(0), StandardCharsets.UTF_8)
                    + new String(influx.bodies.get(influx.bodies.size() - 1), StandardCharsets.UTF_8);
            assertFalse(everything.contains("influx-secret-token-0001"), "token leaked: " + everything);
            assertFalse(everything.contains("api_key"), "query of the load target leaked into tags");
            assertTrue(String.join("\n", log).contains("failed"), "failures are logged: " + log);
        }
    }

    @Test
    void offByDefaultIsANoOp() {
        LoadMetrics.Case c = new LoadMetrics.Case();
        assertFalse(LoadMetrics.begin(null, c, (u, h, b, t) -> { throw new AssertionError("no push when off"); }, System::currentTimeMillis,
                k -> null, s -> {}).isActive());
        LoadMetricsConfig empty = new LoadMetricsConfig();
        assertFalse(LoadMetrics.begin(empty, c, MetricsTransport.JDK, System::currentTimeMillis, k -> null, s -> {}).isActive());
        List<Map<String, Object>> rs = engineResult();
        LoadMetrics.Session.NOOP.end(rs);
        assertFalse(rs.get(0).containsKey("metrics_export"), "no behaviour change when off");
    }

    @Test
    void endSurvivesNullAndImmutableResults() throws Exception {
        try (Receiver r = new Receiver(204)) {
            LoadMetricsConfig cfg = new LoadMetricsConfig();
            cfg.setExporters(new LoadMetricsExporterConfig[] { ex("influx", r.url("/write")) });
            LoadMetrics.Case c = new LoadMetrics.Case();
            LoadMetrics.begin(cfg, c, MetricsTransport.JDK, System::currentTimeMillis, k -> null, s -> {}).end(null);
            LoadMetrics.begin(cfg, c, MetricsTransport.JDK, System::currentTimeMillis, k -> null, s -> {})
                    .end(List.of(Map.of("total_requests", 5L)));
            assertEquals(2, r.bodies.size(), "a final push each time");
            String body = new String(r.bodies.get(1), StandardCharsets.UTF_8);
            assertTrue(body.contains(SummaryMetrics.REQUESTS) && body.contains("value=5i"), body);
            assertTrue(body.contains("scenario=load") && body.contains("endpoint=GET\\ /"), body);
        }
    }
}
