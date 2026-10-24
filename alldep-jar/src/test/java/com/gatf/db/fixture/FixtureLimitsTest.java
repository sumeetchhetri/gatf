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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.db.DbConfig;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.ElasticDbProvider;
import com.gatf.db.HttpDbProvider;
import com.gatf.db.MiniRedis;
import com.gatf.db.Neo4jDbProvider;
import com.gatf.db.RedisDbProvider;

/**
 * Δ219 R2: the fixture limits Δ213 left: Redis/Valkey TTLs, Neo4j relationships, search indices a seed created, and
 * case-sensitive MongoDB collection names.
 */
class FixtureLimitsTest {

    static final ObjectMapper JSON = new ObjectMapper();

    // ---------------------------------------------------------------- Redis / Valkey TTL

    @Test
    void redisTtlIsRecordedRestoredAndComparedOnlyWhenAsked() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = RedisFixturesTest.open(mini, "valkey", true);
            AtomicLong clock = new AtomicLong(1_000_000);
            mini.exec(List.of("HSET", "sess", "user", "ada"));
            mini.exec(List.of("PEXPIRE", "sess", "30000"));
            mini.exec(List.of("SET", "perm", "1"));
            DbFixtures f = new DbFixtures(p, new RedisDialect(clock::get), "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            f.seed(st, FixtureLoader.parse("kv.json", "{\"sess\": [{\"field\": \"cart\", \"value\": 2}], \"perm\": [{\"value\": 2}],"
                    + " \"visits\": [{\"value\": 1, \"ttl\": 60}]}", null), List.of());
            assertThat(mini.exec(List.of("PTTL", "sess"))).isEqualTo(30000L);   // HSET keeps a key's TTL
            assertThat(mini.exec(List.of("PTTL", "perm"))).isEqualTo(-1L);

            Map<String, TableSnapshot> snap = f.snapshot(TableSpec.parseList("sess,perm,visits"));
            assertThat(snap.get("sess").meta(TableSnapshot.EXPIRES_AT)).isEqualTo(1_030_000L);
            assertThat(snap.get("perm").meta(TableSnapshot.EXPIRES_AT)).isEqualTo(-1L);
            mini.exec(List.of("PERSIST", "sess"));
            mini.exec(List.of("EXPIRE", "perm", "10"));
            clock.addAndGet(400);
            mini.exec(List.of("PEXPIRE", "visits", "59000"));   // moved by 600 ms: within the tolerance
            assertThat(DiffExpect.parse("none").check(f.diff(snap))).isEmpty();   // TTLs are not compared by default
            List<DbDiff.TableDiff> d = new DbFixtures(p, new RedisDialect(clock::get), "kv", true, null, false).compareTtl(true).diff(snap);
            assertThat(DiffExpect.parse("updated sess 1, updated perm 1").check(d)).isEmpty();
            assertThat(DiffExpect.parse("none").check(d)).anySatisfy(m -> assertThat(m).contains("ttl: 30000 ms -> none"))
                    .anySatisfy(m -> assertThat(m).contains("ttl: none -> 10000 ms"));

            clock.addAndGet(4600);   // 5 s after the seed
            mini.exec(List.of("DEL", "sess"));   // a deleted key comes back with its TTL
            assertThat(f.restore(st, List.of())).contains("to the seeded state");
            assertThat(mini.exec(List.of("PTTL", "sess"))).isEqualTo(25000L);
            assertThat(mini.exec(List.of("PTTL", "perm"))).isEqualTo(-1L);
            assertThat(mini.exec(List.of("PTTL", "visits"))).isEqualTo(55000L);
            assertThat(DiffExpect.parse("none").check(new DbFixtures(p, new RedisDialect(clock::get), "kv", true, null, false)
                    .compareTtl(true).diff(snap))).isEmpty();

