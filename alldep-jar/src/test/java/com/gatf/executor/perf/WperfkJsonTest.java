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
package com.gatf.executor.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ168: wperfk --json, achieved rates and the per-stage summary. */
class WperfkJsonTest {

    // the README's --json example with numbers filled in
    static String json(double rps, long requests) {
        return "{\"tool\":\"wperfk\",\"version\":\"0.1.0\",\"url\":\"http://h/\",\"mode\":\"rate\",\"rate\":100,\r\n"
                + " \"threads\":2,\"connections\":4,\"duration_s\":2,\"runtime_us\":2001234,\r\n"
                + " \"pipeline\":1,\"warmup_s\":0,\"requests_limit\":0,\"bailout\":0,\"stopped_by\":\"duration\",\r\n"
                + " \"requests\":" + requests + ",\"bytes\":34436,\"requests_per_sec\":" + rps + ",\"bytes_per_sec\":17207.8,\r\n"
                + " \"errors\":{\"total\":5,\"connect\":1,\"read\":2,\"write\":0,\"timeout\":1,\"status\":3,\"mismatch\":0},\r\n"
                + " \"status_codes\":{\"200\":199,\"500\":3},\"latency_unit\":\"us\",\r\n"
                + " \"latency\":{\"min\":200,\"max\":9000,\"mean\":1500,\"stdev\":300,\"p50\":1200,\"p75\":1600,\"p90\":2500,\"p99\":7000,\"p99_9\":8000,\"p99_99\":9000,\"p99_999\":9000},\r\n"
                + " \"latency_uncorrected\":{\"p50\":1}}\r\n";
    }

    @Test
    void wperfkJsonBecomesTheWrkKeysInMilliseconds() throws Exception {
        String j = json(100.94, 202);
        assertTrue(WperfkJson.looksLike(j));
        assertFalse(WperfkJson.looksLike("Running 10s test @ http://h/\n  2 threads and 4 connections\nRequests/sec: 1.0"));
        assertFalse(WperfkJson.looksLike("{\"tool\":\"vegeta\"}"));
        assertFalse(WperfkJson.looksLike(null));
        Map<String, Object> r = WperfkJson.parse(j);
        assertEquals("wperfk", r.get("tool"));
        assertEquals(202L, r.get("tot_requests"));
        assertEquals(100.94, r.get("req_sec_tot"));
        assertEquals(1.5, r.get("lat_avg"));
        assertEquals(1.2, r.get("lat_dis_50"));
        assertEquals(2.5, r.get("lat_dis_90"));
        assertEquals(7.0, r.get("lat_dis_99"));
        assertEquals(9.0, r.get("lat_max"));
        assertEquals(1L, r.get("err_connect"));
        assertEquals(2L, r.get("err_read"));
        assertEquals(3L, r.get("non_2xx_resp"));
        assertEquals("rate", r.get("mode"));   // wperfk's own fields stay
        PerfSummary.normalize("wperfk", r);
        assertEquals(202L, r.get("total_requests"));
        assertEquals(100.94, r.get("rps"));
        assertEquals(1.2, r.get("lat_p50_ms"));
        assertEquals(4L, r.get("transport_errors"));
        assertEquals(3L, r.get("non_2xx"));
        assertEquals(100.94, PerfSummary.achievedRps(r));
    }

    @Test
    void otherLatencyUnitsAndMissingBlocks() throws Exception {
        Map<String, Object> r = WperfkJson.parse("{\"tool\":\"wperfk\",\"latency_unit\":\"ns\",\"latency\":{\"p50\":2000000}}");
        assertEquals(2.0, r.get("lat_dis_50"));
        assertEquals(0L, r.get("err_timeout"));
        assertEquals(0L, r.get("non_2xx_resp"));
        assertNull(r.get("tot_requests"));
        assertEquals(5.0, WperfkJson.parse("{\"tool\":\"wperfk\",\"latency_unit\":\"ms\",\"latency\":{\"p99\":5}}").get("lat_dis_99"));
    }

    @Test
    void achievedRateIsPerEngine() {
        Map<String, Object> v = new LinkedHashMap<String, Object>();
        v.put("tool", "vegeta");
        v.put("rate", 99.5);
        v.put("rps", 90.0);   // vegeta's rps also counts the wait after the attack
        assertEquals(99.5, PerfSummary.achievedRps(v));
        Map<String, Object> w = new LinkedHashMap<String, Object>();
        w.put("tool", "wrk2");
        w.put("rps", 48.0);
        assertEquals(48.0, PerfSummary.achievedRps(w));
        assertNull(PerfSummary.achievedRps(null));
        assertNull(PerfSummary.achievedRps(new LinkedHashMap<String, Object>()));
    }

    @Test
    void existingSummaryKeysAreUnchanged() {
        assertEquals(Arrays.asList("tool", "total_requests", "rps", "lat_avg_ms", "lat_p50_ms", "lat_p90_ms", "lat_p99_ms", "lat_max_ms",
                "transport_errors", "non_2xx"), Arrays.asList(PerfSummary.KEYS));
    }

    private static Map<String, Object> row(double rps) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tool", "wrk2");
        m.put("rps", rps);
        return m;
    }

    @Test
    void stageRowsWeighSegmentsBySecondsAndApplyTheTenPercentTolerance() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(LoadStage.of("ramp", 2, 10, 30), new LoadStage("constant", 3, 100),
                new LoadStage("spike", 1, 1000)));
        // ramp 15/s and 25/s (target 20); constant 100; spike 1000
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(Arrays.asList(row(15), row(23), row(91), row(880)));
        List<Map<String, Object>> st = PerfSummary.stageRows(p, rows);
        assertEquals(3, st.size());
        assertEquals(Arrays.asList(PerfSummary.STAGE_KEYS), new ArrayList<String>(st.get(0).keySet()));
        assertEquals(20.0, st.get(0).get("target_rps"));
        assertEquals(19.0, st.get(0).get("achieved_rps"));
        assertEquals(95.0, st.get(0).get("achieved_pct"));
        assertEquals(true, st.get(0).get("rate_ok"));
        assertEquals(91.0, st.get(1).get("achieved_pct"));
        assertEquals(true, st.get(1).get("rate_ok"));           // 9 % short: within 10 %
        assertEquals(false, st.get(2).get("rate_ok"));          // 12 % short
        assertEquals("spike", st.get(2).get("stage_type"));
        String t = PerfSummary.stageTable("wrk2", st);
        assertTrue(t.startsWith("Open-model stages on wrk2"), t);
        assertTrue(t.contains("ramp") && t.contains("20.00") && t.contains("19.00") && t.contains("95.0%"), t);
        assertTrue(t.split("\n")[4].trim().endsWith("NO"), t);
        assertFalse(t.contains("\r"));
        // a segment without a result: that stage has no achieved rate and is not ok
        rows.set(2, null);
        st = PerfSummary.stageRows(p, rows);
        assertNull(st.get(1).get("achieved_rps"));
        assertEquals(false, st.get(1).get("rate_ok"));
        assertTrue(PerfSummary.stageTable("wrk2", st).contains(" -"));
        st = PerfSummary.stageRows(p, rows.subList(0, 2));   // the run stopped early
        assertEquals(false, st.get(2).get("rate_ok"));
    }
}
