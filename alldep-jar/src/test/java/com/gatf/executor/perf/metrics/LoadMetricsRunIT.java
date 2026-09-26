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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.ext.WrkTestCaseExecutor;
import com.gatf.executor.perf.PerfSummary;

/**
 * Δ170 accept, end to end (R2 with a fake engine binary): a real API run of one {@code perfConfig} case on wperfk,
 * where {@code wperfkPath} is a script that waits and prints wrk-format output. The run goes through
 * GatfTestCaseExecutorUtil → TestCaseExecutorUtil (the Δ170 hook) → WrkTestCaseExecutor → PerfSummary, and streams to
 * in-process OTLP, Prometheus remote-write and InfluxDB receivers. The final values must equal the summary that
 * WrkTestCaseExecutor's own parser + PerfSummary make of the same output.
 */
class LoadMetricsRunIT {

    static final String WRK_OUT = String.join("\n",
            "Running 2s test @ http://127.0.0.1:9/api/items",
            "  2 threads and 10 connections",
            "  Thread Stats   Avg      Stdev     Max   +/- Stdev",
            "    Latency     4.02ms    1.10ms   40.20ms   90.00%",
            "    Req/Sec   406.24     20.00    450.00     80.00%",
            "  Latency Distribution",
            "     50%    3.10ms",
            "     75%    4.00ms",
            "     90%    6.25ms",
            "     99%   11.80ms",
            "  24375 requests in 30.00s, 2.00MB read",
            "  Socket errors: connect 2, read 0, write 0, timeout 3",
            "  Non-2xx or 3xx responses: 7",
            "Requests/sec:    812.47",
            "Transfer/sec:     68.20KB",
            "");

    @TempDir
    Path root;

