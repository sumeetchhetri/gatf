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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ169: one SLO threshold, parsed from {@code [<case-glob>:] <metric> <op> <value>[unit]}, e.g. {@code p95 < 300ms},
 * {@code error_rate <= 1%}, {@code rps >= 200}, {@code login*: p99 lt 1s}. Without a scope the threshold is global
 * (every load sample of the run). Pure.
 * <ul>
 *  <li>metrics: {@code p50} ({@code median}), {@code p90}, {@code p95}, {@code p99}, {@code avg} ({@code mean}),
 *      {@code max} (latency, ms by default, units {@code us}, {@code ms}, {@code s}); {@code error_rate} (fraction
 *      0..1, or a percentage with {@code %}); {@code errors} (count); {@code rps} ({@code throughput}, requests/s)</li>
 *  <li>operators: {@code <}, {@code <=}, {@code >}, {@code >=}, or {@code lt}, {@code le}, {@code gt}, {@code ge}
 *      (handy in XML, where {@code <} must be escaped)</li>
 * </ul>
 */
public final class SloThreshold {

    public enum Kind { LATENCY, RATE, COUNT, THROUGHPUT }

    public enum Metric {
        P50("lat_p50_ms", Kind.LATENCY), P90("lat_p90_ms", Kind.LATENCY), P95("lat_p95_ms", Kind.LATENCY),
        P99("lat_p99_ms", Kind.LATENCY), AVG("lat_avg_ms", Kind.LATENCY), MAX("lat_max_ms", Kind.LATENCY),
        ERROR_RATE(null, Kind.RATE), ERRORS(null, Kind.COUNT), RPS("rps", Kind.THROUGHPUT);

        /** The {@code PerfSummary} key the metric reads, or null when it is derived. */
        public final String key;
        public final Kind kind;

        Metric(String key, Kind kind) {
            this.key = key;
            this.kind = kind;
        }

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Metric of(String s) {
            switch (s.toLowerCase(Locale.ROOT)) {
                case "p50": case "median": return P50;
                case "p90": return P90;
                case "p95": return P95;
                case "p99": return P99;
                case "avg": case "mean": return AVG;
                case "max": return MAX;
                case "error_rate": case "errorrate": case "err_rate": return ERROR_RATE;
                case "errors": return ERRORS;
                case "rps": case "throughput": return RPS;
                default: return null;
            }
        }
    }

    public enum Op {
        LT("<"), LE("<="), GT(">"), GE(">=");

        public final String sym;

        Op(String sym) {
            this.sym = sym;
        }

        static Op of(String s) {
            switch (s.toLowerCase(Locale.ROOT)) {
                case "<": case "lt": return LT;
                case "<=": case "le": return LE;
                case ">": case "gt": return GT;
                case ">=": case "ge": return GE;
                default: return null;
            }
        }

        /** True when {@code actual} meets the threshold. */
        public boolean holds(double actual, double limit) {
            switch (this) {
                case LT: return actual < limit;
                case LE: return actual <= limit;
                case GT: return actual > limit;
                default: return actual >= limit;
            }
        }

        /** "Smaller is better" ({@code <}, {@code <=}): the worst sample is the largest. */
        public boolean upper() {
            return this == LT || this == LE;
        }
    }

    private static final Pattern P = Pattern.compile(
            "^\\s*([A-Za-z_][A-Za-z_0-9]*)\\s*(<=|>=|<|>|(?<=\\s)(?:lt|le|gt|ge)(?=\\s))\\s*([0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)\\s*([A-Za-z%/]*)\\s*$",
            Pattern.CASE_INSENSITIVE);

    /** Case-name glob ({@code *}, {@code ?}), or null for a global threshold. */
    public final String scope;
    public final Metric metric;
    public final Op op;
    /** The limit in the metric's canonical unit: ms, fraction, count or requests/s. */
    public final double limit;
    /** The threshold as written (trimmed). */
    public final String text;
    private final Pattern scopeRe;

    private SloThreshold(String scope, Metric metric, Op op, double limit, String text) {
        this.scope = scope;
        this.metric = metric;
        this.op = op;
        this.limit = limit;
        this.text = text;
        this.scopeRe = scope == null ? null : Pattern.compile(globToRegex(scope));
    }

