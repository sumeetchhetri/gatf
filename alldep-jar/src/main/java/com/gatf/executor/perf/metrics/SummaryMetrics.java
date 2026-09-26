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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ170: maps a load case to metric points. The final points come from the {@code PerfSummary} common keys of each
 * result map, so what is exported is exactly what the report shows:
 * <pre>
 *   gatf_load_requests_total      counter  total_requests
 *   gatf_load_rps                 gauge    rps
 *   gatf_load_latency_ms          summary  lat_p50_ms / lat_p90_ms / lat_p99_ms / lat_max_ms (quantile 1), count = total_requests, sum = lat_avg_ms x count
 *   gatf_load_latency_avg_ms      gauge    lat_avg_ms
 *   gatf_load_errors_total        counter  transport_errors {kind=transport}, non_2xx {kind=http}
 *   gatf_load_active_users        gauge    perfConfig.connections while running, 0 at the end
 *   gatf_load_target_rps          gauge    perfConfig.rate (when set)
 *   gatf_load_running             gauge    1 while running, 0 at the end
 *   gatf_load_elapsed_seconds     gauge    since the case started
 *   gatf_load_metrics_dropped_total counter snapshots the queue dropped (final only)
 * </pre>
 * A key the engine did not report is left out, never guessed. Pure.
 */
public final class SummaryMetrics {

    public static final String P = "gatf_load_";
    public static final String REQUESTS = P + "requests_total", RPS = P + "rps", LATENCY = P + "latency_ms",
            LATENCY_AVG = P + "latency_avg_ms", ERRORS = P + "errors_total", ACTIVE_USERS = P + "active_users",
            TARGET_RPS = P + "target_rps", RUNNING = P + "running", ELAPSED = P + "elapsed_seconds",
            DROPPED = P + "metrics_dropped_total";

    private static final String[][] QUANTILE_KEYS = { { "0.5", "lat_p50_ms" }, { "0.9", "lat_p90_ms" }, { "0.99", "lat_p99_ms" },
            { "1", "lat_max_ms" } };

    private SummaryMetrics() {}

    /** The sample taken while the engine runs. */
    public static List<MetricPoint> progress(Map<String, String> tags, int users, int targetRps, long now, long start) {
        List<MetricPoint> pts = new ArrayList<MetricPoint>();
        pts.add(MetricPoint.gauge(RUNNING, "1", 1, tags, now));
        pts.add(MetricPoint.gauge(ACTIVE_USERS, "1", Math.max(0, users), tags, now));
        pts.add(MetricPoint.gauge(ELAPSED, "s", Math.max(0, now - start) / 1000d, tags, now));
        if (targetRps > 0) pts.add(MetricPoint.gauge(TARGET_RPS, "1/s", targetRps, tags, now));
        return pts;
    }

    /**
     * The final points: one set per result map (a second map, from a compare environment, gets {@code result=<i>}),
     * then the case-level running / active-users / dropped points.
     */
    public static List<MetricPoint> fin(List<Map<String, Object>> results, Map<String, String> tags, int targetRps, long dropped,
            long now, long start) {
        List<MetricPoint> pts = new ArrayList<MetricPoint>();
        int n = results == null ? 0 : results.size();
        for (int i = 0; i < n; i++) {
            Map<String, Object> r = results.get(i);
            if (r == null) continue;
            Map<String, String> t = new LinkedHashMap<String, String>(tags);
            if (r.get("tool") instanceof String) t.put("tool", MetricLabels.value((String) r.get("tool")));
            if (i > 0) t.put("result", String.valueOf(i));
            pts.addAll(result(r, t, now, start));
        }
        pts.add(MetricPoint.gauge(RUNNING, "1", 0, tags, now));
        pts.add(MetricPoint.gauge(ACTIVE_USERS, "1", 0, tags, now));
        pts.add(MetricPoint.gauge(ELAPSED, "s", Math.max(0, now - start) / 1000d, tags, now));
        if (targetRps > 0) pts.add(MetricPoint.gauge(TARGET_RPS, "1/s", targetRps, tags, now));
        pts.add(MetricPoint.counter(DROPPED, "1", Math.max(0, dropped), tags, now, start));
        return pts;
    }

    /** The points of one normalised result map. */
    public static List<MetricPoint> result(Map<String, Object> r, Map<String, String> tags, long now, long start) {
        List<MetricPoint> pts = new ArrayList<MetricPoint>();
        Long total = lng(r.get("total_requests"));
        Double rps = dbl(r.get("rps")), avg = dbl(r.get("lat_avg_ms"));
        if (total != null) pts.add(MetricPoint.counter(REQUESTS, "1", total, tags, now, start));
        if (rps != null) pts.add(MetricPoint.gauge(RPS, "1/s", rps, tags, now));
        if (avg != null) pts.add(MetricPoint.gauge(LATENCY_AVG, "ms", avg, tags, now));
        List<double[]> qs = new ArrayList<double[]>();
        for (String[] qk : QUANTILE_KEYS) {
            Double v = dbl(r.get(qk[1]));
            if (v != null) qs.add(new double[] { Double.parseDouble(qk[0]), v });
        }
        if (!qs.isEmpty()) {
            double[] q = new double[qs.size()], v = new double[qs.size()];
            for (int i = 0; i < q.length; i++) { q[i] = qs.get(i)[0]; v[i] = qs.get(i)[1]; }
            long count = total == null ? 0 : total;
            double sum = avg == null ? 0 : avg * count;
            pts.add(MetricPoint.summary(LATENCY, "ms", count, sum, q, v, tags, now, start));
        }
        Long tr = lng(r.get("transport_errors")), http = lng(r.get("non_2xx"));
        if (tr != null) pts.add(MetricPoint.counter(ERRORS, "1", tr, with(tags, "kind", "transport"), now, start));
        if (http != null) pts.add(MetricPoint.counter(ERRORS, "1", http, with(tags, "kind", "http"), now, start));
        return pts;
    }

    private static Map<String, String> with(Map<String, String> tags, String k, String v) {
        Map<String, String> m = new LinkedHashMap<String, String>(tags);
        m.put(k, v);
        return m;
    }

    static Double dbl(Object o) {
        Double d = null;
        if (o instanceof Number) d = ((Number) o).doubleValue();
        else if (o instanceof String) {
            try {
                d = Double.valueOf(((String) o).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return d == null || d.isNaN() || d.isInfinite() ? null : d;
    }

    static Long lng(Object o) {
        Double d = dbl(o);
        return d == null ? null : Long.valueOf(Math.round(d));
    }
}
