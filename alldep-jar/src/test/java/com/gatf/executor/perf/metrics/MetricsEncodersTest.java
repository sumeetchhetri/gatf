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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class MetricsEncodersTest {

    static final long T0 = 1_731_740_000_000L;

    static Map<String, String> tags(String... kv) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    static List<MetricSnapshot> sample() {
        Map<String, String> t = tags("run", "r1", "endpoint", "GET /api/users", "scenario", "a,b=c\\d");
        List<MetricPoint> p = new ArrayList<MetricPoint>();
        p.add(MetricPoint.gauge("gatf_load_rps", "1/s", 812.5, t, T0));
        p.add(MetricPoint.counter("gatf_load_requests_total", "1", 24375, t, T0, T0 - 30_000));
        p.add(MetricPoint.summary("gatf_load_latency_ms", "ms", 24375, 4.0 * 24375, new double[] { 0.5, 0.9, 0.99, 1 },
                new double[] { 3.1, 6.25, 11.8, 40.2 }, t, T0, T0 - 30_000));
        p.add(MetricPoint.gauge("gatf_load_nan", "1", Double.NaN, t, T0));
        return List.of(new MetricSnapshot(T0, MetricSnapshot.FINAL, p));
    }

    @Test
    void influxLinesParseBackWithEscapesAndTypes() {
        String body = new String(new InfluxLineEncoder().encode(sample()), StandardCharsets.UTF_8);
        List<MetricsWire.Line> lines = MetricsWire.influx(body);
        assertEquals(3, lines.size(), "NaN gauge left out: " + body);
        MetricsWire.Line rps = MetricsWire.findLine(lines, "gatf_load_rps", tags("scenario", "a,b=c\\d", "endpoint", "GET /api/users"));
        assertNotNull(rps, body);
        assertEquals(812.5, rps.num("value"), 0);
        assertEquals(T0 * 1_000_000L, rps.ts);
        MetricsWire.Line req = MetricsWire.findLine(lines, "gatf_load_requests_total", tags());
        assertEquals("24375i", req.fields.get("value"));
        MetricsWire.Line lat = MetricsWire.findLine(lines, "gatf_load_latency_ms", tags());
        assertEquals("24375i", lat.fields.get("count"));
        assertEquals(97500, lat.num("sum"), 0);
        assertEquals(3.1, lat.num("p50"), 0);
        assertEquals(6.25, lat.num("p90"), 0);
        assertEquals(11.8, lat.num("p99"), 0);
        assertEquals(40.2, lat.num("max"), 0);
        assertFalse(body.contains("E-") || body.contains("E+"), "no exponent notation: " + body);
    }

    @Test
    void influxNumbersAndQuantileNames() {
        assertEquals("0.0000001", InfluxLineEncoder.num(1e-7));
        assertEquals("3", InfluxLineEncoder.num(3.0));
        assertEquals("p50", InfluxLineEncoder.quantileField(0.5));
        assertEquals("p99_9", InfluxLineEncoder.quantileField(0.999));
        assertEquals("max", InfluxLineEncoder.quantileField(1));
        assertEquals("a\\ b\\,c\\=d", InfluxLineEncoder.escape("a b,c=d", true));
        assertEquals("a\\ b\\,c=d", InfluxLineEncoder.escape("a b,c=d", false));
        assertEquals("x y", InfluxLineEncoder.escape("x\ny", false).replace("\\ ", " "));
    }

    @Test
    void otlpJsonIsAValidExportRequest() throws Exception {
        byte[] body = new OtlpJsonEncoder().encode(sample());
        JsonNode root = new ObjectMapper().readTree(body);
        JsonNode rm = root.get("resourceMetrics").get(0);
        assertEquals("service.name", rm.get("resource").get("attributes").get(0).get("key").asText());
        JsonNode metrics = rm.get("scopeMetrics").get(0).get("metrics");
        assertEquals(3, metrics.size(), "NaN gauge left out");
        Map<String, JsonNode> byName = new LinkedHashMap<String, JsonNode>();
        for (JsonNode m : metrics) byName.put(m.get("name").asText(), m);
        JsonNode g = byName.get("gatf_load_rps").get("gauge").get("dataPoints").get(0);
        assertEquals(812.5, g.get("asDouble").asDouble(), 0);
        assertEquals(String.valueOf(T0 * 1_000_000L), g.get("timeUnixNano").asText());
        assertTrue(g.get("timeUnixNano").isTextual(), "int64 as JSON string");
        boolean sawScenario = false;
        for (JsonNode a : g.get("attributes")) {
            if (a.get("key").asText().equals("scenario")) {
                assertEquals("a,b=c\\d", a.get("value").get("stringValue").asText());
                sawScenario = true;
            }
        }
        assertTrue(sawScenario);
        JsonNode sum = byName.get("gatf_load_requests_total").get("sum");
        assertEquals(2, sum.get("aggregationTemporality").asInt());
        assertTrue(sum.get("isMonotonic").asBoolean());
        assertEquals("24375", sum.get("dataPoints").get(0).get("asInt").asText());
        assertEquals(String.valueOf((T0 - 30_000) * 1_000_000L), sum.get("dataPoints").get(0).get("startTimeUnixNano").asText());
        JsonNode sp = byName.get("gatf_load_latency_ms").get("summary").get("dataPoints").get(0);
        assertEquals("24375", sp.get("count").asText());
        assertEquals(97500, sp.get("sum").asDouble(), 0);
        assertEquals(4, sp.get("quantileValues").size());
        assertEquals(0.99, sp.get("quantileValues").get(2).get("quantile").asDouble(), 0);
        assertEquals(11.8, sp.get("quantileValues").get(2).get("value").asDouble(), 0);
    }

    @Test
    void otlpEscapesControlCharacters() throws Exception {
        Map<String, String> t = tags("k", "q\"uote\u0001\n ");
        byte[] b = new OtlpJsonEncoder().encode(List.of(new MetricSnapshot(T0, "running", List.of(MetricPoint.gauge("g", "1", 1, t, T0)))));
        JsonNode n = new ObjectMapper().readTree(b);
        assertEquals("q\"uote\u0001\n ", n.findValue("dataPoints").get(0).get("attributes").get(0).get("value").get("stringValue").asText());
    }

    @Test
    void promRemoteWriteDecodesToSortedLabeledSeries() {
        byte[] wire = new PromRemoteWriteEncoder().encode(sample());
        List<MetricsWire.Series> all = MetricsWire.writeRequest(MetricsWire.unsnappy(wire));
        // rps, requests, 4 quantiles, _sum, _count (NaN gauge left out)
        assertEquals(8, all.size(), all.toString());
        for (MetricsWire.Series s : all) {
            List<String> sorted = new ArrayList<String>(s.labelOrder);
            java.util.Collections.sort(sorted);
            assertEquals(sorted, s.labelOrder, "labels sorted by name");
            assertEquals(T0, (long) s.samples.get(0)[1]);
        }
        assertEquals(812.5, MetricsWire.find(all, "gatf_load_rps", tags()).last(), 0);
        assertEquals(24375, MetricsWire.find(all, "gatf_load_requests_total", tags()).last(), 0);
        assertEquals(11.8, MetricsWire.find(all, "gatf_load_latency_ms", tags("quantile", "0.99")).last(), 0);
        assertEquals(40.2, MetricsWire.find(all, "gatf_load_latency_ms", tags("quantile", "1")).last(), 0);
        assertEquals(97500, MetricsWire.find(all, "gatf_load_latency_ms_sum", tags()).last(), 0);
        assertEquals(24375, MetricsWire.find(all, "gatf_load_latency_ms_count", tags()).last(), 0);
        assertEquals("GET /api/users", MetricsWire.find(all, "gatf_load_rps", tags()).labels.get("endpoint"));
        Map<String, String> h = new PromRemoteWriteEncoder().headers();
        assertEquals("snappy", h.get("Content-Encoding"));
        assertEquals("application/x-protobuf", h.get("Content-Type"));
        assertEquals("0.1.0", h.get("X-Prometheus-Remote-Write-Version"));
    }

    @Test
    void promSamplesOfOneSeriesStayInTimeOrder() {
        Map<String, String> t = tags("run", "r");
        List<MetricSnapshot> b = new ArrayList<MetricSnapshot>();
        b.add(new MetricSnapshot(T0, "running", List.of(MetricPoint.gauge("g", "1", 1, t, T0))));
        b.add(new MetricSnapshot(T0 + 5, "running", List.of(MetricPoint.gauge("g", "1", 2, t, T0 + 5))));
        b.add(new MetricSnapshot(T0 + 5, "running", List.of(MetricPoint.gauge("g", "1", 3, t, T0 + 5))));   // same ms: last wins
        b.add(new MetricSnapshot(T0 + 1, "running", List.of(MetricPoint.gauge("g", "1", 9, t, T0 + 1))));   // out of order: dropped
        List<MetricsWire.Series> s = MetricsWire.writeRequest(MetricsWire.unsnappy(new PromRemoteWriteEncoder().encode(b)));
        assertEquals(1, s.size());
        assertEquals(2, s.get(0).samples.size());
        assertEquals(3, s.get(0).samples.get(1)[0], 0);
    }

    @Test
    void snappyRoundTripsAndCompresses() {
        Random r = new Random(170);
        for (int size : new int[] { 0, 1, 3, 4, 59, 60, 61, 255, 256, 257, 4096, 65535, 65536, 65537, 300_000 }) {
            for (int mode = 0; mode < 3; mode++) {
                byte[] in = new byte[size];
                for (int i = 0; i < size; i++) {
                    in[i] = mode == 0 ? (byte) r.nextInt() : mode == 1 ? (byte) (i % 7) : (byte) "gatf_load_rps{run=\"r1\"} ".charAt(i % 24);
                }
                byte[] c = Snappy.compress(in);
                assertTrue(java.util.Arrays.equals(in, MetricsWire.unsnappy(c)), "round trip size " + size + " mode " + mode);
                if (mode > 0 && size >= 4096) assertTrue(c.length < size / 4, "repetitive input compresses: " + c.length + "/" + size);
            }
        }
    }

    @Test
    void emptyBatchesEncodeToNothing() {
        List<MetricSnapshot> none = List.of(new MetricSnapshot(T0, "running", List.of()));
        assertNull(new InfluxLineEncoder().encode(none));
        assertNull(new OtlpJsonEncoder().encode(none));
        assertNull(new PromRemoteWriteEncoder().encode(none));
    }
}
