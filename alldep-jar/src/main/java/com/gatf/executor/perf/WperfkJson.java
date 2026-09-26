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

import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ168: {@code wperfk --json} → a perf result row. wperfk prints one JSON object on stdout (latencies in
 * {@code latency_unit}, µs by default; CRLF on Windows). The row keeps wperfk's own top-level fields and adds the
 * wrk-parser keys ({@code tot_requests}, {@code req_sec_tot}, {@code lat_avg}, {@code lat_dis_50/75/90/99},
 * {@code lat_max} in ms, {@code err_*}, {@code non_2xx_resp}), so {@link PerfSummary#normalize} and everything built on
 * the wrk text output reads it unchanged.
 */
public final class WperfkJson {

    private static final ObjectMapper OM = new ObjectMapper();

    private WperfkJson() {}

    /** True when {@code out} is wperfk's JSON summary rather than wrk-style text. */
    public static boolean looksLike(CharSequence out) {
        if (out == null) return false;
        String s = out.toString().trim();
        return s.startsWith("{") && s.endsWith("}") && s.contains("\"tool\"") && s.contains("\"wperfk\"");
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parse(CharSequence out) throws Exception {
        Map<String, Object> raw = OM.readValue(out.toString().trim(), LinkedHashMap.class);
        Map<String, Object> r = new LinkedHashMap<String, Object>(raw);
        r.put("tool", "wperfk");
        double div = divisorToMs(raw.get("latency_unit"));
        Long req = PerfSummary.lng(raw.get("requests"));
        if (req != null) r.put("tot_requests", req);
        Double rps = PerfSummary.dbl(raw.get("requests_per_sec"));
        if (rps != null) r.put("req_sec_tot", rps);
        Double rt = PerfSummary.dbl(raw.get("runtime_us"));
        if (rt != null) r.put("tot_duration", rt / 1000d);
        Long bytes = PerfSummary.lng(raw.get("bytes"));
        if (bytes != null) r.put("read", bytes);
        if (raw.get("latency") instanceof Map) {
            Map<String, Object> lat = (Map<String, Object>) raw.get("latency");
            ms(r, "lat_avg", lat.get("mean"), div);
            ms(r, "lat_stdev", lat.get("stdev"), div);
            ms(r, "lat_max", lat.get("max"), div);
            ms(r, "lat_dis_50", lat.get("p50"), div);
            ms(r, "lat_dis_75", lat.get("p75"), div);
            ms(r, "lat_dis_90", lat.get("p90"), div);
            ms(r, "lat_dis_99", lat.get("p99"), div);
        }
        Map<String, Object> err = raw.get("errors") instanceof Map ? (Map<String, Object>) raw.get("errors") : Map.of();
        for (String k : new String[] { "connect", "read", "write", "timeout" }) {
            Long n = PerfSummary.lng(err.get(k));
            r.put("err_" + k, n == null ? 0L : n);
        }
        Long st = PerfSummary.lng(err.get("status"));
        r.put("non_2xx_resp", st == null ? 0L : st);
        return r;
    }

    private static void ms(Map<String, Object> r, String key, Object v, double div) {
        Double d = PerfSummary.dbl(v);
        if (d != null) r.put(key, d / div);
    }

    private static double divisorToMs(Object unit) {
        String u = unit == null ? "us" : unit.toString().trim().toLowerCase();
        switch (u) {
            case "ns": return 1_000_000d;
            case "ms": return 1d;
            case "s": return 0.001d;
            default: return 1000d; // "us" / "µs"
        }
    }
}
