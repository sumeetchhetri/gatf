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
package com.gatf.db.fixture;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.gatf.db.DbException;
import com.gatf.db.DbValues;

/**
 * Δ201: every row of one table (or collection) at one moment, with the columns that identify a row ({@link #key()}).
 * An empty key means the table has no primary key: rows are then identified by all their values, so a diff can
 * report inserted and deleted rows but never an update.
 */
public final class TableSnapshot {

    static final String NULL = "\u0000NULL";
    static final String ABSENT = "\u0000ABSENT";

    private final String table;
    private final List<String> columns;
    private final List<String> key;
    private final List<Map<String, Object>> rows;
    private final Set<String> generated;
    private Map<String, Object> meta = Map.of();

    public TableSnapshot(String table, List<String> columns, List<String> key, List<Map<String, Object>> rows) {
        this(table, columns, key, rows, null);
    }

    /** @param generated columns the database computes (never written back by a restore) */
    public TableSnapshot(String table, List<String> columns, List<String> key, List<Map<String, Object>> rows, Set<String> generated) {
        this.generated = Collections.unmodifiableSet(new LinkedHashSet<>(generated == null ? Set.of() : generated));
        this.table = table;
        this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
        this.key = Collections.unmodifiableList(new ArrayList<>(key == null ? List.of() : key));
        List<Map<String, Object>> copy = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) copy.add(Collections.unmodifiableMap(new LinkedHashMap<>(r)));
        this.rows = Collections.unmodifiableList(copy);
    }

    public String table() { return table; }
    public List<String> columns() { return columns; }
    public List<String> key() { return key; }
    public List<Map<String, Object>> rows() { return rows; }
    public boolean hasKey() { return !key.isEmpty(); }
    public Set<String> generated() { return generated; }

    /**
     * Δ219: per-table facts a store records beside the rows: {@link #EXPIRES_AT} / {@link #PTTL} (a Redis key's TTL),
     * {@link #MISSING} (the index did not exist), {@link #DERIVED_FROM} / {@link #ENDS} (Neo4j relationships). Null when
     * not recorded.
     */
    public Object meta(String name) { return meta.get(name); }

    /** Δ219: a copy of this snapshot with one more {@link #meta} entry. */
    public TableSnapshot withMeta(String name, Object value) {
        TableSnapshot t = new TableSnapshot(table, columns, key, rows, generated);
        Map<String, Object> m = new LinkedHashMap<>(meta);
        m.put(name, value);
        t.meta = Collections.unmodifiableMap(m);
        return t;
    }

    /** Δ219: this snapshot's facts with other rows (the same table, an expected state). */
    TableSnapshot withRows(List<Map<String, Object>> newRows) {
        TableSnapshot t = new TableSnapshot(table, columns, key, newRows, generated);
        t.meta = meta;
        return t;
    }

    /** Δ219: this snapshot compared by whole rows (no key), with its facts. */
    TableSnapshot keyless() {
        TableSnapshot t = new TableSnapshot(table, columns, List.of(), rows, generated);
        t.meta = meta;
        return t;
    }

    /** Δ219 meta: when the key expires, epoch ms on GATF's clock; -1 when it has no TTL. Absent when the key is. */
    public static final String EXPIRES_AT = "expiresAt";
    /** Δ219 meta: the key's {@code PTTL} at the snapshot (ms, -1 = none), for messages. */
    public static final String PTTL = "pttl";
    /** Δ219 meta: {@code true} when the table (search index) did not exist at the snapshot. */
    public static final String MISSING = "missing";
    /** Δ219 meta: the tracked table a derived table (Neo4j relationships) belongs to. */
    public static final String DERIVED_FROM = "derivedFrom";
    /** Δ219 meta: the tracked labels and their keys a relationship's end node may have ({@code Map<String, List<String>>}). */
    public static final String ENDS = "ends";

    /** {@code row} without the generated columns: what a restore may write. */
    public Map<String, Object> writable(Map<String, Object> row) {
        if (generated.isEmpty()) return row;
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.keySet().removeIf(c -> containsIgnoreCase(generated, c));
        return out;
    }

    /** {@code cols} without the generated columns. */
    public List<String> writable(List<String> cols) {
        List<String> out = new ArrayList<>();
        for (String c : cols) if (!containsIgnoreCase(generated, c)) out.add(c);
        return out;
    }

    private static boolean containsIgnoreCase(Set<String> set, String c) {
        for (String s : set) if (s.equalsIgnoreCase(c)) return true;
        return false;
    }

    /** Throws when the key does not identify rows uniquely (a restore by that key would delete too much). */
    public TableSnapshot checkUniqueKey() {
        if (!hasKey()) return this;
        for (Map.Entry<String, List<Map<String, Object>>> e : byIdentity().entrySet()) {
            if (e.getValue().size() > 1) {
                throw new DbException("Key " + key + " of " + table + " is not unique (" + e.getValue().size()
                        + " rows share one value); name columns that identify a row, or none for a whole-row match");
            }
        }
        return this;
    }

    /** The row's identity: its key values, or all its values for a keyless table. */
    public String identity(Map<String, Object> row) {
        List<String> cols = hasKey() ? key : columns;
        StringBuilder b = new StringBuilder();
        for (String c : cols) b.append(norm(row, c)).append('\u0001');
        return b.toString();
    }

    /** Rows by identity (a list, as a keyless table can hold duplicates), insertion-ordered. */
    public Map<String, List<Map<String, Object>>> byIdentity() {
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) out.computeIfAbsent(identity(r), k -> new ArrayList<>()).add(r);
        return out;
    }

    /** {@code wanted} resolved against {@link #columns()} ignoring case (H2/Oracle upper-case unquoted names). */
    public static List<String> resolve(String table, List<String> columns, List<String> wanted) {
        List<String> out = new ArrayList<>();
        for (String w : wanted) {
            String found = null;
            for (String c : columns) {
                if (c.equals(w)) { found = c; break; }
                if (found == null && c.toLowerCase(Locale.ROOT).equals(w.toLowerCase(Locale.ROOT))) found = c;
            }
            if (found == null) throw new DbException("Key column " + w + " is not a column of " + table + " " + columns);
            out.add(found);
        }
        return out;
    }

    static String norm(Map<String, Object> row, String col) {
        if (!row.containsKey(col)) return ABSENT;
        return norm(row.get(col));
    }

    /** A comparable form of a value: numbers by value (1 == 1.0), bytes as base64, the rest as text. */
    static String norm(Object o) {
        if (o == null || o == DbValues.NULL) return NULL;
        if (o instanceof Number) {
            try {
                BigDecimal d = new BigDecimal(o.toString()).stripTrailingZeros();
                return "n:" + (d.signum() == 0 ? "0" : d.toPlainString());
            } catch (NumberFormatException e) {
                return "n:" + o;
            }
        }
        if (o instanceof byte[]) return "b:" + Base64.getEncoder().encodeToString((byte[]) o);
        return "s:" + DbValues.asString(o);
    }
}
