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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.JdbcDbProvider;

/**
 * Δ201: fixtures over JDBC. Table and column names must be plain identifiers ({@code [A-Za-z_][A-Za-z0-9_$]*},
 * optionally {@code schema.} qualified): they are the only text written into a statement, and anything else is
 * refused. Every value is a bound {@code ?}; a JSON object or array value is bound as its JSON text.
 */
final class JdbcDialect implements StoreDialect {

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*(\\.[A-Za-z_][A-Za-z0-9_$]*){0,2}");
    private static final ObjectMapper JSON = new ObjectMapper();

    static String ident(String name, String what) {
        if (name == null || !IDENT.matcher(name).matches()) {
            throw new DbException("Fixture " + what + " name '" + name + "' is not a plain SQL identifier");
        }
        return name;
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        ident(table, "table");
        DbResult r = p.query(DbQuery.of("SELECT * FROM " + table).readOnly(true).strict(false)
                .maxRows(MAX_SNAPSHOT_ROWS + 1).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Table " + table + " has more than " + MAX_SNAPSHOT_ROWS + " rows; snapshot test tables only");
        }
        List<String> k = key == null ? new ArrayList<>() : key;
        java.util.Set<String> generated = new java.util.LinkedHashSet<>();
        if (p instanceof JdbcDbProvider) {
            if (k.isEmpty()) k = ((JdbcDbProvider) p).primaryKey(table);
            generated = ((JdbcDbProvider) p).generatedColumns(table);
        }
        return new TableSnapshot(table, r.columns(), TableSnapshot.resolve(table, r.columns(), k), r.rows(), generated).checkUniqueKey();
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        ident(table, "table");
        if (row.isEmpty()) throw new DbException("Fixture row for " + table + " has no columns");
        StringBuilder cols = new StringBuilder();
        StringBuilder marks = new StringBuilder();
        List<Object> values = new ArrayList<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (cols.length() > 0) { cols.append(", "); marks.append(", "); }
            cols.append(ident(e.getKey(), "column"));
            marks.append('?');
            values.add(value(e.getValue()));
        }
        p.execute(DbQuery.of("INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")").bind(values).build());
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        ident(table, "table");
        List<Object> values = new ArrayList<>();
        String where = where(key, row, values);
        p.execute(DbQuery.of("DELETE FROM " + table + " WHERE " + where).bind(values).build());
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        ident(table, "table");
        StringBuilder set = new StringBuilder();
        List<Object> values = new ArrayList<>();
        for (String c : columns) {
            if (set.length() > 0) set.append(", ");
            set.append(ident(c, "column")).append(" = ?");
            values.add(value(row.get(c)));
        }
        if (set.length() == 0) return;
        String where = where(key, row, values);
        p.execute(DbQuery.of("UPDATE " + table + " SET " + set + " WHERE " + where).bind(values).build());
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        ident(table, "table");
        p.execute(DbQuery.of("DELETE FROM " + table).strict(false).build());
    }

    @Override
    public void statement(DbProvider p, String sql) {
        p.execute(DbQuery.of(sql).strict(false).build());
    }

    private static String where(List<String> key, Map<String, Object> row, List<Object> values) {
        if (key.isEmpty()) throw new DbException("No key columns to identify the row");
        StringBuilder w = new StringBuilder();
        for (String k : key) {
            if (w.length() > 0) w.append(" AND ");
            Object v = row.get(k);
            if (v == null) {
                w.append(ident(k, "column")).append(" IS NULL");
            } else {
                w.append(ident(k, "column")).append(" = ?");
                values.add(value(v));
            }
        }
        return w.toString();
    }

    static Object value(Object v) {
        if (v instanceof Map || v instanceof List) {
            try {
                return JSON.writeValueAsString(v);
            } catch (Exception e) {
                throw new DbException("Fixture value can't be written as JSON: " + e.getMessage());
            }
        }
        return v;
    }
}
