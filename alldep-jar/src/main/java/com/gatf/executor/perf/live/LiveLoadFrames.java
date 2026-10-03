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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.gatf.executor.perf.metrics.MetricLabels;
import com.gatf.executor.perf.metrics.MetricPoint;
import com.gatf.executor.perf.metrics.MetricSnapshot;
import com.gatf.executor.perf.metrics.SummaryMetrics;
import com.gatf.executor.perf.slo.SloThreshold;
import com.gatf.secret.Redactor;

/**
 * Δ195: turns one Δ170 {@link MetricSnapshot} into the JSON frame the live load view draws. No second metrics path:
 * every number is read from the snapshot's points, which {@link SummaryMetrics} builds from the {@code PerfSummary}
 * common keys, so a final frame carries exactly the numbers of the case's summary (a key the engine did not report
 * is left out, never guessed). A frame:
 * <pre>
 *   seq, t, phase (running|final), final,
 *   run, scenario, endpoint, target?, tool?,      case tags (already cleaned and masked by MetricLabels)
 *   startMs                                       t - elapsed: tells two runs of the same case apart
 *   running, users, elapsedS, targetRps?
 *   results: [ { result, tool?, requests?, rps?, avgMs?, p50Ms?, p90Ms?, p99Ms?, maxMs?, transportErrors?, httpErrors? } ]
 * </pre>
 * Pure: no I/O, no clock.
 */
public final class LiveLoadFrames {

    private LiveLoadFrames() {}

    /** The frame of {@code s}, or null when it has no case points (nothing to attribute it to). */
    public static Map<String, Object> frame(long seq, MetricSnapshot s) {
        if (s == null || s.points.isEmpty()) return null;
        MetricPoint running = find(s.points, SummaryMetrics.RUNNING);
        if (running == null) return null;   // every Δ170 snapshot of a case carries it; anything else is not a case
        Map<String, String> caseTags = running.tags;
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("seq", seq);
        f.put("t", s.timeMs);
        f.put("phase", s.phase);
        f.put("final", s.isFinal());
        for (String k : new String[] { "run", "scenario", "endpoint", "target", "tool" }) {
            String v = caseTags.get(k);
            if (v != null && !v.isEmpty()) f.put(k, clean(v));
        }
        f.put("running", running.value > 0);
        MetricPoint users = find(s.points, SummaryMetrics.ACTIVE_USERS);
        f.put("users", users == null ? 0L : Math.round(users.value));
        MetricPoint elapsed = find(s.points, SummaryMetrics.ELAPSED);
        double el = elapsed == null ? 0d : elapsed.value;
        f.put("elapsedS", el);
        f.put("startMs", s.timeMs - Math.round(el * 1000d));
        MetricPoint target = find(s.points, SummaryMetrics.TARGET_RPS);
        if (target != null) f.put("targetRps", target.value);
        f.put("results", results(s.points));
        return f;
    }

    /** One entry per result map of the case (a compare environment adds {@code result=1}); empty while running. */
    static List<Map<String, Object>> results(List<MetricPoint> points) {
        TreeMap<Integer, Map<String, Object>> byResult = new TreeMap<Integer, Map<String, Object>>();
        for (MetricPoint p : points) {
            String n = p.name;
            boolean resultPoint = n.equals(SummaryMetrics.REQUESTS) || n.equals(SummaryMetrics.RPS) || n.equals(SummaryMetrics.LATENCY)
                    || n.equals(SummaryMetrics.LATENCY_AVG) || n.equals(SummaryMetrics.ERRORS);
            if (!resultPoint) continue;
            int idx = index(p.tags.get("result"));
            Map<String, Object> r = byResult.get(idx);
            if (r == null) {
                r = new LinkedHashMap<String, Object>();
                r.put("result", idx);
                byResult.put(idx, r);
            }
            String tool = p.tags.get("tool");
            if (tool != null && !tool.isEmpty() && !r.containsKey("tool")) r.put("tool", clean(tool));
            if (n.equals(SummaryMetrics.REQUESTS)) {
                r.put("requests", Math.round(p.value));
            } else if (n.equals(SummaryMetrics.RPS)) {
                r.put("rps", p.value);
            } else if (n.equals(SummaryMetrics.LATENCY_AVG)) {
                r.put("avgMs", p.value);
            } else if (n.equals(SummaryMetrics.LATENCY)) {
                for (int i = 0; i < p.quantiles.length; i++) {
                    String key = quantileKey(p.quantiles[i]);
                    if (key != null) r.put(key, p.quantileValues[i]);
                }
            } else {
                String kind = p.tags.get("kind");
                if ("transport".equals(kind)) r.put("transportErrors", Math.round(p.value));
                else if ("http".equals(kind)) r.put("httpErrors", Math.round(p.value));
            }
        }
        return new ArrayList<Map<String, Object>>(byResult.values());
    }

    static String quantileKey(double q) {
        if (q == 0.5) return "p50Ms";
        if (q == 0.9) return "p90Ms";
        if (q == 0.99) return "p99Ms";
        if (q == 1d) return "maxMs";
        return null;
    }

    /**
     * The Δ169 {@code slo.thresholds} of the config, for the threshold lines: {@code {thresholds:[{text, scope?, metric,
     * kind, op, limit, limitText}]}}, plus {@code error} when the spec does not parse (then no lines are drawn; the run
     * itself fails on it before any load starts). {@code limit} is in the metric's canonical unit: ms, a fraction,
     * a count or requests/s. Texts pass the secret redactor.
     */
    public static Map<String, Object> thresholds(String spec) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        out.put("thresholds", list);
        if (spec == null || spec.trim().isEmpty()) return out;
        List<SloThreshold> ts;
        try {
            ts = SloThreshold.parseAll(spec);
        } catch (IllegalArgumentException e) {
            out.put("error", Redactor.mask(String.valueOf(e.getMessage())));
            return out;
        }
        for (SloThreshold t : ts) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("text", Redactor.mask(t.text));
            if (t.scope != null) m.put("scope", Redactor.mask(t.scope));
            m.put("metric", t.metric.label());
            m.put("kind", t.metric.kind.name().toLowerCase(java.util.Locale.ROOT));
            m.put("op", t.op.sym);
            m.put("limit", t.limit);
            m.put("limitText", t.limitText());
            list.add(m);
        }
        return out;
    }

    private static MetricPoint find(List<MetricPoint> points, String name) {
        for (MetricPoint p : points) if (p.name.equals(name)) return p;
        return null;
    }

    private static int index(String v) {
        if (v == null) return 0;
        try {
            return Math.max(0, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Tag values are cleaned by Δ170 already; this repeats it so a frame can never carry a secret registered since. */
    private static String clean(String v) {
        return MetricLabels.value(v);
    }
}
