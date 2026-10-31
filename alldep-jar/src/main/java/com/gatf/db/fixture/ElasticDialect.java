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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;
import com.gatf.db.ElasticDbProvider;

/**
 * Δ213: fixtures over Elasticsearch and OpenSearch, through {@code ElasticDbProvider}. A "table" is one explicit index
 * (no wildcard, list or {@code _all}) and a "row" a document, identified by {@code _id}.
 * <ul>
 * <li>seed: {@code _bulk} {@code index} actions with {@code ?refresh=true}; a row's {@code _id} becomes the document
 *     id (without one the store picks it);</li>
 * <li>clean: {@code _bulk} {@code delete} by id ({@code _delete_by_query} with {@code match_all} only to empty an
 *     index the fixture tracks, which a restore never needs as every document has an id);</li>
 * <li>snapshot / diff: the index is refreshed first, so documents the application wrote are visible (skipped when
 *     the user may not refresh, HTTP 403); a missing index is an empty snapshot.</li>
 * <li>Δ219: teardown deletes an index the seed created (missing before the seed, present after it); an index that
 *     existed before the seed is never deleted.</li>
 * </ul>
 * Field values are {@code ":vN"} binds ({@code JsonBinds}), so a value can never add a field, an action or a line.
 * Writes need {@code allowWrites=true} on the data source.
 */
final class ElasticDialect implements StoreDialect {

    /** Names are case-sensitive in this store. */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    static final String ID = "_id";
    private static final Pattern INDEX = Pattern.compile("[a-z0-9][a-z0-9_.+\\-]*");
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Documents per {@code _bulk} request. */
    static final int CHUNK = 500;

    static String index(String name) {
        if (name == null || !INDEX.matcher(name).matches() || name.contains("..") || name.length() > 255) {
            throw new DbException("Fixture index name '" + name + "' is not one plain lower-case index name");
        }
        return name;
    }

    private static boolean missingIndex(DbException e) {
        String m = String.valueOf(e.getMessage());
        return m.contains("HTTP 404") && (m.contains("index_not_found_exception") || m.contains("no such index"));
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        index(table);
        if (key != null && !key.isEmpty() && !key.equals(List.of(ID))) {
            throw new DbException("Index " + table + ": documents are identified by _id; leave the key out of the table spec");
        }
        List<String> cols = new ArrayList<>(List.of(ID));
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean missing = false;
        try {
            if (p instanceof ElasticDbProvider) {
                try {
                    ((ElasticDbProvider) p).refresh(table);
                } catch (DbException e) {
                    // a read-only user may lack the refresh privilege (HTTP 403): read without it, as the index's
                    // own refresh interval (1 s by default) still makes recent writes visible
                    if (!String.valueOf(e.getMessage()).contains("HTTP 403")) throw e;
                }
            }
            DbResult count = p.query(DbQuery.of("count").target(table).readOnly(true).build());
            Object n = count.rows().isEmpty() ? null : count.rows().get(0).get("count");
            if (n != null && Long.parseLong(DbValues.asString(n)) > MAX_SNAPSHOT_ROWS) {
                throw new DbException("Index " + table + " has more than " + MAX_SNAPSHOT_ROWS + " documents; snapshot test indices only");
            }
            DbResult r = p.query(DbQuery.of("{\"query\": {\"match_all\": {}}, \"size\": " + MAX_SNAPSHOT_ROWS + ", \"sort\": [\"_doc\"]}")
                    .target(table).readOnly(true).build());
            for (Map<String, Object> hit : r.rows()) {
                Map<String, Object> row = new LinkedHashMap<>(hit);
                row.remove("_index");
                row.remove("_score");
                for (String c : row.keySet()) if (!cols.contains(c)) cols.add(c);
                rows.add(row);
            }
        } catch (DbException e) {
            if (!missingIndex(e)) throw e;
            missing = true;
        }
        TableSnapshot snap = new TableSnapshot(table, cols, List.of(ID), rows).checkUniqueKey();
        return missing ? snap.withMeta(TableSnapshot.MISSING, true) : snap;   // Δ219: so a teardown can drop what the seed created
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        index(table);
        for (int from = 0; from < rows.size(); from += CHUNK) {
            StringBuilder body = new StringBuilder("POST /" + table + "/_bulk?refresh=true\n");
            Map<String, Object> binds = new LinkedHashMap<>();
            int b = 0;
            for (Map<String, Object> row : rows.subList(from, Math.min(rows.size(), from + CHUNK))) {
                ObjectNode action = JSON.createObjectNode();
                ObjectNode meta = action.putObject("index");
                ObjectNode doc = JSON.createObjectNode();
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    String name = "v" + (b++);
                    if (e.getKey().equals(ID)) {
                        if (e.getValue() == null) throw new DbException("Fixture _id for index " + table + " is null");
                        meta.put(ID, ":" + name);
                        binds.put(name, DbValues.asString(e.getValue()));
                    } else {
                        doc.put(e.getKey(), ":" + name);
                        binds.put(name, e.getValue());
                    }
                }
                body.append(action).append('\n').append(doc).append('\n');
            }
            p.execute(DbQuery.of(body.toString()).named(binds).build());
        }
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        index(table);
        Object id = row.get(ID);
        if (id == null) throw new DbException("A document of index " + table + " has no _id to delete it by");
        ObjectNode action = JSON.createObjectNode();
        action.putObject("delete").put(ID, ":id");
        p.execute(DbQuery.of("POST /" + table + "/_bulk?refresh=true\n" + action + "\n").named(Map.of("id", DbValues.asString(id))).build());
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        insert(p, table, row);   // an index action with the same _id replaces the whole document
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        p.execute(DbQuery.of("POST /" + index(table) + "/_delete_by_query?refresh=true {\"query\": {\"match_all\": {}}}").build());
    }

    /**
     * Δ219: {@code DELETE /<index>}, for an index that did not exist before the seed and does now. A 404 (someone
     * dropped it already) is fine.
     */
    @Override
    public boolean dropCreated(DbProvider p, TableSnapshot before) {
        String table = index(before.table());
        try {
            p.execute(DbQuery.of("DELETE /" + table).build());
            return true;
        } catch (DbException e) {
            if (missingIndex(e)) return false;
            throw e;
        }
    }

    @Override
    public void statement(DbProvider p, String sql) {
        throw new DbException("SQL fixture files need a jdbc, cassandra or clickhouse data source; use a .json or .csv fixture for Elasticsearch/OpenSearch");
    }
}