    /** Parses one threshold; throws {@link IllegalArgumentException} with a readable message on bad input. */
    public static SloThreshold parse(String spec) {
        if (spec == null || spec.trim().isEmpty()) throw new IllegalArgumentException("empty SLO threshold");
        String text = spec.trim();
        String scope = null, body = text;
        int c = text.lastIndexOf(':');
        if (c >= 0) {
            scope = text.substring(0, c).trim();
            body = text.substring(c + 1);
            if (scope.isEmpty()) throw new IllegalArgumentException("SLO threshold '" + text + "': empty scope before ':'");
        }
        Matcher m = P.matcher(body);
        if (!m.matches()) {
            throw new IllegalArgumentException("SLO threshold '" + text
                    + "': expected '[case-glob:] <metric> <op> <value>[unit]', e.g. 'p95 < 300ms' or 'error_rate <= 1%'");
        }
        Metric metric = Metric.of(m.group(1));
        if (metric == null) {
            throw new IllegalArgumentException("SLO threshold '" + text + "': unknown metric '" + m.group(1)
                    + "' (p50, p90, p95, p99, avg, max, error_rate, errors, rps)");
        }
        Op op = Op.of(m.group(2));
        double v = Double.parseDouble(m.group(3));
        String unit = m.group(4).toLowerCase(Locale.ROOT);
        double limit;
        switch (metric.kind) {
            case LATENCY:
                if (unit.isEmpty() || unit.equals("ms")) limit = v;
                else if (unit.equals("s")) limit = v * 1000d;
                else if (unit.equals("us")) limit = v / 1000d;
                else throw badUnit(text, unit, "ms, s or us");
                break;
            case RATE:
                if (unit.equals("%")) limit = v / 100d;
                else if (unit.isEmpty()) limit = v;
                else throw badUnit(text, unit, "% or none (a fraction)");
                if (limit > 1d) {
                    throw new IllegalArgumentException("SLO threshold '" + text + "': an error rate is 0..1, or a percentage with '%'");
                }
                break;
            case COUNT:
                if (!unit.isEmpty()) throw badUnit(text, unit, "none (a count)");
                limit = v;
                break;
            default:
                if (!unit.isEmpty() && !unit.equals("rps") && !unit.equals("/s")) throw badUnit(text, unit, "rps, /s or none");
                limit = v;
        }
        return new SloThreshold(scope, metric, op, limit, text);
    }

    /**
     * Parses a list separated by {@code ;}, {@code ,} or new lines. Blank entries are skipped. Null or blank gives
     * an empty list. Every bad entry is reported in one exception.
     */
    public static List<SloThreshold> parseAll(String spec) {
        if (spec == null || spec.trim().isEmpty()) return Collections.emptyList();
        List<SloThreshold> out = new ArrayList<SloThreshold>();
        List<String> errs = new ArrayList<String>();
        for (String part : spec.split("[;,\\r\\n]+")) {
            if (part.trim().isEmpty()) continue;
            try {
                out.add(parse(part));
            } catch (IllegalArgumentException e) {
                errs.add(e.getMessage());
            }
        }
        if (!errs.isEmpty()) throw new IllegalArgumentException(String.join("; ", errs));
        return out;
    }

    /** True when this threshold applies to the load sample of the case labelled {@code endpoint}. */
    public boolean matches(String endpoint) {
        return scopeRe == null || (endpoint != null && scopeRe.matcher(endpoint).matches());
    }

    /** The limit as written for display: {@code 300ms}, {@code 1%}, {@code 200 rps}. */
    public String limitText() {
        return format(metric, limit);
    }

    static String format(Metric metric, double v) {
        switch (metric.kind) {
            case LATENCY: return num(v) + "ms";
            case RATE: return num(v * 100d) + "%";
            case COUNT: return num(v);
            default: return num(v) + " rps";
        }
    }

    static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return String.valueOf((long) v);
        String s = String.format(Locale.ROOT, Math.abs(v) >= 1 ? "%.3f" : "%.4f", v);
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    private static IllegalArgumentException badUnit(String text, String unit, String allowed) {
        return new IllegalArgumentException("SLO threshold '" + text + "': unit '" + unit + "' not allowed here (" + allowed + ")");
    }

    static String globToRegex(String glob) {
        StringBuilder b = new StringBuilder();
        for (char ch : glob.toCharArray()) {
            if (ch == '*') b.append(".*");
            else if (ch == '?') b.append('.');
            else b.append(Pattern.quote(String.valueOf(ch)));
        }
        return b.toString();
    }

    @Override
    public String toString() {
        return text;
    }
}