            clock.addAndGet(40_000);   // past sess's recorded expiry: Redis would have dropped it
            String down = f.teardown(st);
            assertThat(down).contains("to the pre-seed state");
            assertThat(mini.exec(List.of("EXISTS", "sess", "visits"))).isEqualTo(0L);
            assertThat(mini.exec(List.of("GET", "perm"))).isEqualTo("1".getBytes());
            for (List<String> c : mini.received) assertThat(c.get(0).toUpperCase()).isNotIn("KEYS", "SCAN", "FLUSHALL", "FLUSHDB");
        }
    }

    @Test
    void ttlChangeIsAnUpdatedRowOnlyBeyondTheTolerance() {
        TableSnapshot none = new TableSnapshot("k", List.of("type"), List.of(), List.of(Map.of("type", "string")));
        TableSnapshot a = none.withMeta(TableSnapshot.PTTL, 5000L).withMeta(TableSnapshot.EXPIRES_AT, 10_000L);
        TableSnapshot b = none.withMeta(TableSnapshot.PTTL, 4000L).withMeta(TableSnapshot.EXPIRES_AT, 10_900L);
        TableSnapshot c = none.withMeta(TableSnapshot.PTTL, 4000L).withMeta(TableSnapshot.EXPIRES_AT, 11_100L);
        TableSnapshot p = none.withMeta(TableSnapshot.PTTL, -1L).withMeta(TableSnapshot.EXPIRES_AT, -1L);
        assertThat(DbDiff.table(a, b, true).isEmpty()).isTrue();
        assertThat(DbDiff.table(a, c, true).updated).singleElement().satisfies(ch -> assertThat(ch.columns).containsExactly("ttl"));
        assertThat(DbDiff.table(a, c, false).isEmpty()).isTrue();
        assertThat(DbDiff.table(p, a, true).count("updated")).isEqualTo(1);
        assertThat(DbDiff.table(p, p, true).isEmpty()).isTrue();
        assertThat(DbDiff.table(none, a, true).isEmpty()).isTrue();   // not recorded on one side: not compared
    }

    // ---------------------------------------------------------------- search indices

    /** A tiny in-memory search store: refresh, count, search, bulk index/delete, DELETE /index. */
    static final class FakeSearch implements HttpDbProvider.Transport {
        final Map<String, Map<String, Map<String, Object>>> indices = new LinkedHashMap<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public HttpDbProvider.Response send(HttpDbProvider.Request r) {
            String path = r.uri.getRawPath();
            calls.add(r.method + " " + path);
            String[] seg = path.substring(1).split("/");
            String index = seg[0];
            Map<String, Map<String, Object>> docs = indices.get(index);
            try {
                if (seg.length == 2 && seg[1].equals("_bulk")) {
                    String[] lines = r.bodyText().split("\n");
                    for (int i = 0; i < lines.length; i++) {
                        JsonNode action = JSON.readTree(lines[i]);
                        Map<String, Map<String, Object>> idx = indices.computeIfAbsent(index, k -> new LinkedHashMap<>());
                        if (action.has("delete")) {
                            idx.remove(action.at("/delete/_id").asText());
                        } else {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> doc = JSON.readValue(lines[++i], Map.class);
                            idx.put(action.at("/index/_id").asText(), doc);
                        }
                    }
                    return ok("{\"errors\": false, \"items\": [{}]}");
                }
                if (docs == null) {
                    return new HttpDbProvider.Response(404, Map.of(), ("{\"error\":{\"type\":\"index_not_found_exception\",\"reason\":\"no such index ["
                            + index + "]\"},\"status\":404}").getBytes(StandardCharsets.UTF_8));
                }
                if (r.method.equals("DELETE") && seg.length == 1) {
                    indices.remove(index);
                    return ok("{\"acknowledged\": true}");
                }
                if (seg[1].equals("_refresh")) return ok("{}");
                if (seg[1].equals("_count")) return ok("{\"count\": " + docs.size() + "}");
                if (seg[1].equals("_search")) {
                    ObjectNode res = JSON.createObjectNode();
                    var hits = res.putObject("hits");
                    hits.putObject("total").put("value", docs.size());
                    var arr = hits.putArray("hits");
                    for (Map.Entry<String, Map<String, Object>> e : docs.entrySet()) {
                        ObjectNode h = arr.addObject();
                        h.put("_index", index).put("_id", e.getKey());
                        h.set("_source", JSON.valueToTree(e.getValue()));
                    }
                    return ok(res.toString());
                }
                return ok("{}");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        static HttpDbProvider.Response ok(String body) {
            return new HttpDbProvider.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void teardownDropsOnlyTheIndicesTheSeedCreated() {
        FakeSearch es = new FakeSearch();
        es.indices.put("orders", new LinkedHashMap<>(Map.of("9", new LinkedHashMap<>(Map.of("total", 1)))));
        ElasticDbProvider p = new ElasticDbProvider(true, es);
        p.open(DbConfig.builder("os").url("http://store:1234").option("allowWrites", "true").build());
        DbFixtures f = new DbFixtures(p, "os", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("s.json", "{\"orders\": [{\"_id\": \"1\", \"total\": 5}], \"audit-219\": [{\"_id\": \"a\", \"m\": \"x\"}]}", null),
                TableSpec.parseList("scratch-219"));
        assertThat(es.indices).containsKeys("orders", "audit-219").doesNotContainKey("scratch-219");
        String down = f.teardown(st);
        assertThat(down).contains("dropped [audit-219], created by the seed");
        assertThat(es.indices).containsOnlyKeys("orders");   // pre-existing: kept, back to its one document
        assertThat(es.indices.get("orders")).containsOnlyKeys("9");
        assertThat(es.calls).contains("DELETE /audit-219").doesNotContain("DELETE /orders", "DELETE /scratch-219");
    }

    @Test
    void anIndexSomeoneElseDroppedFirstIsNotAnError() {
        FakeSearch es = new FakeSearch();
        ElasticDbProvider p = new ElasticDbProvider(true, es);
        p.open(DbConfig.builder("os").url("http://store:1234").option("allowWrites", "true").build());
        ElasticDialect d = new ElasticDialect();
        assertThat(d.snapshot(p, "gone", List.of()).meta(TableSnapshot.MISSING)).isEqualTo(true);
        assertThat(d.dropCreated(p, d.snapshot(p, "gone", List.of()))).isFalse();
        es.indices.put("here", new LinkedHashMap<>());
        assertThat(d.snapshot(p, "here", List.of()).meta(TableSnapshot.MISSING)).isNull();
    }

    // ---------------------------------------------------------------- Neo4j relationships

    static String result(String cols, String rows) {
        return "{\"results\":[{\"columns\":" + cols + ",\"data\":[" + rows + "]}],\"errors\":[]}";
    }

    @Test
    void neo4jTracksRelationshipsBetweenKeyedLabels() throws Exception {
        List<HttpDbProvider.Request> seen = new ArrayList<>();
        String[] rels = {"{\"row\":[{\"id\":1,\"name\":\"Ann\"},\"KNOWS\",{\"since\":2020},[\"Person\"],{\"id\":2,\"name\":\"Bob\"}]},"
                + "{\"row\":[{\"id\":1},\"WORKS_AT\",{},[\"Company\",\"Org\"],{\"cid\":\"c7\"}]},"
                + "{\"row\":[{\"id\":1},\"LIKES\",{},[\"Untracked\"],{\"x\":1}]}"};
        HttpDbProvider.Transport t = r -> {
            seen.add(r);
            String b = r.bodyText();
            String body = b.contains("type(r) AS t") ? (b.contains("(a:`Person`)") ? result("[\"a\",\"t\",\"p\",\"bl\",\"b\"]", rels[0]) : result("[\"a\",\"t\",\"p\",\"bl\",\"b\"]", ""))
                    : b.contains("properties(n)") ? result("[\"n\"]", "")
                    : "{\"results\":[{\"columns\":[],\"data\":[],\"stats\":{}}],\"errors\":[]}";
            return new HttpDbProvider.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8));
        };
        Neo4jDbProvider p = new Neo4jDbProvider(t);
        p.open(DbConfig.builder("g").url("http://store:7474").option("allowWrites", "true").build());
        DbFixtures f = new DbFixtures(p, "g", true, null, false);
        Map<String, TableSnapshot> snap = f.snapshot(TableSpec.parseList("Person(id),Company(cid),Tag"));
        assertThat(snap).containsKeys("Person", "Company", "Tag", "Person:rels", "Company:rels").doesNotContainKey("Tag:rels");
        TableSnapshot pr = snap.get("Person:rels");
        assertThat(pr.key()).containsExactly("_type", "_start", "_endLabel", "_end");
        assertThat(pr.rows()).hasSize(2);   // the LIKES to an untracked label is not tracked
        assertThat(pr.rows().get(0)).containsEntry("_type", "KNOWS").containsEntry("_endLabel", "Person").containsEntry("since", 2020);
        assertThat(pr.rows().get(0).get("_start")).isEqualTo(Map.of("id", 1));
        assertThat(pr.rows().get(1)).containsEntry("_endLabel", "Company").containsEntry("_end", Map.of("cid", "c7"));
        String read = seen.stream().map(HttpDbProvider.Request::bodyText).filter(b -> b.contains("type(r) AS t") && b.contains("(a:`Person`)")).findFirst().get();
        assertThat(JSON.readTree(read).at("/statements/0/statement").asText())
                .isEqualTo("MATCH (a:`Person`)-[r]->(b) WHERE (b:`Person` OR b:`Company`) RETURN properties(a) AS a, type(r) AS t, properties(r) AS p,"
                        + " labels(b) AS bl, properties(b) AS b LIMIT 10001");

        Neo4jDialect d = new Neo4jDialect();
        int n = seen.size();
        d.insertAll(p, "Person:rels", List.of(pr.rows().get(0)));
        d.delete(p, "Person:rels", pr.key(), pr.rows().get(0));
        d.update(p, "Person:rels", pr.key(), List.of("since"), pr.rows().get(0));
        List<String> writes = new ArrayList<>();
        for (HttpDbProvider.Request r : seen.subList(n, seen.size())) {
            assertThat(r.headers).containsEntry("access-mode", "WRITE");
            writes.add(JSON.readTree(r.bodyText()).at("/statements/0/statement").asText());
        }
        assertThat(writes).containsExactly(
                "MATCH (a:`Person`) WHERE a.`id` = $k0 MATCH (b:`Person`) WHERE b.`id` = $k1 CREATE (a)-[r:`KNOWS`]->(b) SET r = $props",
                "MATCH (a:`Person`)-[r:`KNOWS`]->(b:`Person`) WHERE a.`id` = $k0 AND b.`id` = $k1 AND properties(r) = $props WITH r LIMIT 1 DELETE r",
                "MATCH (a:`Person`)-[r:`KNOWS`]->(b:`Person`) WHERE a.`id` = $k0 AND b.`id` = $k1 WITH r LIMIT 1 SET r = $props");
        JsonNode params = JSON.readTree(seen.get(n).bodyText()).at("/statements/0/parameters");
        assertThat(params.at("/props/since").asInt()).isEqualTo(2020);
        assertThat(params.at("/props").has("_type")).isFalse();

        assertThatThrownBy(() -> d.deleteAll(p, "Person:rels")).hasMessageContaining("never emptied");
        assertThatThrownBy(() -> d.snapshot(p, "Person:rels", List.of())).hasMessageContaining("tracked with its label");
        Map<String, Object> bad = new LinkedHashMap<>(pr.rows().get(0));
        bad.put("_type", "KNOWS`]->() DETACH DELETE b //");
        assertThatThrownBy(() -> d.insertAll(p, "Person:rels", List.of(bad))).hasMessageContaining("not a plain Neo4j name");
    }

    @Test
    void neo4jRestoreRecreatesADeletedRelationshipAfterItsNodes() {
        // a graph in memory: nodes by label and id, relationships Person -[KNOWS]-> Person
        Map<Integer, Map<String, Object>> people = new LinkedHashMap<>();
        people.put(1, new LinkedHashMap<>(Map.of("id", 1)));
        people.put(2, new LinkedHashMap<>(Map.of("id", 2)));
        List<int[]> knows = new ArrayList<>(List.of(new int[] {1, 2}));
        List<String> writes = new ArrayList<>();
        HttpDbProvider.Transport t = r -> {
            try {
                JsonNode st = JSON.readTree(r.bodyText()).at("/statements/0");
                String c = st.get("statement").asText();
                JsonNode ps = st.get("parameters");
                StringBuilder rows = new StringBuilder();
                String body;
                if (c.contains("type(r) AS t")) {
                    for (int[] k : knows) {
                        if (rows.length() > 0) rows.append(',');
                        rows.append("{\"row\":[{\"id\":").append(k[0]).append("},\"KNOWS\",{},[\"Person\"],{\"id\":").append(k[1]).append("}]}");
                    }
                    body = result("[\"a\",\"t\",\"p\",\"bl\",\"b\"]", rows.toString());
                } else if (c.contains("properties(n)")) {
                    for (Integer id : people.keySet()) rows.append(rows.length() > 0 ? "," : "").append("{\"row\":[{\"id\":").append(id).append("}]}");
                    body = result("[\"n\"]", rows.toString());
                } else {
                    writes.add(c);
                    if (c.contains("CREATE (a)-[r:`KNOWS`]->(b)")) {
                        int a = ps.get("k0").asInt();
                        int b = ps.get("k1").asInt();
                        if (people.containsKey(a) && people.containsKey(b)) knows.add(new int[] {a, b});
                    } else if (c.startsWith("UNWIND")) {
                        for (JsonNode row : ps.get("rows")) people.put(row.get("id").asInt(), new LinkedHashMap<>(Map.of("id", row.get("id").asInt())));
                    } else if (c.contains("DETACH DELETE n")) {
                        int id = ps.get("k0").asInt();
                        people.remove(id);
                        knows.removeIf(k -> k[0] == id || k[1] == id);
                    } else if (c.contains("DELETE r")) {
                        int a = ps.get("k0").asInt();
                        int b = ps.get("k1").asInt();
                        knows.removeIf(k -> k[0] == a && k[1] == b);
                    }
                    body = "{\"results\":[{\"columns\":[],\"data\":[],\"stats\":{}}],\"errors\":[]}";
                }
                return new HttpDbProvider.Response(200, Map.of(), body.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        Neo4jDbProvider p = new Neo4jDbProvider(t);
        p.open(DbConfig.builder("g").url("http://store:7474").option("allowWrites", "true").build());
        DbFixtures f = new DbFixtures(p, "g", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("g.json", "{\"Person\": [{\"id\": 3}]}", null), TableSpec.parseList("Person(id)"));
        Map<String, TableSnapshot> snap = f.snapshot(TableSpec.parseList("Person(id)"));
        // the test deletes Ann (and so her KNOWS) and links Bob to the seeded node
        people.remove(1);
        knows.clear();
        knows.add(new int[] {2, 3});
        assertThat(DiffExpect.parse("deleted Person 1, deleted Person:rels 1, inserted Person:rels 1").check(f.diff(snap))).isEmpty();
        assertThat(f.restore(st, TableSpec.parseList("Person"))).contains("[Person, Person:rels]");
        assertThat(people).containsKeys(1, 2, 3);
        assertThat(knows).extracting(k -> k[0] + "->" + k[1]).containsExactly("1->2");
        int create = -1;
        int node = -1;
        for (int i = 0; i < writes.size(); i++) {
            if (writes.get(i).startsWith("UNWIND")) node = i;
            if (writes.get(i).contains("CREATE (a)-[r")) create = i;
        }
        assertThat(node).isLessThan(create);   // the node first, then its relationship
        f.teardown(st);
        assertThat(people).containsOnlyKeys(1, 2);
        assertThat(knows).extracting(k -> k[0] + "->" + k[1]).containsExactly("1->2");
    }

    // ---------------------------------------------------------------- MongoDB names

    @Test
    void mongoCollectionNamesAreCaseSensitive() {
        List<String> targets = new ArrayList<>();
        DbProvider spy = new DbProvider() {
            @Override public String kind() { return "mongo"; }
            @Override public void open(DbConfig config) { }
            @Override public DbResult query(DbQuery q) { targets.add(q.target()); return new DbResult(List.of(), List.of(), 0); }
            @Override public long execute(DbQuery q) { return 1; }
            @Override public String describe() { return "spy"; }
            @Override public void close() { }
        };
        assertThat(StoreDialect.of(spy).namesIgnoreCase()).isFalse();
        DbFixtures f = new DbFixtures(spy, "m", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        String s = f.seed(st, FixtureLoader.parse("c.json", "{\"Users\": [{\"_id\": 1}], \"users\": [{\"_id\": 2}]}", null), List.of());
        assertThat(s).contains("tracking [Users, users]");
        assertThat(st.tables()).containsExactly("Users", "users");
        assertThat(targets).contains("Users", "users");
        assertThatThrownBy(() -> f.restore(st, TableSpec.parseList("USERS"))).hasMessageContaining("was not seeded");
    }
}