    @Test
    void aLoadRunStreamsToEveryProtocolAndMatchesTheSummary() throws Exception {
        Assumptions.assumeTrue(!System.getProperty("os.name", "").toLowerCase().contains("win"), "the fake engine is a shell script");
        Path fake = root.resolve("fake-wperfk.sh");
        Files.writeString(fake, "#!/bin/sh\nsleep 1.6\ncat <<'EOF'\n" + WRK_OUT + "EOF\n");
        assertTrue(fake.toFile().setExecutable(true));
        Files.createDirectories(root.resolve("tests"));
        Files.createDirectories(root.resolve("out"));   // validateAndInit expects it, as in GatfApiExecutionIT
        Files.writeString(root.resolve("tests").resolve("perf.xml"), "<TestCases>\n  <TestCase>\n"
                + "    <baseUrl>http://127.0.0.1:9</baseUrl>\n    <url>/api/items?token=never-in-a-tag</url>\n"
                + "    <name>items-load</name>\n    <method>GET</method>\n    <sequence>1</sequence>\n"
                + "    <perfConfig><type>wperfk</type><connections>10</connections><threads>2</threads><durationSeconds>2</durationSeconds></perfConfig>\n"
                + "  </TestCase>\n</TestCases>\n");

        try (LoadMetricsReceiversTest.Receiver otlp = new LoadMetricsReceiversTest.Receiver(200);
                LoadMetricsReceiversTest.Receiver prom = new LoadMetricsReceiversTest.Receiver(204);
                LoadMetricsReceiversTest.Receiver influx = new LoadMetricsReceiversTest.Receiver(204)) {
            String abs = root.toAbsolutePath().toString();
            String cfgJson = "{\"testCasesBasePath\":" + q(abs) + ",\"testCaseDir\":\"tests\",\"outFilesBasePath\":" + q(abs)
                    + ",\"outFilesDir\":\"out\",\"enabled\":true,\"concurrentUserSimulationNum\":1,\"concurrentUserRampUpTime\":0,\"numConcurrentExecutions\":1,\"loadTestingTime\":0,\"loadTestingReportSamples\":3,\"httpConnectionTimeout\":5000,\"httpRequestTimeout\":30000,\"compareBaseUrlsNum\":0,\"authEnabled\":false,\"soapAuthEnabled\":false,"
                    + "\"wperfkPath\":" + q(fake.toString()) + ","
                    + "\"loadMetrics\":{\"intervalMs\":400,\"runId\":\"it-170\",\"exporters\":["
                    + "{\"type\":\"otlp\",\"url\":" + q(otlp.url("/v1/metrics")) + "},"
                    + "{\"type\":\"prometheus\",\"url\":" + q(prom.url("/api/v1/write")) + "},"
                    + "{\"type\":\"influx\",\"url\":" + q(influx.url("/api/v2/write?org=o&bucket=b&precision=ns")) + "}]}}";
            GatfExecutorConfig cfg = WorkflowContextHandler.OM.readValue(cfgJson, GatfExecutorConfig.class);
            assertNotNull(cfg.getLoadMetrics());

            List<MetricSnapshot> live = new CopyOnWriteArrayList<MetricSnapshot>();
            try (@SuppressWarnings("unused") AutoCloseable sub = LoadMetricsBus.subscribe(live::add)) {
                new GatfTestCaseExecutorUtil().doExecute(cfg, new ArrayList<String>(List.of("perf.xml")));
                long deadline = System.currentTimeMillis() + 5000;
                while (live.stream().noneMatch(MetricSnapshot::isFinal) && System.currentTimeMillis() < deadline) Thread.sleep(50);
            }

            // the summary GATF itself makes of this output: WrkTestCaseExecutor's parser + PerfSummary
            Method parse = WrkTestCaseExecutor.class.getDeclaredMethod("parse_wrk_output", StringBuilder.class);
            parse.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, Object> sum = (Map<String, Object>) parse.invoke(null, new StringBuilder(WRK_OUT));
            sum.put("tool", "wperfk");
            PerfSummary.normalize("wperfk", sum);

            assertTrue(live.stream().filter(s -> !s.isFinal()).count() >= 2, "progress streamed while the engine ran: " + live.size());
            assertTrue(live.stream().anyMatch(MetricSnapshot::isFinal), "final snapshot: " + live);

            // OTLP
            JsonNode last = new ObjectMapper().readTree(otlp.bodies.get(otlp.bodies.size() - 1));
            JsonNode rps = null, req = null;
            for (JsonNode m : last.at("/resourceMetrics/0/scopeMetrics/0/metrics")) {
                if (m.get("name").asText().equals(SummaryMetrics.RPS)) rps = m;
                if (m.get("name").asText().equals(SummaryMetrics.REQUESTS)) req = m;
            }
            assertNotNull(rps, last.toString());
            assertEquals((Double) sum.get("rps"), rps.at("/gauge/dataPoints/0/asDouble").asDouble(), 1e-9);
            assertEquals(String.valueOf(sum.get("total_requests")), req.at("/sum/dataPoints/0/asInt").asText());
            String otlpText = new String(last.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
            assertTrue(otlpText.contains("\"items-load\"") && otlpText.contains("\"GET /api/items\"") && otlpText.contains("\"it-170\""), otlpText);
            assertTrue(!otlpText.contains("never-in-a-tag"), "the URL query never reaches a tag");

            // Prometheus remote-write
            List<MetricsWire.Series> series = MetricsWire.writeRequest(MetricsWire.unsnappy(prom.bodies.get(prom.bodies.size() - 1)));
            assertEquals((Double) sum.get("lat_p99_ms"), MetricsWire.find(series, SummaryMetrics.LATENCY, Map.of("quantile", "0.99")).last(), 1e-9);
            assertEquals((Double) sum.get("lat_max_ms"), MetricsWire.find(series, SummaryMetrics.LATENCY, Map.of("quantile", "1")).last(), 1e-9);
            assertEquals(((Number) sum.get("transport_errors")).doubleValue(),
                    MetricsWire.find(series, SummaryMetrics.ERRORS, Map.of("kind", "transport")).last(), 0);
            assertEquals(((Number) sum.get("non_2xx")).doubleValue(), MetricsWire.find(series, SummaryMetrics.ERRORS, Map.of("kind", "http")).last(), 0);

            // InfluxDB
            List<MetricsWire.Line> lines = MetricsWire.influx(new String(influx.bodies.get(influx.bodies.size() - 1), StandardCharsets.UTF_8));
            MetricsWire.Line lat = MetricsWire.findLine(lines, SummaryMetrics.LATENCY, Map.of("scenario", "items-load"));
            assertNotNull(lat);
            assertEquals((Double) sum.get("lat_p50_ms"), lat.num("p50"), 1e-9);
            assertEquals((Double) sum.get("lat_p90_ms"), lat.num("p90"), 1e-9);
            assertEquals(((Number) sum.get("total_requests")).doubleValue(), lat.num("count"), 0);
            assertEquals((Double) sum.get("lat_avg_ms"), MetricsWire.findLine(lines, SummaryMetrics.LATENCY_AVG, Map.of()).num("value"), 1e-9);

            // users streamed while running (connections), on every protocol's earlier pushes
            boolean users = false;
            for (byte[] b : influx.bodies) users |= new String(b, StandardCharsets.UTF_8).contains(SummaryMetrics.ACTIVE_USERS + ",")
                    && new String(b, StandardCharsets.UTF_8).contains("value=10 ");
            assertTrue(users, "active users = connections while running");
        }
    }

    private static String q(String s) throws Exception {
        return new ObjectMapper().writeValueAsString(s);
    }
}
