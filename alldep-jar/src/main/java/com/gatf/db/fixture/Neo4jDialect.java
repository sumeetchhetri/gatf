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
 * A pre-existing node that the test deletes is re-created from its properties and this label only.
 *
 * <p>Δ219: relationships. For every tracked label with a key, the derived table {@code <Label>:rels} holds the
 * relationships from its nodes to nodes of a tracked label with a key: one row per relationship, identified by
 * {@code _type}, {@code _start} (the start node's key properties), {@code _endLabel} and {@code _end} (the end
 * node's), with the relationship's properties as the other columns. A start node with two tracked labels counts
 * under the first. A diff reports inserted, updated and deleted relationships; a restore treats them as whole rows: it
 * re-creates a missing relationship ({@code MATCH} both ends by key, {@code CREATE}) and deletes an extra one
 * (matched by its ends, type and properties, one at a time, so parallel relationships are told apart); a changed one
 * is both. Relationships to or from a label without a key are not tracked, and the keyless-restore refusal above
 * stays.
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

    /** Δ219: the suffix of a derived relationships table. */
    static final String RELS = ":rels";
    static final String R_TYPE = "_type";
    static final String R_START = "_start";
    static final String R_END_LABEL = "_endLabel";
    static final String R_END = "_end";
    static final List<String> R_KEY = List.of(R_TYPE, R_START, R_END_LABEL, R_END);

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
        if (table != null && table.endsWith(RELS)) {
            throw new DbException(table + " is tracked with its label: snapshot " + table.substring(0, table.length() - RELS.length())
                    + "(key) and its relationships come with it");
        }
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

    // ---------------------------------------------------------------- Δ219 relationships

    @Override
    public List<TableSnapshot> derived(DbProvider p, List<TableSnapshot> tracked) {
        Map<String, List<String>> ends = new LinkedHashMap<>();
        for (TableSnapshot t : tracked) {
            if (t.hasKey() && !t.table().endsWith(RELS)) ends.put(name(t.table(), "label"), t.key());
        }
        List<TableSnapshot> out = new ArrayList<>();
        for (String label : ends.keySet()) out.add(rels(p, label, ends));
        return out;
    }

    @Override
    public TableSnapshot again(DbProvider p, TableSnapshot earlier) {
        Object of = earlier.meta(TableSnapshot.DERIVED_FROM);
        if (of == null) return snapshot(p, earlier.table(), earlier.key());
        @SuppressWarnings("unchecked")
        Map<String, List<String>> ends = (Map<String, List<String>>) earlier.meta(TableSnapshot.ENDS);
        return rels(p, String.valueOf(of), ends);
    }

    /** The relationships from {@code label}'s nodes to nodes of the labels in {@code ends}, by their keys. */
    TableSnapshot rels(DbProvider p, String label, Map<String, List<String>> ends) {
        name(label, "label");
        List<String> startKey = ends.get(label);
        StringBuilder where = new StringBuilder("(");
        for (String l : ends.keySet()) where.append(where.length() == 1 ? "" : " OR ").append("b:`").append(name(l, "label")).append('`');
        where.append(')');
        for (String l : ends.keySet()) {   // a start node with two tracked labels belongs to the first one only
            if (l.equals(label)) break;
            where.append(" AND NOT a:`").append(l).append('`');
        }
        DbResult r = p.query(DbQuery.of("MATCH (a:`" + label + "`)-[r]->(b) WHERE " + where
                + " RETURN properties(a) AS a, type(r) AS t, properties(r) AS p, labels(b) AS bl, properties(b) AS b LIMIT "
                + (MAX_SNAPSHOT_ROWS + 1)).readOnly(true).build());
        if (r.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Label " + label + " has more than " + MAX_SNAPSHOT_ROWS + " tracked relationships; snapshot test labels only");
        }
        List<String> cols = new ArrayList<>(R_KEY);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> hit : r.rows()) {
            String endLabel = null;
            Object bl = hit.get("bl");
            for (String l : ends.keySet()) {
                if (bl instanceof List && ((List<?>) bl).contains(l)) { endLabel = l; break; }
            }
            if (endLabel == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(R_TYPE, hit.get("t"));
            row.put(R_START, keyOf(hit.get("a"), startKey));
            row.put(R_END_LABEL, endLabel);
            row.put(R_END, keyOf(hit.get("b"), ends.get(endLabel)));
            if (hit.get("p") instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) hit.get("p")).entrySet()) {
                    String c = String.valueOf(e.getKey());
                    if (R_KEY.contains(c)) throw new DbException("A " + hit.get("t") + " relationship has a property named " + c + ", which GATF uses itself");
                    row.put(c, e.getValue());
                    if (!cols.contains(c)) cols.add(c);
                }
            }
            rows.add(row);
        }
        rows.sort(java.util.Comparator.comparing(Neo4jDialect::sortKey));   // a stable order, so equal sets diff as equal
        return new TableSnapshot(label + RELS, cols, R_KEY, rows)
                .withMeta(TableSnapshot.DERIVED_FROM, label).withMeta(TableSnapshot.ENDS, ends);
    }

    private static String sortKey(Map<String, Object> row) {
        StringBuilder b = new StringBuilder();
        for (String c : R_KEY) b.append(TableSnapshot.norm(row, c)).append('\u0001');
        for (Map.Entry<String, Object> e : new java.util.TreeMap<>(row).entrySet()) {
            if (!R_KEY.contains(e.getKey())) b.append(e.getKey()).append('=').append(TableSnapshot.norm(e.getValue())).append('\u0001');
        }
        return b.toString();
    }

    private static Map<String, Object> keyOf(Object props, List<String> key) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : key) out.put(k, props instanceof Map ? ((Map<?, ?>) props).get(k) : null);
        return out;
    }

    private static String label(String relsTable) {
        return name(relsTable.substring(0, relsTable.length() - RELS.length()), "label");
    }

    /** {@code MATCH (a:`L`)-[r:`T`]->(b:`E`) WHERE <a's key> AND <b's key>}, binding into {@code params}. */
    private static String matchRel(String relsTable, Map<String, Object> row, Map<String, Object> params) {
        Object type = row.get(R_TYPE);
        Object endLabel = row.get(R_END_LABEL);
        if (!(row.get(R_START) instanceof Map) || !(row.get(R_END) instanceof Map) || type == null || endLabel == null) {
            throw new DbException("A row of " + relsTable + " needs " + R_KEY);
        }
        StringBuilder w = new StringBuilder();
        where(w, "a", (Map<?, ?>) row.get(R_START), params);
        where(w, "b", (Map<?, ?>) row.get(R_END), params);
        return "MATCH (a:`" + label(relsTable) + "`)-[r:`" + name(String.valueOf(type), "relationship type") + "`]->(b:`"
                + name(String.valueOf(endLabel), "label") + "`)" + (w.length() == 0 ? "" : " WHERE " + w);
    }

    private static void where(StringBuilder w, String var, Map<?, ?> key, Map<String, Object> params) {
        for (Map.Entry<?, ?> e : key.entrySet()) {
            if (w.length() > 0) w.append(" AND ");
            String prop = name(String.valueOf(e.getKey()), "property");
            Object v = e.getValue();
            if (v == null || v == DbValues.NULL) {
                w.append(var).append(".`").append(prop).append("` IS NULL");
            } else {
                String b = "k" + params.size();
                w.append(var).append(".`").append(prop).append("` = $").append(b);
                params.put(b, v);
            }
        }
    }

    /** The relationship's own properties: the row without the identity columns and without nulls. */
    private static Map<String, Object> relProps(Map<String, Object> row) {
        Map<String, Object> props = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (R_KEY.contains(e.getKey()) || e.getValue() == null || e.getValue() == DbValues.NULL) continue;
            props.put(name(e.getKey(), "property"), e.getValue());
        }
        return props;
    }

    private static void createRel(DbProvider p, String table, Map<String, Object> row) {
        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder a = new StringBuilder();
        StringBuilder b = new StringBuilder();
        if (!(row.get(R_START) instanceof Map) || !(row.get(R_END) instanceof Map) || row.get(R_TYPE) == null || row.get(R_END_LABEL) == null) {
            throw new DbException("A row of " + table + " needs " + R_KEY);
        }
        where(a, "a", (Map<?, ?>) row.get(R_START), params);
        where(b, "b", (Map<?, ?>) row.get(R_END), params);
        params.put("props", relProps(row));
        neo(p).fixtureWrite("MATCH (a:`" + label(table) + "`)" + (a.length() == 0 ? "" : " WHERE " + a)
                + " MATCH (b:`" + name(String.valueOf(row.get(R_END_LABEL)), "label") + "`)" + (b.length() == 0 ? "" : " WHERE " + b)
                + " CREATE (a)-[r:`" + name(String.valueOf(row.get(R_TYPE)), "relationship type") + "`]->(b) SET r = $props", params);
    }

    // ---------------------------------------------------------------- nodes

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        if (table.endsWith(RELS)) {   // Δ219
            for (Map<String, Object> row : rows) createRel(p, table, row);
            return;
        }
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
        if (table.endsWith(RELS)) {   // Δ219: one relationship, told apart from parallel ones by its properties
            Map<String, Object> params = new LinkedHashMap<>();
            String match = matchRel(table, row, params);
            params.put("props", relProps(row));
            neo(p).fixtureWrite(match + (match.contains(" WHERE ") ? " AND" : " WHERE") + " properties(r) = $props WITH r LIMIT 1 DELETE r", params);
            return;
        }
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
        if (table.endsWith(RELS)) {   // Δ219
            Map<String, Object> params = new LinkedHashMap<>();
            String match = matchRel(table, row, params);
            params.put("props", relProps(row));
            neo(p).fixtureWrite(match + " WITH r LIMIT 1 SET r = $props", params);
            return;
        }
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
        if (table.endsWith(RELS)) throw new DbException(table + " is restored relationship by relationship, never emptied");   // Δ219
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
