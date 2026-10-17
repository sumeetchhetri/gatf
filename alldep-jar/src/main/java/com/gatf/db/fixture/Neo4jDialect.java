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

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;
import com.gatf.db.Neo4jDbProvider;

/**
 * Δ213: fixtures over Neo4j. A "table" is a node label and a "row" a node's properties. Reads are ordinary read-only
 * Cypher queries; writes go through {@code Neo4jDbProvider#fixtureWrite}, the fixture-only write path that needs
 * {@code allowWrites=true} on the data source and passes {@code CypherGuard#fixtureWriteReason}. Labels and property
 * names must be plain identifiers (written back-quoted); every value is a {@code $parameter}.
 * <ul>
 * <li>seed: {@code UNWIND $rows AS r CREATE (n:`Label`) SET n = r};</li>
 * <li>clean: {@code MATCH (n:`Label`) WHERE n.`key` = $k0 DETACH DELETE n}; an update is
 *     {@code MERGE (n:`Label` {`key`: $k0}) SET n = $props};</li>
 * <li>key: name one in the step ({@code Person(id)}); without one, nodes are compared by all their properties and a
 *     restore deletes every node of the label and creates the recorded ones again, which is refused when a node of the
 *     label has a relationship or a second label (both would be lost).</li>
 * </ul>
 * Relationships are not tracked: a fixture seeds nodes, and DETACH DELETE removes a node's relationships with it. A
 * pre-existing node that the test deletes is re-created from its properties and this label only.
 */
final class Neo4jDialect implements StoreDialect {

    /** Names are case-sensitive in this store. */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    /** Nodes per CREATE request. */
    static final int CHUNK = 500;

    static String name(String n, String what) {
        if (n == null || !NAME.matcher(n).matches()) throw new DbException("Fixture " + what + " '" + n + "' is not a plain Neo4j name");
        return n;
    }

    private static Neo4jDbProvider neo(DbProvider p) {
        if (p instanceof Neo4jDbProvider) return (Neo4jDbProvider) p;
        throw new DbException("Neo4j fixtures need the built-in neo4j provider");
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        name(table, "label");
        List<String> k = key == null ? List.of() : key;
        for (String c : k) name(c, "property");
        DbResult r = p.query(DbQuery.of("MATCH (n:`" + table + "`) RETURN properties(n) AS n LIMIT " + (MAX_SNAPSHOT_ROWS + 1))
                .readOnly(true).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Label " + table + " has more than " + MAX_SNAPSHOT_ROWS + " nodes; snapshot test labels only");
        }
        List<String> cols = new ArrayList<>(k);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> hit : r.rows()) {
            Map<String, Object> row = new LinkedHashMap<>();
            Object props = hit.get("n");
            if (props instanceof Map) for (Map.Entry<?, ?> e : ((Map<?, ?>) props).entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
            for (String c : row.keySet()) if (!cols.contains(c)) cols.add(c);
            rows.add(row);
        }
        return new TableSnapshot(table, cols, k, rows).checkUniqueKey();
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        name(table, "label");
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<Object> batch = new ArrayList<>();
            for (Map<String, Object> row : rows.subList(from, Math.min(rows.size(), from + CHUNK))) {
                Map<String, Object> props = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : row.entrySet()) props.put(name(e.getKey(), "property"), e.getValue() == DbValues.NULL ? null : e.getValue());
                batch.add(props);
            }
            neo(p).fixtureWrite("UNWIND $rows AS r CREATE (n:`" + table + "`) SET n = r", Map.of("rows", batch));
        }
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        name(table, "label");
        if (key.isEmpty()) throw new DbException("No key properties to identify the node");
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder w = new StringBuilder();
        for (String k : key) {
            if (w.length() > 0) w.append(" AND ");
            Object v = row.get(k);
            if (v == null || v == DbValues.NULL) {
                w.append("n.`").append(name(k, "property")).append("` IS NULL");
            } else {
                String b = "k" + params.size();
                w.append("n.`").append(name(k, "property")).append("` = $").append(b);
                params.put(b, v);
            }
        }
        neo(p).fixtureWrite("MATCH (n:`" + table + "`) WHERE " + w + " DETACH DELETE n", params);
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        name(table, "label");
        if (key.isEmpty()) throw new DbException("No key properties to identify the node");
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder m = new StringBuilder();
        for (String k : key) {
            Object v = row.get(k);
            if (v == null || v == DbValues.NULL) throw new DbException("Key property " + k + " of label " + table + " is null");
            if (m.length() > 0) m.append(", ");
            String b = "k" + params.size();
            m.append('`').append(name(k, "property")).append("`: $").append(b);
            params.put(b, v);
        }
        Map<String, Object> props = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) props.put(name(e.getKey(), "property"), e.getValue());
        params.put("props", props);
        neo(p).fixtureWrite("MERGE (n:`" + table + "` {" + m + "}) SET n = $props", params);
    }

    /**
     * Refused when a node of the label has a relationship or another label: deleting and re-creating it from its
     * properties would lose them (a keyless restore). Name a key instead, so a restore touches only changed nodes.
     */
    @Override
    public void deleteAll(DbProvider p, String table) {
        name(table, "label");
        long linked = count(p, "MATCH (n:`" + table + "`)-[r]-() RETURN count(r) AS c");
        long multi = count(p, "MATCH (n:`" + table + "`) WHERE size(labels(n)) > 1 RETURN count(n) AS c");
        if (linked > 0 || multi > 0) {
            throw new DbException("Restoring label " + table + " without a key would delete and re-create every " + table
                    + " node, losing " + (linked > 0 ? linked + " relationship(s)" : "")
                    + (linked > 0 && multi > 0 ? " and " : "") + (multi > 0 ? "the other labels of " + multi + " node(s)" : "")
                    + "; name a key property in the step, e.g. " + table + "(id)");
        }
        neo(p).fixtureWrite("MATCH (n:`" + table + "`) DETACH DELETE n", Map.of());
    }

    private static long count(DbProvider p, String cypher) {
        DbResult r = p.query(DbQuery.of(cypher).readOnly(true).build());
        Object c = r.rows().isEmpty() ? null : r.rows().get(0).get("c");
        return c == null ? 0 : Long.parseLong(DbValues.asString(c));
    }

    @Override
    public void statement(DbProvider p, String sql) {
        throw new DbException("SQL fixture files need a jdbc, cassandra or clickhouse data source; use a .json or .csv fixture for Neo4j");
    }
}
