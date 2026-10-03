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
package com.gatf.db;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ199: Cassandra value mapping, pure (no driver types).
 *
 * <ul>
 * <li>{@link #coerce}: a bound value (workflow variables are text) to the Java type the CQL column expects, because
 *     the driver's codecs are strict ({@code "42"} can't bind to an {@code int}). The value is still <b>bound</b>,
 *     never spliced into the CQL text.</li>
 * <li>{@link #normalize}: a value read from a row to a plain value: numbers, booleans and text stay; UUID, inet and
 *     date/time types become their text; {@code blob} becomes base64 (as JDBC BLOBs do); collections become lists and
 *     maps (JSON in text mode); anything else (UDT, tuple, duration) its {@code toString()}.</li>
 * </ul>
 */
public final class CqlValues {

    private static final ObjectMapper JSON = new ObjectMapper();

    private CqlValues() {
    }

    /** A read value as a plain Java value (see the class comment). */
    public static Object normalize(Object o) {
        if (o == null) return null;
        if (o instanceof String || o instanceof Boolean || o instanceof Number) return o;
        if (o instanceof ByteBuffer) {
            ByteBuffer b = ((ByteBuffer) o).duplicate();
            byte[] bytes = new byte[b.remaining()];
            b.get(bytes);
            return Base64.getEncoder().encodeToString(bytes);
        }
        if (o instanceof InetAddress) return ((InetAddress) o).getHostAddress();
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) m.put(String.valueOf(normalize(e.getKey())), normalize(e.getValue()));
            return m;
        }
        if (o instanceof Collection) {
            List<Object> l = new ArrayList<>();
            for (Object x : (Collection<?>) o) l.add(normalize(x));
            return l;
        }
        // UUID, Instant, LocalDate, LocalTime, CqlDuration, UdtValue, TupleValue, ...
        return o.toString();
    }

    /**
     * {@code value} as the Java type for the CQL type {@code cqlType} ({@code int}, {@code list<text>},
     * {@code frozen<map<text, int>>}, ...). Non-text values that already fit pass through; a type GATF doesn't know
     * (a UDT, {@code duration}) passes the value through for the driver to judge.
     *
     * @param what the bind's name for error messages ({@code :id}, {@code ?3}); the value itself is never shown
     */
    public static Object coerce(Object value, String cqlType, String what) {
        if (value == null || value == DbValues.NULL || cqlType == null) return value == DbValues.NULL ? null : value;
        String t = unfrozen(cqlType.trim().toLowerCase(Locale.ROOT));
        try {
            if (t.startsWith("list<") || t.startsWith("set<")) {
                String inner = t.substring(t.indexOf('<') + 1, t.length() - 1);
                Collection<?> src = value instanceof Collection ? (Collection<?>) value
                        : value instanceof String ? JSON.readValue((String) value, List.class) : null;
                if (src == null) return value;
                Collection<Object> out = t.startsWith("set<") ? new LinkedHashSet<>() : new ArrayList<>();
                for (Object x : src) out.add(coerce(x, inner, what));
                return out;
            }
            if (t.startsWith("map<")) {
                List<String> kv = splitTopLevel(t.substring(4, t.length() - 1));
                if (kv.size() != 2) return value;
                Map<?, ?> src = value instanceof Map ? (Map<?, ?>) value
                        : value instanceof String ? JSON.readValue((String) value, Map.class) : null;
                if (src == null) return value;
                Map<Object, Object> out = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : src.entrySet()) out.put(coerce(e.getKey(), kv.get(0), what), coerce(e.getValue(), kv.get(1), what));
                return out;
            }
            return scalar(value, t);
        } catch (DbException e) {
            throw e;
        } catch (Exception e) {
            throw new DbException("Bind value " + what + " (" + DbMask.bindPreview(value) + ") is not a valid CQL " + t);
        }
    }

    private static Object scalar(Object v, String t) throws Exception {
        String s = v instanceof String ? ((String) v).trim() : null;
        switch (t) {
            case "text": case "varchar": case "ascii":
                return v instanceof String ? v : String.valueOf(v);
            case "int":
                return v instanceof Number ? Integer.valueOf(Math.toIntExact(((Number) v).longValue())) : s != null ? Integer.valueOf(s) : v;
            case "bigint": case "counter":
                return v instanceof Number ? Long.valueOf(((Number) v).longValue()) : s != null ? Long.valueOf(s) : v;
            case "smallint":
                return v instanceof Number ? Short.valueOf(exact(((Number) v).longValue(), Short.MIN_VALUE, Short.MAX_VALUE)) : s != null ? Short.valueOf(s) : v;
            case "tinyint":
                return v instanceof Number ? Byte.valueOf((byte) exact(((Number) v).longValue(), Byte.MIN_VALUE, Byte.MAX_VALUE)) : s != null ? Byte.valueOf(s) : v;
            case "varint":
                return v instanceof BigInteger ? v : v instanceof Number ? BigInteger.valueOf(((Number) v).longValue()) : s != null ? new BigInteger(s) : v;
            case "float":
                return v instanceof Number ? Float.valueOf(((Number) v).floatValue()) : s != null ? Float.valueOf(s) : v;
            case "double":
                return v instanceof Number ? Double.valueOf(((Number) v).doubleValue()) : s != null ? Double.valueOf(s) : v;
            case "decimal":
                return v instanceof BigDecimal ? v : v instanceof Number ? new BigDecimal(v.toString()) : s != null ? new BigDecimal(s) : v;
            case "boolean":
                if (v instanceof Boolean) return v;
                if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
                throw new IllegalArgumentException("boolean");
            case "uuid": case "timeuuid":
                return s != null ? UUID.fromString(s) : v;
            case "timestamp":
                return s != null ? timestamp(s) : v;
            case "date":
                return s != null ? LocalDate.parse(s) : v;
            case "time":
                return s != null ? LocalTime.parse(s) : v;
            case "inet":
                // literal addresses only: InetAddress.getByName would resolve a host name through DNS
                if (s != null && !s.matches("[0-9A-Fa-f:.%]+")) throw new IllegalArgumentException("inet");
                return s != null ? InetAddress.getByName(s) : v;
            case "blob":
                if (v instanceof byte[]) return ByteBuffer.wrap((byte[]) v);
                if (s == null) return v;
                if (s.startsWith("0x") || s.startsWith("0X")) return ByteBuffer.wrap(hex(s.substring(2)));
                return ByteBuffer.wrap(Base64.getDecoder().decode(s));
            default:
                return v;
        }
    }

    private static short exact(long v, int min, int max) {
        if (v < min || v > max) throw new ArithmeticException("range");
        return (short) v;
    }

    /** ISO instant, ISO offset date-time, ISO local date-time (UTC), a date (UTC midnight) or epoch milliseconds. */
    static Instant timestamp(String s) {
        if (s.matches("-?\\d{9,}")) return Instant.ofEpochMilli(Long.parseLong(s));
        try {
            return Instant.parse(s);
        } catch (RuntimeException e) {
            // next form
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (RuntimeException e) {
            // next form
        }
        try {
            return LocalDateTime.parse(s.replace(' ', 'T')).toInstant(ZoneOffset.UTC);
        } catch (RuntimeException e) {
            // next form
        }
        return LocalDate.parse(s).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private static byte[] hex(String h) {
        if (h.length() % 2 != 0) throw new IllegalArgumentException("hex");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private static String unfrozen(String t) {
        while (t.startsWith("frozen<") && t.endsWith(">")) t = t.substring(7, t.length() - 1).trim();
        return t;
    }

    /** {@code "text, frozen<map<text, int>>"} → {@code [text, frozen<map<text, int>>]}. */
    static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') depth--;
            else if (c == ',' && depth == 0) {
                out.add(s.substring(start, i).trim());
                start = i + 1;
            }
        }
        out.add(s.substring(start).trim());
        return out;
    }

    /** Names of the consistency levels the driver accepts, for validation before connecting. */
    static final Set<String> CONSISTENCY = Set.of("ANY", "ONE", "TWO", "THREE", "QUORUM", "ALL", "LOCAL_ONE",
            "LOCAL_QUORUM", "EACH_QUORUM", "SERIAL", "LOCAL_SERIAL");

    static String consistency(String name, String where) {
        String n = name == null ? null : name.trim().toUpperCase(Locale.ROOT);
        if (n == null || !CONSISTENCY.contains(n)) {
            throw new DbException("Unknown consistency level '" + name + "' in " + where + "; use one of " + new java.util.TreeSet<>(CONSISTENCY));
        }
        return n;
    }
}
