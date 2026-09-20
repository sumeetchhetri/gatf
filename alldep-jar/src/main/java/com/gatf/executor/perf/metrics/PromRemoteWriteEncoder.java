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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Δ170: Prometheus remote-write 1.0: a snappy-compressed (block format) protobuf {@code prometheus.WriteRequest}.
 * <pre>
 *   WriteRequest { repeated TimeSeries timeseries = 1; }
 *   TimeSeries   { repeated Label labels = 1; repeated Sample samples = 2; }
 *   Label        { string name = 1; string value = 2; }
 *   Sample       { double value = 1; int64 timestamp = 2; }   // timestamp in ms
 * </pre>
 * GAUGE and COUNTER map to one series each; a SUMMARY maps the Prometheus way to {@code name{quantile="q"}},
 * {@code name_sum} and {@code name_count}. Labels are sorted by name with {@code __name__} included; the samples of a
 * series keep the batch's time order. Non-finite samples are left out. Pure (hand-written protobuf, no library).
 */
public final class PromRemoteWriteEncoder implements MetricsEncoder {

    public String type() {
        return "prometheus";
    }

    public Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/x-protobuf");
        h.put("Content-Encoding", "snappy");
        h.put("X-Prometheus-Remote-Write-Version", "0.1.0");
        return h;
    }

    public byte[] encode(List<MetricSnapshot> batch) {
        byte[] pb = writeRequest(batch);
        return pb == null ? null : Snappy.compress(pb);
    }

    /** The uncompressed protobuf, or null when empty (exposed for tests). */
    static byte[] writeRequest(List<MetricSnapshot> batch) {
        Map<String, Series> series = new LinkedHashMap<String, Series>();
        for (MetricSnapshot s : batch) {
            for (MetricPoint p : s.points) {
                switch (p.kind) {
                    case GAUGE:
                    case COUNTER:
                        add(series, p.name, p.tags, null, p.value, p.timeMs);
                        break;
                    case SUMMARY:
                        for (int i = 0; i < p.quantiles.length; i++) {
                            add(series, p.name, p.tags, InfluxLineEncoder.num(p.quantiles[i]), p.quantileValues[i], p.timeMs);
                        }
                        add(series, p.name + "_sum", p.tags, null, p.sum, p.timeMs);
                        add(series, p.name + "_count", p.tags, null, p.count, p.timeMs);
                        break;
                }
            }
        }
        if (series.isEmpty()) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Series s : series.values()) {
            if (s.values.isEmpty()) continue;
            ByteArrayOutputStream ts = new ByteArrayOutputStream();
            for (Map.Entry<String, String> l : s.labels.entrySet()) {
                ByteArrayOutputStream lb = new ByteArrayOutputStream();
                bytesField(lb, 1, l.getKey().getBytes(StandardCharsets.UTF_8));
                bytesField(lb, 2, l.getValue().getBytes(StandardCharsets.UTF_8));
                bytesField(ts, 1, lb.toByteArray());
            }
            for (int i = 0; i < s.values.size(); i++) {
                ByteArrayOutputStream sb = new ByteArrayOutputStream();
                tag(sb, 1, 1);
                fixed64(sb, Double.doubleToLongBits(s.values.get(i)));
                tag(sb, 2, 0);
                varint(sb, s.times.get(i));
                bytesField(ts, 2, sb.toByteArray());
            }
            bytesField(out, 1, ts.toByteArray());
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    private static final class Series {
        final TreeMap<String, String> labels;
        final List<Double> values = new ArrayList<Double>();
        final List<Long> times = new ArrayList<Long>();

        Series(TreeMap<String, String> labels) {
            this.labels = labels;
        }
    }

    private static void add(Map<String, Series> series, String name, Map<String, String> tags, String quantile, double v, long t) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return;
        TreeMap<String, String> labels = new TreeMap<String, String>();
        for (Map.Entry<String, String> e : tags.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) labels.put(e.getKey(), e.getValue());
        }
        if (quantile != null) labels.put("quantile", quantile);
        labels.put("__name__", name);
        String key = labels.toString();
        Series s = series.computeIfAbsent(key, k -> new Series(labels));
        if (!s.times.isEmpty() && s.times.get(s.times.size() - 1) >= t) {
            // same series twice at one ms (two snapshots in a tick): keep the later value, keep timestamps increasing
            if (s.times.get(s.times.size() - 1) == t) s.values.set(s.values.size() - 1, v);
            return;
        }
        s.values.add(v);
        s.times.add(t);
    }

    static void tag(ByteArrayOutputStream o, int field, int wire) {
        varint(o, ((long) field << 3) | wire);
    }

    static void varint(ByteArrayOutputStream o, long v) {
        while ((v & ~0x7FL) != 0) {
            o.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
    }

    static void fixed64(ByteArrayOutputStream o, long v) {
        for (int i = 0; i < 8; i++) o.write((int) (v >>> (8 * i)) & 0xFF);
    }

    static void bytesField(ByteArrayOutputStream o, int field, byte[] b) {
        tag(o, field, 2);
        varint(o, b.length);
        o.write(b, 0, b.length);
    }
}
