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
 * Δ170 test side: independent decoders for what the encoders write, so a test checks the wire format rather than
 * trusting the encoder. A full snappy block decoder (literals and all three copy kinds), a protobuf reader for
 * {@code prometheus.WriteRequest}, and an InfluxDB line-protocol parser that honours escapes.
 */
final class MetricsWire {

    private MetricsWire() {}

    // ------------------------------------------------------------------------------------------------ snappy

    static byte[] unsnappy(byte[] in) {
        int[] pos = { 0 };
        long n = varint(in, pos);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) n);
        byte[] buf = new byte[(int) n];
        int o = 0;
        int p = pos[0];
        while (p < in.length) {
            int tag = in[p++] & 0xFF;
            int kind = tag & 3;
            if (kind == 0) {
                int len = tag >>> 2;
                if (len >= 60) {
                    int bytes = len - 59;
                    len = 0;
                    for (int i = 0; i < bytes; i++) len |= (in[p++] & 0xFF) << (8 * i);
                }
                len += 1;
                System.arraycopy(in, p, buf, o, len);
                p += len;
                o += len;
            } else {
                int len, off;
                if (kind == 1) {
                    len = ((tag >>> 2) & 7) + 4;
                    off = ((tag >>> 5) << 8) | (in[p++] & 0xFF);
                } else if (kind == 2) {
                    len = (tag >>> 2) + 1;
                    off = (in[p] & 0xFF) | (in[p + 1] & 0xFF) << 8;
                    p += 2;
                } else {
                    len = (tag >>> 2) + 1;
                    off = (in[p] & 0xFF) | (in[p + 1] & 0xFF) << 8 | (in[p + 2] & 0xFF) << 16 | (in[p + 3] & 0xFF) << 24;
                    p += 4;
                }
                if (off <= 0 || off > o) throw new IllegalStateException("bad copy offset " + off + " at " + o);
                for (int i = 0; i < len; i++) buf[o + i] = buf[o - off + i];
                o += len;
            }
        }
        if (o != n) throw new IllegalStateException("length " + o + " != preamble " + n);
        out.write(buf, 0, o);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------------------------------------ protobuf

    static final class Series {
        final TreeMap<String, String> labels = new TreeMap<String, String>();
        final List<String> labelOrder = new ArrayList<String>();
        final List<double[]> samples = new ArrayList<double[]>();   // {value, timestampMs}

        String name() { return labels.get("__name__"); }

        double last() { return samples.get(samples.size() - 1)[0]; }

        @Override
        public String toString() { return labels + "=" + samples.size(); }
    }

    static List<Series> writeRequest(byte[] pb) {
        List<Series> out = new ArrayList<Series>();
        int[] pos = { 0 };
        while (pos[0] < pb.length) {
            long key = varint(pb, pos);
            if (key >>> 3 != 1 || (key & 7) != 2) throw new IllegalStateException("WriteRequest: unexpected field " + (key >>> 3));
            byte[] ts = bytes(pb, pos);
            Series s = new Series();
            int[] tp = { 0 };
            while (tp[0] < ts.length) {
                long k = varint(ts, tp);
                byte[] sub = bytes(ts, tp);
                int[] sp = { 0 };
                if (k >>> 3 == 1) {
                    String name = null, value = null;
                    while (sp[0] < sub.length) {
                        long lk = varint(sub, sp);
                        String v = new String(bytes(sub, sp), StandardCharsets.UTF_8);
                        if (lk >>> 3 == 1) name = v; else value = v;
                    }
                    s.labels.put(name, value);
                    s.labelOrder.add(name);
                } else if (k >>> 3 == 2) {
                    double v = Double.NaN;
                    long t = -1;
                    while (sp[0] < sub.length) {
                        long sk = varint(sub, sp);
                        if (sk == ((1 << 3) | 1)) {
                            long bits = 0;
                            for (int i = 0; i < 8; i++) bits |= (sub[sp[0] + i] & 0xFFL) << (8 * i);
                            sp[0] += 8;
                            v = Double.longBitsToDouble(bits);
                        } else if (sk == (2 << 3)) {
                            t = varint(sub, sp);
                        } else {
                            throw new IllegalStateException("Sample: unexpected key " + sk);
                        }
                    }
                    s.samples.add(new double[] { v, t });
                } else {
                    throw new IllegalStateException("TimeSeries: unexpected field " + (k >>> 3));
                }
            }
            out.add(s);
        }
        return out;
    }

    static Series find(List<Series> all, String name, Map<String, String> must) {
        for (Series s : all) {
            if (!name.equals(s.name())) continue;
            boolean ok = true;
            for (Map.Entry<String, String> e : must.entrySet()) ok &= e.getValue().equals(s.labels.get(e.getKey()));
            if (ok) return s;
        }
        return null;
    }

    private static long varint(byte[] b, int[] pos) {
        long v = 0;
        int shift = 0;
        while (true) {
            int x = b[pos[0]++] & 0xFF;
            v |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return v;
            shift += 7;
        }
    }

    private static byte[] bytes(byte[] b, int[] pos) {
        int len = (int) varint(b, pos);
        byte[] o = new byte[len];
        System.arraycopy(b, pos[0], o, 0, len);
        pos[0] += len;
        return o;
    }

    // ------------------------------------------------------------------------------------------------ influx

    static final class Line {
        String measurement;
        final Map<String, String> tags = new LinkedHashMap<String, String>();
        final Map<String, String> fields = new LinkedHashMap<String, String>();
        long ts;

        double num(String f) {
            String v = fields.get(f);
            return Double.parseDouble(v.endsWith("i") ? v.substring(0, v.length() - 1) : v);
        }
    }

    static List<Line> influx(String body) {
        List<Line> out = new ArrayList<Line>();
        for (String raw : body.split("\n")) {
            if (raw.isEmpty()) continue;
            List<String> parts = splitUnescaped(raw, ' ');
            if (parts.size() != 3) throw new IllegalStateException("line needs 3 parts: " + raw);
            Line l = new Line();
            List<String> head = splitUnescaped(parts.get(0), ',');
            l.measurement = unescape(head.get(0));
            for (int i = 1; i < head.size(); i++) {
                List<String> kv = splitUnescaped(head.get(i), '=');
                if (kv.size() != 2) throw new IllegalStateException("bad tag: " + head.get(i));
                l.tags.put(unescape(kv.get(0)), unescape(kv.get(1)));
            }
            for (String f : splitUnescaped(parts.get(1), ',')) {
                List<String> kv = splitUnescaped(f, '=');
                l.fields.put(unescape(kv.get(0)), kv.get(1));
            }
            l.ts = Long.parseLong(parts.get(2));
            out.add(l);
        }
        return out;
    }

    static Line findLine(List<Line> lines, String m, Map<String, String> must) {
        for (Line l : lines) {
            if (!l.measurement.equals(m)) continue;
            boolean ok = true;
            for (Map.Entry<String, String> e : must.entrySet()) ok &= e.getValue().equals(l.tags.get(e.getKey()));
            if (ok) return l;
        }
        return null;
    }

    private static List<String> splitUnescaped(String s, char sep) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                cur.append(c).append(s.charAt(++i));
            } else if (c == sep) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) c = s.charAt(++i);
            b.append(c);
        }
        return b.toString();
    }
}
