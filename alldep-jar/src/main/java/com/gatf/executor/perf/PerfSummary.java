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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * M13: the common keys every perf result map gets, whatever tool produced it. They let one report or assertion read
 * any engine's result. The tool's own keys are kept as they are. The common keys are:
 * <pre>
 *   tool, total_requests, rps, lat_avg_ms, lat_p50_ms, lat_p90_ms, lat_p99_ms, lat_max_ms,
 *   transport_errors (connect/read/write/timeout), non_2xx (HTTP status outside 2xx/3xx)
 * </pre>
 * The names avoid every tool's own keys (vegeta's {@code errors} is a list; autocannon's {@code requests} a map). A key
 * the tool does not report is left out, never guessed. Key sources per tool:
 * <ul>
 *   <li>wrk family: parsed stdout</li>
 *   <li>vegeta: report JSON, latencies in ns</li>
 *   <li>autocannon: {@code --json}, latencies in ms</li>
 * </ul>
 * A third-party engine can set the common keys itself. Normalising never overwrites a key already present. Pure.
 */
public final class PerfSummary {

    public static final String[] KEYS = { "tool", "total_requests", "rps", "lat_avg_ms", "lat_p50_ms", "lat_p90_ms", "lat_p99_ms",
            "lat_max_ms", "transport_errors", "non_2xx" };

    /** Δ169: optional common key, set only when the tool reports a 95th percentile (vegeta; the wrk family when its distribution has 95%). */
    public static final String P95_KEY = "lat_p95_ms";

    private PerfSummary() {}

    public static void normalizeAll(String tool, List<Map<String, Object>> results) {
        if (results == null) return;
        for (Map<String, Object> r : results) {
            if (r == null) continue;
            try {
                normalize(tool, r);
            } catch (UnsupportedOperationException e) {
                // an engine's immutable map: its own keys stand, the run's status is not touched
            }
        }
    }

