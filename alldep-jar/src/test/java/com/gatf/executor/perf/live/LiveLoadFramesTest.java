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
package com.gatf.executor.perf.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.perf.PerfSummary;
import com.gatf.executor.perf.metrics.MetricPoint;
import com.gatf.executor.perf.metrics.MetricSnapshot;
import com.gatf.executor.perf.metrics.SummaryMetrics;
import com.gatf.secret.Redactor;

class LiveLoadFramesTest {

    static Map<String, String> tags() {
        Map<String, String> t = new LinkedHashMap<String, String>();
        t.put("run", "r1");
        t.put("scenario", "orders");
        t.put("endpoint", "GET /orders");
        t.put("target", "http://127.0.0.1:9");
        t.put("tool", "vegeta");
        return t;
    }

    /** A raw vegeta report, normalised by PerfSummary exactly as the executor does. */
    static Map<String, Object> vegetaSummary() {
        Map<String, Object> lat = new LinkedHashMap<String, Object>();
        lat.put("mean", 2_500_000L);
        lat.put("50th", 2_000_000L);
        lat.put("90th", 4_000_000L);
        lat.put("95th", 5_000_000L);
        lat.put("99th", 9_000_000L);
        lat.put("max", 21_000_000L);
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("requests", 1234L);
        r.put("duration", 4_000_000_000L);
        r.put("wait", 1_000_000L);
        r.put("latencies", lat);
        r.put("status_codes", Map.of("200", 1200, "500", 34));
        return PerfSummary.normalize("vegeta", r);
    }

    @Test
    void runningFrameCarriesUsersElapsedAndTargetButNoResults() {
        MetricSnapshot s = new MetricSnapshot(10_000, MetricSnapshot.RUNNING, SummaryMetrics.progress(tags(), 25, 200, 10_000, 7_500));
        Map<String, Object> f = LiveLoadFrames.frame(4, s);
        assertNotNull(f);
        assertEquals(4L, f.get("seq"));
        assertEquals("running", f.get("phase"));
        assertEquals(false, f.get("final"));
        assertEquals(true, f.get("running"));
        assertEquals(25L, f.get("users"));
        assertEquals(2.5d, f.get("elapsedS"));
        assertEquals(7_500L, f.get("startMs"));
        assertEquals(200d, f.get("targetRps"));
        assertEquals("orders", f.get("scenario"));
        assertEquals("GET /orders", f.get("endpoint"));
        assertTrue(((List<?>) f.get("results")).isEmpty());
        assertFalse(f.containsKey("dropped"));
    }

