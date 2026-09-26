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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Δ170: InfluxDB line protocol, nanosecond timestamps (use {@code precision=ns} on a v2 URL; it is the v1 default).
 * One line per point, the metric name as the measurement:
 * <pre>
 *   gatf_load_rps,endpoint=GET\ /api,run=r1 value=812.5 1731740000000000000
 *   gatf_load_requests_total,run=r1 value=24375i 1731740000000000000
 *   gatf_load_latency_ms,run=r1 count=24375i,sum=97500,p50=3.1,p90=6.2,p99=11.8,max=40.2 1731740000000000000
 * </pre>
 * Non-finite values are left out (line protocol has no NaN); empty tag values are left out (not allowed). Pure.
 */
public final class InfluxLineEncoder implements MetricsEncoder {

    public String type() {
        return "influx";
    }

    public Map<String, String> headers() {
        return Map.of("Content-Type", "text/plain; charset=utf-8");
    }

    public byte[] encode(List<MetricSnapshot> batch) {
        StringBuilder b = new StringBuilder();
        for (MetricSnapshot s : batch) {
            for (MetricPoint p : s.points) line(b, p);
        }
        return b.length() == 0 ? null : b.toString().getBytes(StandardCharsets.UTF_8);
    }

    static void line(StringBuilder out, MetricPoint p) {
        StringBuilder fields = new StringBuilder();
        switch (p.kind) {
            case GAUGE:
                field(fields, "value", p.value);
                break;
            case COUNTER:
                sep(fields).append("value=").append((long) p.value).append('i');
                break;
            case SUMMARY:
                sep(fields).append("count=").append(p.count).append('i');
                field(fields, "sum", p.sum);
                for (int i = 0; i < p.quantiles.length; i++) field(fields, quantileField(p.quantiles[i]), p.quantileValues[i]);
                break;
        }
        if (fields.length() == 0) return;
        out.append(escape(p.name, false));
        for (Map.Entry<String, String> t : p.tags.entrySet()) {
            if (t.getValue() == null || t.getValue().isEmpty()) continue;
            out.append(',').append(escape(t.getKey(), true)).append('=').append(escape(t.getValue(), true));
        }
        out.append(' ').append(fields).append(' ').append(p.timeMs * 1_000_000L).append('\n');
    }

    /** 0.5 → p50, 0.99 → p99, 0.999 → p99_9, 1 → max. */
    static String quantileField(double q) {
        if (q >= 1) return "max";
        String s = new BigDecimal(Double.toString(q * 100)).stripTrailingZeros().toPlainString();
        return "p" + s.replace('.', '_');
    }

    private static void field(StringBuilder f, String k, double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return;
        sep(f).append(k).append('=').append(num(v));
    }

    private static StringBuilder sep(StringBuilder f) {
        return f.length() == 0 ? f : f.append(',');
    }

    /** A float field: plain decimal, never exponent notation. */
    static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        return new BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
    }

    /** Measurement: escape comma, space, backslash. Tag key/value: also equals sign. Newlines become spaces. */
    static String escape(String s, boolean tag) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') c = ' ';
            if (c == ',' || c == ' ' || c == '\\' || (tag && c == '=')) b.append('\\');
            b.append(c);
        }
        return b.toString();
    }
}
