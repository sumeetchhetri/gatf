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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.perf.PerfSummary;

class MetricLabelsTest {

    @Test
    void endpointKeepsMethodAndPathOnly() {
        assertEquals("GET /api/users", MetricLabels.endpoint(null, "http://bob:hunter2@api.local:8080/api/users?token=abc#frag"));
        assertEquals("POST /", MetricLabels.endpoint("post", "https://api.local"));
        assertEquals("GET /x/${id}", MetricLabels.endpoint("GET", "http://h/x/${id}?k=v"));
        assertEquals("GET /rel/path", MetricLabels.endpoint("GET", "/rel/path?q=1"));
        assertEquals("http://api.local:8080", MetricLabels.target("http://bob:hunter2@api.local:8080/a?b=c"));
        assertEquals("", MetricLabels.target("not a url"));
    }

    @Test
    void secretsAndTheirSlicesAreMaskedInTags() {
        String secret = "s3cr3t-Token-0123456789abcdef";
        MetricLabels.register(secret);
        assertEquals(MetricLabels.MASK, MetricLabels.value("prefix " + secret));
        assertEquals(MetricLabels.MASK, MetricLabels.value("x" + secret.substring(5, 19) + "y"), "a 12+ char slice is masked");
        assertEquals("harmless", MetricLabels.value("harmless"));
        assertFalse(MetricLabels.mask("auth " + secret).contains(secret.substring(3, 15)));
        MetricLabels.register("ab");   // too short to register: would mask everything
        assertEquals("abc", MetricLabels.value("abc"));
    }

    @Test
    void tagNamesAndValuesAreSanitised() {
        assertEquals("a_b_c", MetricLabels.name("a.b-c"));
        assertEquals("_9lives", MetricLabels.name("9lives"));
        assertEquals("_name__", MetricLabels.name("__name__"), "the reserved __ prefix is never produced");
        assertEquals("ab", MetricLabels.value("a\u0000\nb"));
        assertEquals(200, MetricLabels.value("x".repeat(500)).length());
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put("team.name", "perf");
        m.put("empty", "  ");
        m.put(null, "x");
        assertEquals(Map.of("team_name", "perf"), MetricLabels.clean(m));
    }

    @Test
    void finalPointsMatchTheNormalisedSummaryExactly() {
        // a wrk-family result map as WrkTestCaseExecutor parses it, normalised by the real PerfSummary
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("tool", "wperfk");
        r.put("tot_requests", "24375");
        r.put("req_sec_tot", "812.50");
        r.put("lat_avg", "4.02");
        r.put("lat_dis_50", "3.10");
        r.put("lat_dis_90", "6.25");
        r.put("lat_dis_99", "11.80");
        r.put("lat_max", "40.20");
        r.put("err_connect", "2");
        r.put("err_timeout", "3");
        r.put("non_2xx_resp", "7");
        PerfSummary.normalize("wperfk", r);
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(r);
        List<MetricPoint> pts = SummaryMetrics.fin(rs, Map.of("run", "r1"), 900, 4, 2000, 1000);
        Map<String, MetricPoint> byKey = new LinkedHashMap<String, MetricPoint>();
        for (MetricPoint p : pts) byKey.put(p.name + p.tags.getOrDefault("kind", ""), p);
        assertEquals(((Number) r.get("total_requests")).doubleValue(), byKey.get(SummaryMetrics.REQUESTS).value, 0);
        assertEquals((Double) r.get("rps"), byKey.get(SummaryMetrics.RPS).value, 0);
        assertEquals((Double) r.get("lat_avg_ms"), byKey.get(SummaryMetrics.LATENCY_AVG).value, 0);
        MetricPoint lat = byKey.get(SummaryMetrics.LATENCY);
        assertEquals((Double) r.get("lat_p50_ms"), lat.quantileValues[0], 0);
        assertEquals((Double) r.get("lat_p90_ms"), lat.quantileValues[1], 0);
        assertEquals((Double) r.get("lat_p99_ms"), lat.quantileValues[2], 0);
        assertEquals((Double) r.get("lat_max_ms"), lat.quantileValues[3], 0);
        assertEquals(24375, lat.count);
        assertEquals(4.02 * 24375, lat.sum, 1e-6);
        assertEquals(5, byKey.get(SummaryMetrics.ERRORS + "transport").value, 0);
        assertEquals(7, byKey.get(SummaryMetrics.ERRORS + "http").value, 0);
        assertEquals("wperfk", byKey.get(SummaryMetrics.RPS).tags.get("tool"));
        assertEquals(0, byKey.get(SummaryMetrics.RUNNING).value, 0);
        assertEquals(0, byKey.get(SummaryMetrics.ACTIVE_USERS).value, 0);
        assertEquals(900, byKey.get(SummaryMetrics.TARGET_RPS).value, 0);
        assertEquals(4, byKey.get(SummaryMetrics.DROPPED).value, 0);
        assertEquals(1.0, byKey.get(SummaryMetrics.ELAPSED).value, 0);
    }

    @Test
    void missingKeysAreLeftOutNeverGuessed() {
        Map<String, Object> r = new LinkedHashMap<String, Object>();
        r.put("rps", "NaN");
        r.put("lat_p99_ms", 9.5);
        List<MetricPoint> pts = SummaryMetrics.result(r, Map.of(), 1, 0);
        assertEquals(1, pts.size(), pts.toString());
        MetricPoint lat = pts.get(0);
        assertEquals(SummaryMetrics.LATENCY, lat.name);
        assertEquals(1, lat.quantiles.length);
        assertEquals(0, lat.count);
        assertNull(SummaryMetrics.dbl("x"));
        assertNotNull(SummaryMetrics.dbl(" 2.5 "));
        assertTrue(SummaryMetrics.progress(Map.of(), 10, 0, 5000, 1000).stream().noneMatch(p -> p.name.equals(SummaryMetrics.TARGET_RPS)));
    }

    @Test
    void secondResultMapIsTaggedAndToolFromResultWins() {
        Map<String, Object> a = new LinkedHashMap<String, Object>(Map.of("total_requests", 10L, "tool", "vegeta"));
        Map<String, Object> b = new LinkedHashMap<String, Object>(Map.of("total_requests", 20L));
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(a);
        rs.add(b);
        List<MetricPoint> pts = SummaryMetrics.fin(rs, Map.of("tool", "wrk"), 0, 0, 1, 0);
        assertEquals("vegeta", pts.get(0).tags.get("tool"), "fallback engine reported by the result");
        assertNull(pts.get(0).tags.get("result"));
        assertEquals("1", pts.get(1).tags.get("result"));
        assertEquals("wrk", pts.get(1).tags.get("tool"));
    }
}