    /** Adds the missing common keys to {@code r} in place and returns it. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> normalize(String tool, Map<String, Object> r) {
        String t = r.get("tool") instanceof String ? (String) r.get("tool") : tool;
        put(r, "tool", t);
        if (r.containsKey("fallback_from") || "vegeta".equals(t)) {
            Map<String, Object> lat = r.get("latencies") instanceof Map ? (Map<String, Object>) r.get("latencies") : null;
            put(r, "total_requests", lng(r.get("requests")));
            // all responses over attack + wait time, as wrk and autocannon count (vegeta's "throughput" is successes only)
            Double reqs = dbl(r.get("requests")), dur = dbl(r.get("duration")), wait = dbl(r.get("wait"));
            Double rps = reqs != null && dur != null && dur + (wait == null ? 0 : wait) > 0
                    ? reqs / ((dur + (wait == null ? 0 : wait)) / 1_000_000_000d) : dbl(r.get("rate"));
            put(r, "rps", rps);
            if (lat != null) {
                put(r, "lat_avg_ms", nsToMs(lat.get("mean")));
                put(r, "lat_p50_ms", nsToMs(lat.get("50th")));
                put(r, "lat_p90_ms", nsToMs(lat.get("90th")));
                put(r, "lat_p99_ms", nsToMs(lat.get("99th")));
                put(r, "lat_max_ms", nsToMs(lat.get("max")));
            }
            if (r.get("status_codes") instanceof Map) {
                long transport = 0, bad = 0;
                for (Map.Entry<String, Object> e : ((Map<String, Object>) r.get("status_codes")).entrySet()) {
                    Long n = lng(e.getValue());
                    if (n == null) continue;
                    int code;
                    try {
                        code = Integer.parseInt(e.getKey().trim());
                    } catch (NumberFormatException x) {
                        continue;
                    }
                    if (code == 0) transport += n;
                    else if (code < 200 || code >= 400) bad += n;
                }
                put(r, "transport_errors", transport);
                put(r, "non_2xx", bad);
            }
        } else if ("autocannon".equals(t)) {
            Map<String, Object> lat = r.get("latency") instanceof Map ? (Map<String, Object>) r.get("latency") : null;
            Map<String, Object> req = r.get("requests") instanceof Map ? (Map<String, Object>) r.get("requests") : null;
            if (req != null) {
                put(r, "total_requests", lng(req.get("total")));
                put(r, "rps", dbl(req.get("average")));
            }
            if (lat != null) {
                put(r, "lat_avg_ms", dbl(lat.get("average")));
                put(r, "lat_p50_ms", dbl(lat.get("p50")));
                put(r, "lat_p90_ms", dbl(lat.get("p90")));
                put(r, "lat_p99_ms", dbl(lat.get("p99")));
                put(r, "lat_max_ms", dbl(lat.get("max")));
            }
            put(r, "transport_errors", lng(r.get("errors")));
            // autocannon's non2xx includes 3xx; count 1xx/4xx/5xx like wrk ("Non-2xx or 3xx") and vegeta
            Long c1 = lng(r.get("1xx")), c4 = lng(r.get("4xx")), c5 = lng(r.get("5xx"));
            put(r, "non_2xx", c1 != null || c4 != null || c5 != null
                    ? Long.valueOf((c1 == null ? 0 : c1) + (c4 == null ? 0 : c4) + (c5 == null ? 0 : c5)) : lng(r.get("non2xx")));
        } else if (r.containsKey("tot_requests") || r.containsKey("lat_avg") || "wrk".equals(t) || "wrk2".equals(t) || "wperfk".equals(t)) {
            put(r, "total_requests", lng(r.get("tot_requests")));
            put(r, "rps", dbl(r.get("req_sec_tot")));
            put(r, "lat_avg_ms", dbl(r.get("lat_avg")));
            put(r, "lat_p50_ms", dbl(r.get("lat_dis_50")));
            put(r, "lat_p90_ms", dbl(r.get("lat_dis_90")));
            put(r, "lat_p99_ms", dbl(r.get("lat_dis_99")));
            put(r, "lat_max_ms", dbl(r.get("lat_max")));
            long errs = 0;
            boolean any = false;
            for (String k : new String[] { "err_connect", "err_read", "err_write", "err_timeout" }) {
                Long n = lng(r.get(k));
                if (n != null) { errs += n; any = true; }
            }
            if (any) put(r, "transport_errors", errs);
            put(r, "non_2xx", r.containsKey("non_2xx_resp") ? lng(r.get("non_2xx_resp")) : Long.valueOf(0));
        }
        // Δ169: the optional p95, after the common keys: vegeta's latencies.95th (ns), the wrk family's 95% line
        if (r.get("latencies") instanceof Map) put(r, P95_KEY, nsToMs(((Map<String, Object>) r.get("latencies")).get("95th")));
        else if (r.containsKey("lat_dis_95")) put(r, P95_KEY, dbl(r.get("lat_dis_95")));
        return r;
    }

    private static void put(Map<String, Object> r, String k, Object v) {
        if (v != null && !r.containsKey(k)) r.put(k, v);
    }

    private static Double nsToMs(Object o) {
        Double d = dbl(o);
        return d == null ? null : d / 1_000_000d;
    }

    static Double dbl(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o instanceof String) {
            try {
                return Double.valueOf(((String) o).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    static Long lng(Object o) {
        Double d = dbl(o);
        return d == null ? null : Long.valueOf(Math.round(d));
    }

    // ------------------------------------------------------------ Δ168: open-model stages (appended; KEYS unchanged)

    /** Keys Δ168 adds to each stage segment's result row (after the engine's own and {@link #KEYS}). */
    public static final String[] SEGMENT_KEYS = { "stage", "stage_type", "segment", "segment_seconds", "target_rps", "achieved_rps" };

    /** Keys of a per-stage summary row ({@link #stageRows}). */
    public static final String[] STAGE_KEYS = { "stage", "stage_type", "stage_seconds", "target_rps", "achieved_rps", "achieved_pct",
            "rate_ok" };