    @Test
    void finalFrameEqualsThePerfSummaryKeys() {
        Map<String, Object> sum = vegetaSummary();
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(sum);
        MetricSnapshot s = new MetricSnapshot(20_000, MetricSnapshot.FINAL, SummaryMetrics.fin(rs, tags(), 0, 3, 20_000, 15_000));
        Map<String, Object> f = LiveLoadFrames.frame(9, s);
        assertEquals(true, f.get("final"));
        assertEquals(false, f.get("running"));
        assertEquals(0L, f.get("users"));
        assertEquals(15_000L, f.get("startMs"));
        assertFalse(f.containsKey("dropped"), "the exporters' drop count is not the view's");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) f.get("results");
        assertEquals(1, results.size());
        Map<String, Object> r = results.get(0);
        assertEquals(0, r.get("result"));
        assertEquals("vegeta", r.get("tool"));
        assertEquals(((Number) sum.get("total_requests")).longValue(), r.get("requests"));
        assertEquals(((Number) sum.get("rps")).doubleValue(), r.get("rps"));
        assertEquals(((Number) sum.get("lat_avg_ms")).doubleValue(), r.get("avgMs"));
        assertEquals(((Number) sum.get("lat_p50_ms")).doubleValue(), r.get("p50Ms"));
        assertEquals(((Number) sum.get("lat_p90_ms")).doubleValue(), r.get("p90Ms"));
        assertEquals(((Number) sum.get("lat_p99_ms")).doubleValue(), r.get("p99Ms"));
        assertEquals(((Number) sum.get("lat_max_ms")).doubleValue(), r.get("maxMs"));
        assertEquals(((Number) sum.get("transport_errors")).longValue(), r.get("transportErrors"));
        assertEquals(((Number) sum.get("non_2xx")).longValue(), r.get("httpErrors"));
        assertEquals(34L, r.get("httpErrors"));
    }

    @Test
    void aSecondResultMapIsItsOwnEntry() {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("tool", "wperfk");
        a.put("total_requests", 100L);
        a.put("rps", 50.5d);
        Map<String, Object> b = new LinkedHashMap<String, Object>();
        b.put("tool", "wperfk");
        b.put("total_requests", 80L);
        b.put("rps", 40.25d);
        b.put("non_2xx", 2L);
        MetricSnapshot s = new MetricSnapshot(5, MetricSnapshot.FINAL, SummaryMetrics.fin(List.of(a, b), tags(), 0, 0, 5, 1));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) LiveLoadFrames.frame(1, s).get("results");
        assertEquals(2, results.size());
        assertEquals(100L, results.get(0).get("requests"));
        assertEquals(50.5d, results.get(0).get("rps"));
        assertEquals(1, results.get(1).get("result"));
        assertEquals(80L, results.get(1).get("requests"));
        assertEquals(2L, results.get(1).get("httpErrors"));
        assertFalse(results.get(0).containsKey("httpErrors"), "a key the engine did not report is left out");
    }

    @Test
    void unreportedKeysAreLeftOutNeverGuessed() {
        Map<String, Object> wrk = new LinkedHashMap<String, Object>();
        wrk.put("tool", "wrk");
        wrk.put("total_requests", 10L);
        wrk.put("rps", 5d);
        wrk.put("lat_avg_ms", 3d);
        MetricSnapshot s = new MetricSnapshot(5, MetricSnapshot.FINAL, SummaryMetrics.fin(List.of(wrk), tags(), 0, 0, 5, 1));
        @SuppressWarnings("unchecked")
        Map<String, Object> r = ((List<Map<String, Object>>) LiveLoadFrames.frame(1, s).get("results")).get(0);
        assertEquals(3d, r.get("avgMs"));
        for (String k : new String[] { "p50Ms", "p90Ms", "p99Ms", "maxMs", "transportErrors", "httpErrors" }) assertFalse(r.containsKey(k), k);
    }

    @Test
    void snapshotsWithoutCasePointsMakeNoFrame() {
        assertNull(LiveLoadFrames.frame(1, null));
        assertNull(LiveLoadFrames.frame(1, new MetricSnapshot(1, MetricSnapshot.FINAL, List.of())));
        assertNull(LiveLoadFrames.frame(1, new MetricSnapshot(1, MetricSnapshot.RUNNING,
                List.of(MetricPoint.gauge("other_metric", "1", 1, tags(), 1)))));
    }

    @Test
    void secretsNeverReachAFrameOrItsJson() throws Exception {
        String secret = "s3cr3t-live-view-token-0042";
        Redactor.register(secret);
        Map<String, String> t = tags();
        t.put("scenario", "login " + secret);   // as if a tag had slipped through before the secret was registered
        MetricSnapshot s = new MetricSnapshot(10, MetricSnapshot.RUNNING, SummaryMetrics.progress(t, 1, 0, 10, 0));
        Map<String, Object> f = LiveLoadFrames.frame(1, s);
        String json = new ObjectMapper().writeValueAsString(f);
        assertFalse(json.contains(secret), json);
        assertFalse(json.contains(secret.substring(3, 15)), "no 12-char slice either: " + json);
        Map<String, Object> th = LiveLoadFrames.thresholds(secret + "*: p95 < 300ms");
        String tj = new ObjectMapper().writeValueAsString(th);
        assertFalse(tj.contains(secret), tj);
    }

    @Test
    void thresholdsCarryCanonicalLimitsForTheLines() {
        Map<String, Object> out = LiveLoadFrames.thresholds("p95 < 0.3s; error_rate <= 1%; rps >= 200, errors lt 5\norders*: max < 2s");
        assertNull(out.get("error"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ts = (List<Map<String, Object>>) out.get("thresholds");
        assertEquals(5, ts.size());
        assertEquals("p95", ts.get(0).get("metric"));
        assertEquals("latency", ts.get(0).get("kind"));
        assertEquals("<", ts.get(0).get("op"));
        assertEquals(300d, (Double) ts.get(0).get("limit"), 1e-9);
        assertEquals("300ms", ts.get(0).get("limitText"));
        assertEquals("rate", ts.get(1).get("kind"));
        assertEquals(0.01d, (Double) ts.get(1).get("limit"), 1e-12);
        assertEquals("throughput", ts.get(2).get("kind"));
        assertEquals(">=", ts.get(2).get("op"));
        assertEquals("count", ts.get(3).get("kind"));
        assertEquals("<", ts.get(3).get("op"));
        assertEquals("orders*", ts.get(4).get("scope"));
        assertFalse(ts.get(0).containsKey("scope"));
    }

    @Test
    void aBadOrMissingSpecDrawsNoLines() {
        Map<String, Object> bad = LiveLoadFrames.thresholds("p95 < 300ms; nonsense");
        assertNotNull(bad.get("error"));
        assertTrue(((List<?>) bad.get("thresholds")).isEmpty());
        assertTrue(((List<?>) LiveLoadFrames.thresholds(null).get("thresholds")).isEmpty());
        assertTrue(((List<?>) LiveLoadFrames.thresholds("  ").get("thresholds")).isEmpty());
    }
}
