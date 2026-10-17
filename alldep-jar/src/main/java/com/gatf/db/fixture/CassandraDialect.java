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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.gatf.db.CassandraDbProvider;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;

/**
 * Δ213: fixtures over Cassandra / ScyllaDB, through {@code CassandraDbProvider} (prepared statements, values bound
 * and coerced to the column types). Table and column names must be plain identifiers ({@code table} with the data
 * source's {@code keyspace} option, or {@code keyspace.table}).
 * <ul>
 * <li>seed: one prepared {@code INSERT} per row (an existing primary key is overwritten, as CQL upserts);</li>
 * <li>clean: {@code DELETE ... WHERE <primary key> = ?} per row, or {@code TRUNCATE} to empty a table;</li>
 * <li>key: the partition key then the clustering columns, read from {@code system_schema.columns}.</li>
 * </ul>
 * A {@code .sql} fixture runs its CQL statements one by one. Writes go through {@code execute}; the Δ201
 * {@code allowWrites: true} gate applies as for every store.
 */
final class CassandraDialect implements StoreDialect {

    private static final Pattern TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");
    private static final Pattern COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    static String table(String name) {
        if (name == null || !TABLE.matcher(name).matches()) {
            throw new DbException("Fixture table name '" + name + "' is not a plain CQL identifier (table or keyspace.table)");
        }
        return name;
    }

    static String column(String name) {
        if (name == null || !COLUMN.matcher(name).matches()) {
            throw new DbException("Fixture column name '" + name + "' is not a plain CQL identifier");
        }
        return name;
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        table(table);
        DbResult r = p.query(DbQuery.of("SELECT * FROM " + table).readOnly(true).strict(false).maxRows(MAX_SNAPSHOT_ROWS + 1).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Table " + table + " has more than " + MAX_SNAPSHOT_ROWS + " rows; snapshot test tables only");
        }
        List<String> k = key == null || key.isEmpty() ? primaryKey(p, table) : key;
        return new TableSnapshot(table, r.columns(), TableSnapshot.resolve(table, r.columns(), k), r.rows()).checkUniqueKey();
    }

    /** Partition key columns, then clustering columns, each in schema order. */
    static List<String> primaryKey(DbProvider p, String table) {
        int dot = table.indexOf('.');
        String ks = dot > 0 ? table.substring(0, dot) : p instanceof CassandraDbProvider ? ((CassandraDbProvider) p).keyspace() : null;
        if (ks == null || ks.trim().isEmpty()) {
            throw new DbException("Cassandra fixture table " + table + ": write keyspace.table, or set the keyspace option on the data source");
        }
        String t = dot > 0 ? table.substring(dot + 1) : table;
        DbResult r = p.query(DbQuery.of("SELECT column_name, kind, position FROM system_schema.columns WHERE keyspace_name = ? AND table_name = ?")
                .bind(ks.trim().toLowerCase(Locale.ROOT), t.toLowerCase(Locale.ROOT)).readOnly(true).build());
        List<Map<String, Object>> parts = new ArrayList<>();
        List<Map<String, Object>> clustering = new ArrayList<>();
        for (Map<String, Object> row : r.rows()) {
            String kind = DbValues.asString(row.get("kind"));
            if ("partition_key".equals(kind)) parts.add(row);
            else if ("clustering".equals(kind)) clustering.add(row);
        }
        if (parts.isEmpty()) throw new DbException("Cassandra table " + ks + "." + t + " was not found in system_schema.columns");
        Comparator<Map<String, Object>> byPos = Comparator.comparingInt(m -> Integer.parseInt(DbValues.asString(m.get("position"))));
        parts.sort(byPos);
        clustering.sort(byPos);
        List<String> out = new ArrayList<>();
        for (Map<String, Object> m : parts) out.add(DbValues.asString(m.get("column_name")));
        for (Map<String, Object> m : clustering) out.add(DbValues.asString(m.get("column_name")));
        return out;
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        table(table);
        if (row.isEmpty()) throw new DbException("Fixture row for " + table + " has no columns");
        StringBuilder cols = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (cols.length() > 0) { cols.append(", "); marks.append(", "); }
            cols.append(column(e.getKey()));
            marks.append('?');
            values.add(e.getValue() == null ? DbValues.NULL : e.getValue());
        }
        p.execute(DbQuery.of("INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")").bind(values).build());
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        table(table);
        List<Object> values = new ArrayList<>();
        p.execute(DbQuery.of("DELETE FROM " + table + " WHERE " + where(table, key, row, values)).bind(values).build());
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        table(table);
        StringBuilder set = new StringBuilder();
        List<Object> values = new ArrayList<>();
        for (String c : columns) {
            if (key.contains(c)) continue;
            if (set.length() > 0) set.append(", ");
            set.append(column(c)).append(" = ?");
            Object v = row.get(c);
            values.add(v == null ? DbValues.NULL : v);
        }
        if (set.length() == 0) return;
        String where = where(table, key, row, values);
        p.execute(DbQuery.of("UPDATE " + table + " SET " + set + " WHERE " + where).bind(values).build());
    }

    private static String where(String table, List<String> key, Map<String, Object> row, List<Object> values) {
        if (key.isEmpty()) throw new DbException("No key columns to identify the row");
        StringBuilder w = new StringBuilder();
        for (String k : key) {
            Object v = row.get(k);
            if (v == null || v == DbValues.NULL) throw new DbException("Primary key column " + k + " of " + table + " is null in a fixture row");
            if (w.length() > 0) w.append(" AND ");
            w.append(column(k)).append(" = ?");
            values.add(v);
        }
        return w.toString();
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        p.execute(DbQuery.of("TRUNCATE " + table(table)).build());
    }

    @Override
    public void statement(DbProvider p, String sql) {
        p.execute(DbQuery.of(sql).strict(false).build());
    }
}
