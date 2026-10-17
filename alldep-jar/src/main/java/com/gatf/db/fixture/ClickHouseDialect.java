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

import com.gatf.db.ClickHouseDbProvider;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;

/**
 * Δ213: fixtures over ClickHouse (HTTP), through {@code ClickHouseDbProvider}. Table and column names must be plain
 * identifiers ({@code table} or {@code database.table}); values are never spliced:
 * <ul>
 * <li>seed: {@code INSERT INTO <table> FORMAT JSONEachRow}, the rows as JSON lines in the request body;</li>
 * <li>clean: {@code ALTER TABLE <table> DELETE WHERE <key> = ?} with {@code mutations_sync=2} (the call returns when
 *     the mutation is done), or {@code TRUNCATE TABLE} to empty a keyless table; an update is a delete plus an
 *     insert of the whole row;</li>
 * <li>key: only the one named in the step ({@code events(id)}), which must be unique. A ClickHouse primary key need
 *     not be unique, so it is never assumed: without a named key rows are compared whole (a change shows as one row
 *     deleted and one inserted) and a restore empties the table and writes the recorded rows back.</li>
 * </ul>
 * Writes need {@code allowWrites=true} on the data source.
 */
final class ClickHouseDialect implements StoreDialect {

    /** Names are case-sensitive in this store. */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    private static final Pattern TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");
    private static final Pattern COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    /** Rows per insert request. */
    static final int CHUNK = 5000;

    static String table(String name) {
        if (name == null || !TABLE.matcher(name).matches()) {
            throw new DbException("Fixture table name '" + name + "' is not a plain ClickHouse identifier");
        }
        return name;
    }

    static String column(String name) {
        if (name == null || !COLUMN.matcher(name).matches()) {
            throw new DbException("Fixture column name '" + name + "' is not a plain ClickHouse identifier");
        }
        return name;
    }

    private static ClickHouseDbProvider ch(DbProvider p) {
        if (p instanceof ClickHouseDbProvider) return (ClickHouseDbProvider) p;
        throw new DbException("ClickHouse fixtures need the built-in clickhouse provider");
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        table(table);
        DbResult r = p.query(DbQuery.of("SELECT * FROM " + table).readOnly(true).strict(false).maxRows(MAX_SNAPSHOT_ROWS + 1).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Table " + table + " has more than " + MAX_SNAPSHOT_ROWS + " rows; snapshot test tables only");
        }
        List<String> k = key == null || key.isEmpty() ? List.of() : TableSnapshot.resolve(table, r.columns(), key);
        for (String c : k) column(c);
        return new TableSnapshot(table, r.columns(), k, r.rows()).checkUniqueKey();
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        table(table);
        for (Map<String, Object> row : rows) {
            if (row.isEmpty()) throw new DbException("Fixture row for " + table + " has no columns");
            for (String c : row.keySet()) column(c);
        }
        for (int from = 0; from < rows.size(); from += CHUNK) {
            ch(p).insertJsonEachRow(table, rows.subList(from, Math.min(rows.size(), from + CHUNK)));
        }
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        table(table);
        if (key.isEmpty()) throw new DbException("No key columns to identify the row");
        StringBuilder w = new StringBuilder();
        List<Object> values = new ArrayList<>();
        for (String k : key) {
            if (w.length() > 0) w.append(" AND ");
            Object v = row.get(k);
            if (v == null || v == DbValues.NULL) {
                w.append(column(k)).append(" IS NULL");
            } else {
                w.append(column(k)).append(" = ?");
                values.add(v);
            }
        }
        ch(p).execute(DbQuery.of("ALTER TABLE " + table + " DELETE WHERE " + w).bind(values).strict(false).build(),
                Map.of("mutations_sync", "2"));
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        delete(p, table, key, row);
        insert(p, table, row);
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        p.execute(DbQuery.of("TRUNCATE TABLE " + table(table)).strict(false).build());
    }

    @Override
    public void statement(DbProvider p, String sql) {
        p.execute(DbQuery.of(sql).strict(false).build());
    }
}