    /** Achieved rate within this fraction of the target counts as met ({@code rate_ok}). */
    public static final double RATE_TOLERANCE = 0.10;

    /**
     * The arrival rate a run achieved, in requests/second: vegeta's attack {@code rate} (requests over the attack, not
     * counting the final wait), wperfk's {@code requests_per_sec}, else the normalised {@code rps}. Null if unknown.
     */
    public static Double achievedRps(Map<String, Object> r) {
        if (r == null) return null;
        Object t = r.get("tool");
        if ("vegeta".equals(t) && dbl(r.get("rate")) != null) return dbl(r.get("rate"));
        if ("wperfk".equals(t) && dbl(r.get("requests_per_sec")) != null) return dbl(r.get("requests_per_sec"));
        return dbl(r.get("rps"));
    }

    /**
     * One row per stage: the planned average rate against the achieved one (each segment's achieved rate weighted by its
     * seconds). {@code segmentRows.get(i)} is the result of {@code plan.get(i)}, or null when that run produced none;
     * a stage with a missing segment has no {@code achieved_rps} and is not {@code rate_ok}.
     */
    public static List<Map<String, Object>> stageRows(List<OpenModelPlan.Segment> plan, List<Map<String, Object>> segmentRows) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        int n = OpenModelPlan.stageCount(plan);
        for (int st = 1; st <= n; st++) {
            double weighted = 0;
            long secs = 0;
            boolean missing = false;
            String type = null;
            for (int i = 0; i < plan.size(); i++) {
                OpenModelPlan.Segment g = plan.get(i);
                if (g.stage != st) continue;
                type = g.type;
                Double a = i < segmentRows.size() ? achievedRps(segmentRows.get(i)) : null;
                if (a == null) { missing = true; continue; }
                weighted += a * g.seconds;
                secs += g.seconds;
            }
            double target = OpenModelPlan.targetRps(plan, st);
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("stage", st);
            m.put("stage_type", type);
            m.put("stage_seconds", OpenModelPlan.seconds(plan, st));
            m.put("target_rps", round2(target));
            Double achieved = missing || secs == 0 ? null : weighted / secs;
            m.put("achieved_rps", achieved == null ? null : round2(achieved));
            m.put("achieved_pct", achieved == null || target <= 0 ? null : round2(100d * achieved / target));
            m.put("rate_ok", achieved != null && target > 0 && Math.abs(achieved - target) <= RATE_TOLERANCE * target);
            out.add(m);
        }
        return out;
    }

    /** The stage summary as a fixed-width text table, for the case's report. */
    public static String stageTable(String engine, List<Map<String, Object>> stages) {
        StringBuilder b = new StringBuilder();
        b.append("Open-model stages on ").append(engine).append(" (achieved vs target arrival rate, tolerance ")
                .append((int) Math.round(RATE_TOLERANCE * 100)).append(" %)\n");
        b.append(String.format(Locale.ROOT, "%-5s %-8s %8s %12s %12s %8s  %s\n", "stage", "type", "seconds", "target/s", "achieved/s", "pct", "ok"));
        for (Map<String, Object> m : stages) {
            Object a = m.get("achieved_rps"), p = m.get("achieved_pct");
            b.append(String.format(Locale.ROOT, "%-5s %-8s %8s %12.2f %12s %8s  %s\n", m.get("stage"), m.get("stage_type"),
                    m.get("stage_seconds"), (Double) m.get("target_rps"), a == null ? "-" : String.format(Locale.ROOT, "%.2f", (Double) a),
                    p == null ? "-" : String.format(Locale.ROOT, "%.1f%%", (Double) p), Boolean.TRUE.equals(m.get("rate_ok")) ? "yes" : "NO"));
        }
        return b.toString();
    }

    private static double round2(double d) {
        return Math.round(d * 100d) / 100d;
    }
}
