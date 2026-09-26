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
package com.gatf.executor.perf.slo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.gatf.executor.perf.slo.SloThreshold.Kind;
import com.gatf.executor.perf.slo.SloThreshold.Metric;

/**
 * Δ169: evaluates SLO thresholds on {@code PerfSummary}-normalised load samples. Pure: no I/O, no clock.
 * <p>
 * A sample is one load-engine result map of one case ({@code tool}, {@code total_requests}, {@code rps},
 * {@code lat_*_ms}, {@code transport_errors}, {@code non_2xx}). Percentiles cannot be merged from summaries, so
 * several samples are combined conservatively:
 * <ul>
 *  <li>{@code p50/p90/p95/p99/max/rps}: every matching sample must meet the threshold; the worst sample is reported
 *      (the merged percentile is never worse than the worst sample's, so a pass is sound);</li>
 *  <li>{@code avg}: the request-weighted mean;</li>
 *  <li>{@code errors}: the sum of {@code transport_errors + non_2xx};</li>
 *  <li>{@code error_rate}: pooled, {@code sum(errors) / sum(total_requests)}.</li>
 * </ul>
 * {@code p95} is read from {@code lat_p95_ms} when the engine reports it (vegeta). Otherwise (wperfk, wrk, wrk2,
 * autocannon) it is bounded by {@code p90 <= p95 <= p99}: a bound that settles the threshold decides it, else the
 * linear estimate {@code p90 + 5/9 (p99 - p90)} does, and the outcome says it was estimated. A metric that a matching
 * sample does not report is UNKNOWN, which fails the run unless {@code onMissing=ignore}. A threshold that no sample
 * matches is NO_DATA: listed, never a breach.
 */
public final class SloEvaluator {

    /** NO_DATA: no load sample of the run matched the threshold (e.g. a --grep or shard slice without load cases). */
    public enum Status { PASS, FAIL, UNKNOWN, NO_DATA }

    /** One load sample: the case label and its normalised summary. */
    public static final class Sample {
        public final String endpoint;
        public final Map<String, Object> summary;

        public Sample(String endpoint, Map<String, Object> summary) {
            this.endpoint = endpoint;
            this.summary = summary == null ? Collections.<String, Object>emptyMap() : summary;
        }
    }

    /** The result of one threshold. {@code actual} is in the metric's canonical unit (null when unknown). */
    public static final class Outcome {
        public final SloThreshold threshold;
        public final Status status;
        public final Double actual;
        /** The deciding (worst) sample's case, or null for pooled metrics / several cases. */
        public final String endpoint;
        public final int samples;
        public final String detail;

        Outcome(SloThreshold threshold, Status status, Double actual, String endpoint, int samples, String detail) {
            this.threshold = threshold;
            this.status = status;
            this.actual = actual;
            this.endpoint = endpoint;
            this.samples = samples;
            this.detail = detail;
        }

        public String actualText() {
            return actual == null ? "n/a" : SloThreshold.format(threshold.metric, actual);
        }

        /** A one-line description: {@code p95 < 300ms: actual 412ms (orders) FAIL}. */
        public String line() {
            StringBuilder b = new StringBuilder(threshold.text).append(": actual ").append(actualText());
            if (endpoint != null) b.append(" (").append(SloRedact.mask(endpoint)).append(')');
            b.append(' ').append(status);
            if (detail != null) b.append(" - ").append(SloRedact.mask(detail));
            return b.toString();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("threshold", threshold.text);
            m.put("scope", threshold.scope);
            m.put("metric", threshold.metric.label());
            m.put("op", threshold.op.sym);
            m.put("limit", threshold.limit);
            m.put("limitText", threshold.limitText());
            m.put("status", status.name());
            m.put("actual", actual);
            m.put("actualText", actualText());
            m.put("endpoint", SloRedact.mask(endpoint));
            m.put("samples", samples);
            m.put("detail", SloRedact.mask(detail));
            return m;
        }
    }

    private SloEvaluator() {}

