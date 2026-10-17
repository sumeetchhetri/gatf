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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ200: Neo4j, read-only Cypher over the HTTP transactional endpoint ({@code POST /db/<database>/tx/commit},
 * Neo4j 4.x and 5.x); no Bolt driver.
 *
 * <p>Config: the URL is the HTTP endpoint ({@code http://localhost:7474}); option {@code database} (default
 * {@code neo4j}); basic auth from user/password.
 *
 * <p>Queries: one Cypher statement. Parameters are Cypher's own {@code $name}, bound from the named values (a
 * {@code :name} is a label in Cypher, so it is never a bind here; positional values are refused). Each column of
 * the {@code RETURN} is a column of the result; nodes and relationships come back as their property maps.
 * Read-only: {@link CypherGuard} refuses write clauses, procedure calls outside a small read-only list and multiple
 * statements; requests carry {@code access-mode: READ} (Neo4j 4.4.4+: in a cluster it routes to readers; a single
 * instance does not enforce it, so use a {@code reader}-role user for a server-side guarantee). {@link #execute} is
 * refused: this provider never writes (decision E2: Cypher, read-only). The transactional endpoint is deprecated
 * from Neo4j 5.26 in favour of the Query API but still served.
 *
 * <p>Δ213 (E2 closed): the one exception is {@link #fixtureWrite}, the fixture-only write path that the Δ201 fixture
 * steps use to seed and clean nodes. It runs only on a data source with the option {@code allowWrites=true}, and only
 * statements that {@link CypherGuard#fixtureWriteReason} accepts. {@link #query} and assertions stay read-only.
 */
public class Neo4jDbProvider extends HttpDbProvider {

    private static final Pattern DATABASE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private String database;

    public Neo4jDbProvider() {
        this(null);
    }

    /** For tests: a fake transport. */
    public Neo4jDbProvider(Transport transport) {
        super(transport);
    }

    @Override
    public String kind() {
        return "neo4j";
    }

    @Override
    protected void configure(DbConfig cfg) {
        database = cfg.option("database", "neo4j");
        if (!DATABASE.matcher(database).matches()) {
            throw new DbException("Neo4j data source " + cfg.name() + ": invalid database name " + DbMask.mask(database));
        }
    }

    @Override
    public DbResult query(DbQuery q) {
        checkOpen();
        if (q.positional() != null && !q.positional().isEmpty()) {
            throw new DbException("Cypher takes named parameters ($name), not positional ones");
        }
        String text = q.text().trim();
        while (text.endsWith(";")) text = text.substring(0, text.length() - 1).trim();
        String why = CypherGuard.writeReason(text);
        if (why != null) throw new DbException("Neo4j data sources are read-only (" + why + "): " + q);
        long t0 = System.nanoTime();
        ObjectNode params = JSON.createObjectNode();
        for (String name : CypherGuard.params(text)) {
            Optional<Object> v = q.named().apply(name);
            if (v != null && v.isPresent()) {
                params.set(name, JsonBinds.value(v.get() == DbValues.NULL ? null : v.get()));
            } else if (q.strict()) {
                throw new DbException("No value bound for $" + name);
            }
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode st = body.putArray("statements").addObject();
        st.put("statement", text);
        st.set("parameters", params);
        st.putArray("resultDataContents").add("row");
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json;charset=UTF-8");
        h.put("access-mode", "READ");
        String auth = basicAuth();
        if (auth != null) h.put("Authorization", auth);
        JsonNode res = json(expectOk(send("POST", uri("/db/" + database + "/tx/commit"), h, bytes(body), timeout(q), "Cypher query"),
                "Cypher query"), "Cypher query");
        JsonNode errors = res.path("errors");
        if (errors.size() > 0) {
            JsonNode e = errors.get(0);
            throw new DbException("Cypher query on " + config.name() + " failed: " + e.path("code").asText("")
                    + ": " + DbMask.mask(e.path("message").asText("")));
        }
        JsonNode r0 = res.path("results").path(0);
        List<String> cols = new ArrayList<>();
        for (JsonNode c : r0.path("columns")) cols.add(c.asText());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode d : r0.path("data")) {
            JsonNode values = d.path("row");
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < cols.size(); i++) row.put(cols.get(i), toJava(values.get(i)));
            rows.add(row);
            if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public long execute(DbQuery q) {
        throw new DbException("Neo4j data sources are read-only (Cypher queries only); refused " + q);
    }

    /**
     * Δ213: the fixture-only write path. One Cypher statement with {@code $name} parameters from {@code params} (values,
     * never spliced), checked by {@link CypherGuard#fixtureWriteReason}, sent with {@code access-mode: WRITE}. Refused
     * unless the data source sets {@code allowWrites=true}. Returns nodes created plus nodes deleted.
     */
    public long fixtureWrite(String cypher, Map<String, Object> params) {
        String text = cypher == null ? "" : cypher.trim();
        checkWritable(DbQuery.of(text.isEmpty() ? "(empty)" : text).build());
        String why = CypherGuard.fixtureWriteReason(text);
        if (why != null) throw new DbException("Neo4j fixture write refused (" + why + ")");
        ObjectNode ps = JSON.createObjectNode();
        for (String name : CypherGuard.params(text)) {
            if (!params.containsKey(name)) throw new DbException("No value bound for $" + name);
            Object v = params.get(name);
            ps.set(name, JsonBinds.value(v == DbValues.NULL ? null : v));
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode st = body.putArray("statements").addObject();
        st.put("statement", text);
        st.set("parameters", ps);
        st.put("includeStats", true);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json;charset=UTF-8");
        h.put("access-mode", "WRITE");
        String auth = basicAuth();
        if (auth != null) h.put("Authorization", auth);
        JsonNode res = json(expectOk(send("POST", uri("/db/" + database + "/tx/commit"), h, bytes(body),
                timeout(DbQuery.of("fixture").build()), "Cypher fixture write"), "Cypher fixture write"), "Cypher fixture write");
        JsonNode errors = res.path("errors");
        if (errors.size() > 0) {
            JsonNode e = errors.get(0);
            throw new DbException("Cypher fixture write on " + config.name() + " failed: " + e.path("code").asText("")
                    + ": " + DbMask.mask(e.path("message").asText("")));
        }
        JsonNode stats = res.path("results").path(0).path("stats");
        return stats.path("nodes_created").asLong(0) + stats.path("nodes_deleted").asLong(0);
    }
}
