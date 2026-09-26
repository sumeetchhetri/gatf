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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ170: OTLP metrics over HTTP with the JSON encoding ({@code ExportMetricsServiceRequest}, POST to {@code /v1/metrics}).
 * Points with the same name become one metric: GAUGE → {@code gauge}, COUNTER → a monotonic cumulative {@code sum}
 * ({@code asInt}), SUMMARY → {@code summary} with {@code quantileValues}. Tags become data-point attributes; the
 * resource carries {@code service.name=gatf}. 64-bit integers are JSON strings, as the OTLP/JSON mapping requires;
 * a non-finite gauge is left out. Pure (hand-written JSON, no library).
 */
public final class OtlpJsonEncoder implements MetricsEncoder {

    private final String serviceName;

    public OtlpJsonEncoder() {
        this("gatf");
    }

    public OtlpJsonEncoder(String serviceName) {
        this.serviceName = serviceName == null || serviceName.isBlank() ? "gatf" : serviceName;
    }

    public String type() {
        return "otlp";
    }

    public Map<String, String> headers() {
        return Map.of("Content-Type", "application/json");
    }

    public byte[] encode(List<MetricSnapshot> batch) {
        Map<String, List<MetricPoint>> byName = new LinkedHashMap<String, List<MetricPoint>>();
        for (MetricSnapshot s : batch) {
            for (MetricPoint p : s.points) {
                if (p.kind == MetricPoint.Kind.GAUGE && (Double.isNaN(p.value) || Double.isInfinite(p.value))) continue;
                byName.computeIfAbsent(p.name + "\u0000" + p.kind, k -> new ArrayList<MetricPoint>()).add(p);
            }
        }
        if (byName.isEmpty()) return null;
        StringBuilder b = new StringBuilder(1024);
        b.append("{\"resourceMetrics\":[{\"resource\":{\"attributes\":[");
        attr(b, "service.name", serviceName);
        b.append("]},\"scopeMetrics\":[{\"scope\":{\"name\":\"gatf.load\"},\"metrics\":[");
        boolean firstMetric = true;
        for (List<MetricPoint> pts : byName.values()) {
            MetricPoint p0 = pts.get(0);
            if (!firstMetric) b.append(',');
            firstMetric = false;
            b.append("{\"name\":").append(str(p0.name)).append(",\"unit\":").append(str(p0.unit == null ? "" : p0.unit)).append(',');
            switch (p0.kind) {
                case GAUGE:
                    b.append("\"gauge\":{\"dataPoints\":[");
                    break;
                case COUNTER:
                    b.append("\"sum\":{\"aggregationTemporality\":2,\"isMonotonic\":true,\"dataPoints\":[");
                    break;
                case SUMMARY:
                    b.append("\"summary\":{\"dataPoints\":[");
                    break;
            }
            for (int i = 0; i < pts.size(); i++) {
                if (i > 0) b.append(',');
                dataPoint(b, pts.get(i));
            }
            b.append("]}}");
        }
        b.append("]}]}]}");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void dataPoint(StringBuilder b, MetricPoint p) {
        b.append("{\"attributes\":[");
        boolean first = true;
        for (Map.Entry<String, String> t : p.tags.entrySet()) {
            if (!first) b.append(',');
            first = false;
            attr(b, t.getKey(), t.getValue());
        }
        b.append(']');
        if (p.kind != MetricPoint.Kind.GAUGE) b.append(",\"startTimeUnixNano\":\"").append(p.startMs * 1_000_000L).append('"');
        b.append(",\"timeUnixNano\":\"").append(p.timeMs * 1_000_000L).append('"');
        switch (p.kind) {
            case GAUGE:
                b.append(",\"asDouble\":").append(num(p.value));
                break;
            case COUNTER:
                b.append(",\"asInt\":\"").append((long) p.value).append('"');
                break;
            case SUMMARY:
                b.append(",\"count\":\"").append(p.count).append("\",\"sum\":").append(num(p.sum)).append(",\"quantileValues\":[");
                boolean fq = true;
                for (int i = 0; i < p.quantiles.length; i++) {
                    if (Double.isNaN(p.quantileValues[i]) || Double.isInfinite(p.quantileValues[i])) continue;
                    if (!fq) b.append(',');
                    fq = false;
                    b.append("{\"quantile\":").append(num(p.quantiles[i])).append(",\"value\":").append(num(p.quantileValues[i])).append('}');
                }
                b.append(']');
                break;
        }
        b.append('}');
    }

    private static void attr(StringBuilder b, String k, String v) {
        b.append("{\"key\":").append(str(k)).append(",\"value\":{\"stringValue\":").append(str(v)).append("}}");
    }

    private static String num(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "0";
        return v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v);
    }

    static String str(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