    /** Evaluates every threshold over {@code samples}. */
    public static List<Outcome> evaluate(List<SloThreshold> thresholds, List<Sample> samples) {
        List<Outcome> out = new ArrayList<Outcome>();
        for (SloThreshold t : thresholds) out.add(evaluate(t, samples));
        return out;
    }

    public static Outcome evaluate(SloThreshold t, List<Sample> samples) {
        List<Sample> ms = new ArrayList<Sample>();
        for (Sample s : samples) if (t.matches(s.endpoint)) ms.add(s);
        if (ms.isEmpty()) {
            return new Outcome(t, Status.NO_DATA, null, null, 0,
                    t.scope == null ? "no load sample in this run" : "no load sample matched '" + t.scope + "'");
        }
        switch (t.metric) {
            case AVG: return weightedAvg(t, ms);
            case ERRORS: return errors(t, ms);
            case ERROR_RATE: return errorRate(t, ms);
            default: return perSample(t, ms);
        }
    }

    /**
     * True when {@code s} alone already loses {@code t} for good: later samples cannot recover it. Holds for the
     * per-sample metrics and for {@code errors} with {@code <}/{@code <=}; never for {@code avg} or {@code error_rate}
     * (more samples can dilute them). Used by abort-early.
     */
    public static boolean finalLoss(SloThreshold t, Sample s) {
        if (!t.matches(s.endpoint)) return false;
        switch (t.metric) {
            case AVG: case ERROR_RATE: return false;
            case ERRORS:
                if (!t.op.upper()) return false;
                Double e = errorCount(s.summary);
                return e != null && !t.op.holds(e, t.limit);
            default:
                double[] b = bounds(t.metric, s.summary);
                return b != null && decide(t, b) == Status.FAIL;
        }
    }

    // ---- per-sample metrics (percentiles, max, rps) -----------------------------------------------------------

    private static Outcome perSample(SloThreshold t, List<Sample> ms) {
        Outcome worstFail = null, worst = null;
        String unknownWhy = null;
        boolean estimated = false;
        for (Sample s : ms) {
            double[] b = bounds(t.metric, s.summary);
            if (b == null) {
                if (unknownWhy == null) unknownWhy = missingWhy(t.metric, s);
                continue;
            }
            Status st = decide(t, b);
            double v = value(t, b, st);
            boolean est = b[0] != b[1];
            estimated |= est;
            String detail = est ? estimateDetail(t, s, b, st) : null;
            if (st == Status.FAIL && (worstFail == null || worse(t, v, worstFail.actual))) {
                worstFail = new Outcome(t, Status.FAIL, v, s.endpoint, ms.size(), detail);
            }
            if (worst == null || worse(t, v, worst.actual)) worst = new Outcome(t, Status.PASS, v, s.endpoint, ms.size(), detail);
        }
        if (worstFail != null) return worstFail;
        if (unknownWhy != null) return new Outcome(t, Status.UNKNOWN, worst == null ? null : worst.actual,
                worst == null ? null : worst.endpoint, ms.size(), unknownWhy);
        return new Outcome(t, Status.PASS, worst.actual, worst.endpoint, ms.size(), estimated ? worst.detail : null);
    }

    private static boolean worse(SloThreshold t, double v, Double than) {
        return than == null || (t.op.upper() ? v > than : v < than);
    }

    /** {lo, hi} for a sample's metric value (lo == hi when exact), or null when the sample does not report it. */
    static double[] bounds(Metric m, Map<String, Object> s) {
        Double v = dbl(s.get(m.key));
        if (v != null) return new double[] { v, v };
        if (m == Metric.P95) {
            Double lo = dbl(s.get(Metric.P90.key)), hi = dbl(s.get(Metric.P99.key));
            if (lo != null && hi != null && lo <= hi) return new double[] { lo, hi };
        }
        return null;
    }

    /** The linear p95 estimate within {@code p90..p99}. */
    static double estimate(double[] b) {
        return b[0] + (b[1] - b[0]) * 5d / 9d;
    }

