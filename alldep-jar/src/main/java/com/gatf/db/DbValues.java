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

import java.io.Reader;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Struct;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Δ184: value mapping for every provider. The old SQL provider rejected any column outside a scalar whitelist
 * (UUID, JSON, ARRAY, CLOB, BLOB, XML failed the query); now every type maps:
 * <ul>
 * <li>scalars keep the driver's text form ({@code ResultSet.getString}) in text mode, exactly as before;</li>
 * <li>CLOB/NCLOB/SQLXML → their text; BLOB/BINARY → base64; ARRAY/STRUCT → a JSON array;</li>
 * <li>Mongo documents, maps and lists → JSON; {@code ObjectId} → its hex; anything else → {@code toString()}.</li>
 * </ul>
 * Large objects are read while the row is current, because they are invalid once the result set closes.
 */
public final class DbValues {

    /** Marker for an explicit SQL NULL in a named-bind lookup ({@code Optional} can't hold null). */
    public static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "NULL";
        }
    };

    /** Characters read from a CLOB/XML at most (8 MiB): a test value, not a dump. */
    static final int MAX_LOB_CHARS = 8 * 1024 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    private DbValues() {
    }

    /** The column types the pre-Δ184 provider accepted; read with {@code getString} in text mode for compatibility. */
    static boolean isLegacyScalar(int type) {
        switch (type) {
            case Types.BIGINT: case Types.BIT: case Types.BOOLEAN: case Types.CHAR: case Types.DATE: case Types.DECIMAL:
            case Types.DOUBLE: case Types.FLOAT: case Types.INTEGER: case Types.LONGNVARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NULL: case Types.NUMERIC: case Types.NVARCHAR: case Types.REAL:
            case Types.SMALLINT: case Types.TIME: case Types.TINYINT: case Types.TIMESTAMP: case Types.VARCHAR:
                return true;
            default:
                return false;
        }
    }

    /** Reads column {@code i} (1-based) of the current row into a detached Java value. */
    static Object read(ResultSet rs, int i, int sqlType, boolean asText) throws SQLException {
        if (asText && isLegacyScalar(sqlType)) {
            return rs.getString(i);
        }
        Object o = rs.getObject(i);
        if (o == null || rs.wasNull()) return null;
        Object d = detach(o);
        boolean binaryColumn = sqlType == Types.BINARY || sqlType == Types.VARBINARY || sqlType == Types.LONGVARBINARY || sqlType == Types.BLOB;
        if (asText && (!isPlain(d) || (d instanceof byte[] && !binaryColumn))) {
            // a vendor object (oracle.sql.TIMESTAMPTZ, PGobject, ...) whose toString() may be Class@hash: the driver's text
            try {
                String s = rs.getString(i);
                if (s != null) return s;
            } catch (SQLException | RuntimeException e) {
                // fall back to toString()
            }
        }
        return d;
    }

    /** JDK and mapped types whose text form is meaningful. */
    private static boolean isPlain(Object d) {
        return d instanceof String || d instanceof Number || d instanceof Boolean || d instanceof byte[] || d instanceof List
                || d instanceof Map || d instanceof java.util.UUID || d instanceof java.time.temporal.TemporalAccessor
                || d instanceof java.util.Date || d instanceof Character;
    }

    /** Converts JDBC handle types (LOBs, arrays, structs) into plain values that outlive the result set. */
    static Object detach(Object o) throws SQLException {
        if (o instanceof Clob) {
            Clob c = (Clob) o;
            try (Reader r = c.getCharacterStream()) {
                StringBuilder b = new StringBuilder();
                char[] buf = new char[8192];
                int k;
                while ((k = r.read(buf)) > 0 && b.length() < MAX_LOB_CHARS) b.append(buf, 0, k);
                return b.length() > MAX_LOB_CHARS ? b.substring(0, MAX_LOB_CHARS) : b.toString();
            } catch (java.io.IOException e) {
                throw new SQLException("Reading CLOB failed", e);
            } finally {
                try { c.free(); } catch (Throwable ignore) { }
            }
        }
        if (o instanceof Blob) {
            Blob b = (Blob) o;
            try {
                long len = Math.min(b.length(), MAX_LOB_CHARS);
                return b.getBytes(1, (int) len);
            } finally {
                try { b.free(); } catch (Throwable ignore) { }
            }
        }
        if (o instanceof SQLXML) {
            SQLXML x = (SQLXML) o;
            try {
                return x.getString();
            } finally {
                try { x.free(); } catch (Throwable ignore) { }
            }
        }
        if (o instanceof Array) {
            Array a = (Array) o;
            try {
                Object arr = a.getArray();
                return toList(arr);
            } finally {
                try { a.free(); } catch (Throwable ignore) { }
            }
        }
        if (o instanceof Struct) {
            Object[] attrs = ((Struct) o).getAttributes();
            List<Object> l = new ArrayList<>();
            for (Object x : attrs) l.add(x == null ? null : detach(x));
            return l;
        }
        if (o instanceof Object[]) {
            return toList(o);
        }
        return o;
    }

    private static List<Object> toList(Object arr) throws SQLException {
        List<Object> l = new ArrayList<>();
        if (arr instanceof Object[]) {
            for (Object x : (Object[]) arr) l.add(x == null ? null : detach(x));
        } else if (arr != null && arr.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(arr);
            for (int i = 0; i < n; i++) l.add(java.lang.reflect.Array.get(arr, i));
        }
        return l;
    }

    /** Text form of any mapped value; null stays null. */
    public static String asString(Object o) {
        if (o == null) return null;
        if (o instanceof String) return (String) o;
        if (o instanceof byte[]) return Base64.getEncoder().encodeToString((byte[]) o);
        if (o instanceof char[]) return new String((char[]) o);
        if (isBsonDocument(o)) return bsonJson(o);
        if (o.getClass().getName().equals("org.bson.types.ObjectId")) return o.toString();
        if (o instanceof Map || o instanceof List || o.getClass().isArray()) {
            try {
                return JSON.writeValueAsString(jsonable(o));
            } catch (JsonProcessingException e) {
                return String.valueOf(o);
            }
        }
        return o.toString();
    }

    /** Value at a dotted path ({@code address.city}, {@code items.0.sku}) in a document; null when absent. */
    static Object[] path(Map<String, Object> doc, String path) {
        if (doc.containsKey(path)) return new Object[] {doc.get(path)};
        Object cur = doc;
        for (String part : path.split("\\.")) {
            if (cur instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) cur;
                if (!m.containsKey(part)) return null;
                cur = m.get(part);
            } else if (cur instanceof List && part.matches("\\d+")) {
                List<?> l = (List<?>) cur;
                int idx = Integer.parseInt(part);
                if (idx >= l.size()) return null;
                cur = l.get(idx);
            } else {
                return null;
            }
        }
        return new Object[] {cur};
    }

    /** Lists/maps with BSON or binary leaves turned into JSON-friendly values. */
    private static Object jsonable(Object o) {
        if (o == null) return null;
        if (o instanceof byte[]) return Base64.getEncoder().encodeToString((byte[]) o);
        if (o.getClass().getName().equals("org.bson.types.ObjectId")) return o.toString();
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) m.put(String.valueOf(e.getKey()), jsonable(e.getValue()));
            return m;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<?>) o) l.add(jsonable(x));
            return l;
        }
        if (o instanceof Object[]) return jsonable(Arrays.asList((Object[]) o));
        if (o instanceof Number || o instanceof Boolean || o instanceof String) return o;
        return o.toString();
    }

    private static boolean isBsonDocument(Object o) {
        return o.getClass().getName().equals("org.bson.Document");
    }

    private static String bsonJson(Object o) {
        // relaxed extended JSON: {"n": 1, "when": {"$date": "..."}}, readable and parseable
        return ((org.bson.Document) o).toJson(org.bson.json.JsonWriterSettings.builder()
                .outputMode(org.bson.json.JsonMode.RELAXED).build());
    }
}