    /** PASS/FAIL: a bound that settles the threshold decides it, else the estimate does. */
    private static Status decide(SloThreshold t, double[] b) {
        boolean best = t.op.holds(t.op.upper() ? b[0] : b[1], t.limit);
        boolean worst = t.op.holds(t.op.upper() ? b[1] : b[0], t.limit);
        if (worst) return Status.PASS;
        if (!best) return Status.FAIL;
        return t.op.holds(estimate(b), t.limit) ? Status.PASS : Status.FAIL;
    }

    /** The value reported for a sample: exact, or the p95 estimate. */
    private static double value(SloThreshold t, double[] b, Status st) {
        return b[0] == b[1] ? b[0] : estimate(b);
    }

    private static String estimateDetail(SloThreshold t, Sample s, double[] b, Status st) {
        return "p95 estimated: " + tool(s) + " reports no p95 (p90 " + SloThreshold.format(t.metric, b[0]) + ", p99 "
                + SloThreshold.format(t.metric, b[1]) + ")";
    }

    // ---- pooled metrics ---------------------------------------------------------------------------------------

    private static Outcome weightedAvg(SloThreshold t, List<Sample> ms) {
        double sum = 0, w = 0;
        for (Sample s : ms) {
            Double a = dbl(s.summary.get(Metric.AVG.key));
            if (a == null) return new Outcome(t, Status.UNKNOWN, null, null, ms.size(), missingWhy(t.metric, s));
            Double n = dbl(s.summary.get("total_requests"));
            double wt = n != null && n > 0 ? n : 1d;
            sum += a * wt;
            w += wt;
        }
        double v = sum / w;
        return new Outcome(t, t.op.holds(v, t.limit) ? Status.PASS : Status.FAIL, v, single(ms), ms.size(), null);
    }

    private static Outcome errors(SloThreshold t, List<Sample> ms) {
        double sum = 0;
        for (Sample s : ms) {
            Double e = errorCount(s.summary);
            if (e == null) return new Outcome(t, Status.UNKNOWN, null, null, ms.size(), missingWhy(t.metric, s));
            sum += e;
        }
        return new Outcome(t, t.op.holds(sum, t.limit) ? Status.PASS : Status.FAIL, sum, single(ms), ms.size(), null);
    }

    private static Outcome errorRate(SloThreshold t, List<Sample> ms) {
        double errs = 0, total = 0;
        for (Sample s : ms) {
            Double e = errorCount(s.summary), n = dbl(s.summary.get("total_requests"));
            if (e == null || n == null) return new Outcome(t, Status.UNKNOWN, null, null, ms.size(), missingWhy(t.metric, s));
            errs += e;
            total += n;
        }
        if (total <= 0) return new Outcome(t, Status.UNKNOWN, null, single(ms), ms.size(), "no request was sent");
        double v = errs / total;
        return new Outcome(t, t.op.holds(v, t.limit) ? Status.PASS : Status.FAIL, v, single(ms), ms.size(), null);
    }

    /** transport_errors + non_2xx; null when the sample reports neither. */
    static Double errorCount(Map<String, Object> s) {
        Double a = dbl(s.get("transport_errors")), b = dbl(s.get("non_2xx"));
        if (a == null && b == null) return null;
        return (a == null ? 0 : a) + (b == null ? 0 : b);
    }

    private static String single(List<Sample> ms) {
        String ep = ms.get(0).endpoint;
        for (Sample s : ms) if (ep == null ? s.endpoint != null : !ep.equals(s.endpoint)) return null;
        return ep;
    }

    private static String missingWhy(Metric m, Sample s) {
        String what = m.kind == Kind.RATE || m.kind == Kind.COUNT ? "request/error counts" : m.label();
        String hint = m.kind == Kind.LATENCY && m != Metric.AVG && m != Metric.MAX ? " (wrk family: set perfConfig latency=true)" : "";
        return tool(s) + " did not report " + what + (s.endpoint != null ? " for " + s.endpoint : "") + hint;
    }

    private static String tool(Sample s) {
        Object t = s.summary.get("tool");
        return t instanceof String ? (String) t : "the engine";
    }

    static Double dbl(Object o) {
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
        }
        if (o instanceof String) {
            try {
                double d = Double.parseDouble(((String) o).trim());
                return Double.isNaN(d) || Double.isInfinite(d) ? null : d;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
