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
package com.gatf.db.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.gatf.db.CassandraDbProvider;
import com.gatf.db.ClickHouseDbProvider;
import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbProviders;
import com.gatf.db.DbQuery;
import com.gatf.db.DynamoDbProvider;
import com.gatf.db.ElasticDbProvider;
import com.gatf.db.Neo4jDbProvider;
import com.gatf.db.RedisDbProvider;
import com.gatf.db.fixture.DbDiff;
import com.gatf.db.fixture.DbFixtures;
import com.gatf.db.fixture.DiffExpect;
import com.gatf.db.fixture.FixtureLoader;
import com.gatf.db.fixture.TableSnapshot;
import com.gatf.db.fixture.TableSpec;

/**
 * Δ213: Δ201 fixtures on every store against a real server: seed, assert, snapshot, an application change, diff,
 * restore and teardown (back to the pre-seed state, a row that existed before the seed untouched), plus the
 * {@code allowWrites} refusal. Valkey, OpenSearch, ClickHouse, DynamoDB Local and Neo4j are new here; Cassandra and
 * Redis are Δ199's. Opt-in, CI only: {@code mvn -B -Pdb-it -pl alldep-jar -am verify}; skipped without Docker.
 */
@Testcontainers(disabledWithoutDocker = true)
class StoreFixturesIT {

    static final String PASS = "gatf-it-pass";

    @Container
    static final GenericContainer<?> VALKEY = new GenericContainer<>("valkey/valkey:8.0").withExposedPorts(6379)
            .withCommand("valkey-server", "--requirepass", PASS);

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", PASS);

    @Container
    static final GenericContainer<?> OS = new GenericContainer<>("opensearchproject/opensearch:2.17.1")
            .withEnv("discovery.type", "single-node").withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true").withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m").withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health?wait_for_status=yellow").forPort(9200).withStartupTimeout(Duration.ofMinutes(3)));

    @Container
    static final GenericContainer<?> CH = new GenericContainer<>("clickhouse/clickhouse-server:24.8-alpine")
            .withEnv("CLICKHOUSE_USER", "gatf").withEnv("CLICKHOUSE_PASSWORD", PASS)
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123));

    @Container
    static final GenericContainer<?> DDB = new GenericContainer<>("amazon/dynamodb-local:2.5.3").withExposedPorts(8000)
            .waitingFor(Wait.forListeningPort());

    @Container
    static final GenericContainer<?> NEO = new GenericContainer<>("neo4j:5.24-community")
            .withEnv("NEO4J_AUTH", "neo4j/" + PASS).withExposedPorts(7474)
            .waitingFor(Wait.forHttp("/").forPort(7474).withStartupTimeout(Duration.ofMinutes(3)));

    @Container
    static final GenericContainer<?> CASSANDRA = new GenericContainer<>("cassandra:4.1").withExposedPorts(9042)
            .withEnv("MAX_HEAP_SIZE", "512M").withEnv("HEAP_NEWSIZE", "128M")
            .waitingFor(Wait.forLogMessage(".*Starting listening for CQL clients.*\\n", 1).withStartupTimeout(Duration.ofMinutes(4)));

    static String http(GenericContainer<?> c, int port) {
        return "http://" + c.getHost() + ":" + c.getMappedPort(port);
    }

    static <P extends DbProvider> P open(P p, DbConfig cfg) {
        p.open(cfg);
        return p;
    }

    /**
     * The shared cycle: seed {@code fixture}, check it with {@code seeded}, snapshot {@code tables}, run the
     * application's change, diff against {@code expect}, restore, tear down, and check the pre-seed state with
     * {@code back}. Returns nothing; every step asserts.
     */
    static void cycle(DbProvider p, String fixture, List<TableSpec> tables, Runnable seeded, Runnable app, String expect, Runnable back) {
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        String summary = f.seed(st, FixtureLoader.parse("fixture.json", fixture, null), tables);
        assertThat(summary).startsWith("seeded fixture.json into ds");
        seeded.run();
        Map<String, TableSnapshot> snap = f.snapshot(tables);
        app.run();
        List<DbDiff.TableDiff> diffs = f.diff(snap);
        assertThat(DiffExpect.parse(expect).check(diffs)).as(diffs.toString()).isEmpty();
        assertThat(f.restore(st, List.of())).contains("to the seeded state");
        assertThat(DiffExpect.parse("none").check(f.diff(snap))).isEmpty();
        assertThat(f.teardown(st)).contains("to the pre-seed state");
        back.run();
        // the same data source without allowWrites: refused before anything is written
        assertThatThrownBy(() -> new DbFixtures(p, "ds", false, null, false).seed(new DbFixtures.State(),
                FixtureLoader.parse("fixture.json", fixture, null), tables)).isInstanceOf(DbException.class).hasMessageContaining("allowWrites");
    }

    static List<Map<String, Object>> rows(DbProvider p, String text, String target) {
        DbQuery.Builder q = DbQuery.of(text).readOnly(true);
        if (target != null) q.target(target);
        return p.query(q.build()).rows();
    }

    // ---------------------------------------------------------------- Redis / Valkey

    static void redisLike(GenericContainer<?> c, String kind) {
        RedisDbProvider p = (RedisDbProvider) DbProviders.create(kind);
        assertThat(p.kind()).isEqualTo(kind);
        p.open(DbConfig.builder("kv").url(kind + "://" + c.getHost() + ":" + c.getMappedPort(6379)).password(PASS)
                .option("allowWrites", "true").build());
        p.execute(DbQuery.of("SET keep untouched").build());
        p.execute(DbQuery.of("HSET user:1 name old").build());   // a field the fixture overwrites, restored by teardown
        String fixture = "{\"user:1\": [{\"field\": \"name\", \"value\": \"Ada Lovelace\"}, {\"field\": \"plan\", \"value\": \"pro\"}],"
                + " \"visits\": [{\"value\": \"41\", \"ttl\": 300}],"
                + " \"queue:jobs\": [{\"type\": \"list\", \"value\": \"a b\"}, {\"type\": \"list\", \"value\": \"c\"}],"
                + " \"tags:1\": [{\"member\": \"x\"}, {\"member\": \"'; FLUSHALL\"}],"
                + " \"board\": [{\"member\": \"ada\", \"score\": 10}, {\"member\": \"bob\", \"score\": 2}]}";
        List<TableSpec> tables = TableSpec.parseList("user:1,visits,queue:jobs,tags:1,board");
        cycle(p, fixture, tables, () -> {
            assertThat(rows(p, "HGETALL user:1", null)).containsExactly(Map.of("name", "Ada Lovelace", "plan", "pro"));
            assertThat(rows(p, "LRANGE queue:jobs 0 -1", null)).extracting(m -> m.get("value")).containsExactly("a b", "c");
            assertThat(rows(p, "SMEMBERS tags:1", null)).extracting(m -> m.get("value")).containsExactly("'; FLUSHALL", "x");
            assertThat(((Number) rows(p, "TTL visits", null).get(0).get("value")).longValue()).isBetween(1L, 300L);
            assertThat(rows(p, "GET keep", null)).containsExactly(Map.of("value", "untouched"));
        }, () -> {
            p.execute(DbQuery.of("HSET user:1 plan free email a@b").build());   // 1 updated, 1 inserted
            p.execute(DbQuery.of("ZREM board bob").build());                    // 1 deleted
            p.execute(DbQuery.of("RPUSH queue:jobs d").build());               // 1 inserted
        }, "updated user:1 1, inserted user:1 1, deleted board 1, inserted queue:jobs 1", () -> {
            assertThat(rows(p, "HGETALL user:1", null)).containsExactly(Map.of("name", "old"));
            assertThat(rows(p, "EXISTS visits queue:jobs tags:1 board", null)).containsExactly(Map.of("value", 0L));
            assertThat(rows(p, "GET keep", null)).containsExactly(Map.of("value", "untouched"));
        });
        // the app deletes a pre-existing hash, and a fixture overwrites a pre-existing set with a string; the case of a
        // key matters: teardown puts both back and removes Cfg and cfg alike
        p.execute(DbQuery.of("HSET sess:9 user old").build());
        p.execute(DbQuery.of("SADD shape x").build());
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("edge.json", "{\"sess:9\": [{\"field\": \"user\", \"value\": \"ada\"}], \"shape\": [{\"value\": \"flat\"}],"
                + " \"Cfg\": [{\"value\": \"A\"}], \"cfg\": [{\"value\": \"a\"}]}", null), List.of());
        p.execute(DbQuery.of("DEL sess:9").build());
        assertThat(f.teardown(st)).contains("[sess:9, shape, Cfg, cfg]");
        assertThat(rows(p, "HGETALL sess:9", null)).containsExactly(Map.of("user", "old"));
        assertThat(rows(p, "SMEMBERS shape", null)).extracting(m -> m.get("value")).containsExactly("x");
        assertThat(rows(p, "EXISTS Cfg cfg", null)).containsExactly(Map.of("value", 0L));
        p.close();
    }

    @Test
    void valkey() {
        redisLike(VALKEY, "valkey");
    }

    @Test
    void redis() {
        redisLike(REDIS, "redis");
    }

    /** Δ219: a pre-existing key's TTL is compared only when asked, and restore and teardown put it back. */
    static void redisTtl(GenericContainer<?> c, String kind) {
        RedisDbProvider p = (RedisDbProvider) DbProviders.create(kind);
        p.open(DbConfig.builder("kv").url(kind + "://" + c.getHost() + ":" + c.getMappedPort(6379)).password(PASS)
                .option("allowWrites", "true").build());
        p.execute(DbQuery.of("HSET sess:219 user old").build());
        p.execute(DbQuery.of("PEXPIRE sess:219 600000").build());
        p.execute(DbQuery.of("SET plain:219 1").build());
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("ttl.json", "{\"sess:219\": [{\"field\": \"cart\", \"value\": \"2\"}], \"plain:219\": [{\"value\": \"2\"}]}", null), List.of());
        Map<String, TableSnapshot> snap = f.snapshot(TableSpec.parseList("sess:219,plain:219"));
        p.execute(DbQuery.of("PERSIST sess:219").build());
        p.execute(DbQuery.of("EXPIRE plain:219 100").build());
        assertThat(DiffExpect.parse("none").check(f.diff(snap))).isEmpty();
        assertThat(DiffExpect.parse("updated sess:219 1, updated plain:219 1").check(new DbFixtures(p, "ds", true, null, false).compareTtl(true).diff(snap))).isEmpty();
        f.restore(st, List.of());
        assertThat(((Number) rows(p, "PTTL sess:219", null).get(0).get("value")).longValue()).isBetween(590_000L, 600_000L);
        assertThat(rows(p, "PTTL plain:219", null)).containsExactly(Map.of("value", -1L));
        assertThat(DiffExpect.parse("none").check(new DbFixtures(p, "ds", true, null, false).compareTtl(true).diff(snap))).isEmpty();
        p.execute(DbQuery.of("DEL sess:219").build());   // the app deletes it: teardown re-creates it with its TTL
        f.teardown(st);
        assertThat(rows(p, "HGETALL sess:219", null)).containsExactly(Map.of("user", "old"));
        assertThat(((Number) rows(p, "PTTL sess:219", null).get(0).get("value")).longValue()).isBetween(590_000L, 600_000L);
        assertThat(rows(p, "GET plain:219", null)).containsExactly(Map.of("value", "1"));
        p.execute(DbQuery.of("DEL sess:219 plain:219").build());
        p.close();
    }

    @Test
    void valkeyTtl() {
        redisTtl(VALKEY, "valkey");
    }

    @Test
    void redisTtl() {
        redisTtl(REDIS, "redis");
    }

    // ---------------------------------------------------------------- OpenSearch

    /** Δ219: teardown deletes the index the seed created, and only that one. */
    @Test
    void opensearchCreatedIndexIsDropped() {
        ElasticDbProvider p = open(new ElasticDbProvider(true), DbConfig.builder("os").url(http(OS, 9200)).option("allowWrites", "true").build());
        p.execute(DbQuery.of("PUT /fx-219-old/_doc/0?refresh=true {\"n\":0}").build());
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("ix.json", "{\"fx-219-old\": [{\"_id\": \"1\", \"n\": 1}], \"fx-219-new\": [{\"_id\": \"1\", \"n\": 1}]}", null),
                TableSpec.parseList("fx-219-never"));
        assertThat(rows(p, "count", "fx-219-new")).containsExactly(Map.of("count", 1));
        assertThat(f.teardown(st)).contains("dropped [fx-219-new], created by the seed");
        assertThatThrownBy(() -> rows(p, "count", "fx-219-new")).hasMessageContaining("404");
        p.refresh("fx-219-old");
        assertThat(rows(p, "{\"query\":{\"match_all\":{}}}", "fx-219-old")).extracting(m -> m.get("_id")).containsExactly("0");
        p.execute(DbQuery.of("DELETE /fx-219-old").build());
        p.close();
    }


    @Test
    void opensearch() {
        ElasticDbProvider p = open(new ElasticDbProvider(true), DbConfig.builder("os").url(http(OS, 9200)).option("allowWrites", "true").build());
        p.execute(DbQuery.of("PUT /orders/_doc/0?refresh=true {\"customer\":\"before\",\"total\":1}").build());
        String fixture = "{\"orders\": [{\"_id\": \"1\", \"customer\": \"acme\", \"total\": 10, \"lines\": [{\"sku\": \"a\"}]},"
                + " {\"_id\": \"2\", \"customer\": \"\\\"}\\n{\\\"delete\\\":{}}\", \"total\": 5}]}";
        List<TableSpec> tables = TableSpec.parseList("orders");
        cycle(p, fixture, tables, () -> {
            assertThat(rows(p, "count", "orders")).containsExactly(Map.of("count", 3));
            assertThat(rows(p, "{\"query\":{\"ids\":{\"values\":[\"2\"]}}}", "orders").get(0)).containsEntry("customer", "\"}\n{\"delete\":{}}");
        }, () -> {
            // the application writes without refresh: the diff refreshes first
            p.execute(DbQuery.of("PUT /orders/_doc/3 {\"customer\":\"new\",\"total\":7}").build());
            p.execute(DbQuery.of("PUT /orders/_doc/1 {\"customer\":\"acme\",\"total\":11,\"lines\":[{\"sku\":\"a\"}]}").build());
            p.execute(DbQuery.of("DELETE /orders/_doc/2").build());
        }, "inserted orders 1, updated orders 1, deleted orders 1", () -> {
            p.refresh("orders");
            assertThat(rows(p, "{\"query\":{\"match_all\":{}}}", "orders")).extracting(m -> m.get("_id")).containsExactly("0");
        });
        // a snapshot of an index that does not exist yet is empty
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        assertThat(f.snapshot(TableSpec.parseList("not-there")).get("not-there").rows()).isEmpty();
        p.close();
    }

    // ---------------------------------------------------------------- ClickHouse

    @Test
    void clickhouse() {
        ClickHouseDbProvider p = open(new ClickHouseDbProvider(), DbConfig.builder("ch").url(http(CH, 8123)).user("gatf").password(PASS)
                .option("allowWrites", "true").build());
        p.execute(DbQuery.of("CREATE TABLE events (id UInt32, kind String, n Int32, at DateTime) ENGINE = MergeTree ORDER BY id").build());
        p.execute(DbQuery.of("CREATE TABLE hits (day Date, path String) ENGINE = MergeTree ORDER BY day").build());
        p.execute(DbQuery.of("INSERT INTO events VALUES (0, 'before', 0, '2026-01-01 00:00:00')").build());
        String fixture = "{\"events\": [{\"id\": 1, \"kind\": \"signup\", \"n\": 1, \"at\": \"2026-11-23 10:00:00\"},"
                + " {\"id\": 2, \"kind\": \"x'); DROP TABLE events; --\", \"n\": 2, \"at\": \"2026-11-23 11:00:00\"}],"
                + " \"hits\": [{\"day\": \"2026-11-23\", \"path\": \"/a\"}, {\"day\": \"2026-11-23\", \"path\": \"/b\"}]}";
        List<TableSpec> tables = TableSpec.parseList("events(id),hits");
        cycle(p, fixture, tables, () -> {
            assertThat(rows(p, "SELECT count() AS c FROM events", null)).containsExactly(Map.of("c", 3));
            assertThat(rows(p, "SELECT kind FROM events WHERE id = 2", null)).containsExactly(Map.of("kind", "x'); DROP TABLE events; --"));
        }, () -> {
            p.execute(DbQuery.of("INSERT INTO events VALUES (3, 'login', 3, '2026-11-23 12:00:00')").build());
            p.execute(DbQuery.of("ALTER TABLE events UPDATE n = 9 WHERE id = 1").build(), Map.of("mutations_sync", "2"));
            p.execute(DbQuery.of("ALTER TABLE events DELETE WHERE id = 2").build(), Map.of("mutations_sync", "2"));
            p.execute(DbQuery.of("INSERT INTO hits VALUES ('2026-11-23', '/c')").build());   // day repeats: compared as whole rows
        }, "inserted events 1, updated events 1, deleted events 1, inserted hits 1", () -> {
            assertThat(rows(p, "SELECT id, kind FROM events ORDER BY id", null)).containsExactly(Map.of("id", 0, "kind", "before"));
            assertThat(rows(p, "SELECT count() AS c FROM hits", null)).containsExactly(Map.of("c", 0));
        });
        p.close();
    }

    // ---------------------------------------------------------------- DynamoDB

    @Test
    void dynamodb() {
        DynamoDbProvider p = open(new DynamoDbProvider(), DbConfig.builder("ddb").url(http(DDB, 8000)).user("local").password("local")
                .option("region", "us-east-1").option("allowWrites", "true").build());
        p.execute(DbQuery.of("CreateTable {\"TableName\":\"carts\",\"AttributeDefinitions\":[{\"AttributeName\":\"user\",\"AttributeType\":\"S\"},"
                + "{\"AttributeName\":\"line\",\"AttributeType\":\"N\"}],\"KeySchema\":[{\"AttributeName\":\"user\",\"KeyType\":\"HASH\"},"
                + "{\"AttributeName\":\"line\",\"KeyType\":\"RANGE\"}],\"BillingMode\":\"PAY_PER_REQUEST\"}").build());
        p.execute(DbQuery.of("PutItem {\"Item\":{\"user\":{\"S\":\"before\"},\"line\":{\"N\":\"0\"}}}").target("carts").build());
        StringBuilder many = new StringBuilder("{\"carts\": [");
        for (int i = 1; i <= 30; i++) {   // more than one BatchWriteItem (25)
            if (i > 1) many.append(',');
            many.append("{\"user\": \"ada\", \"line\": ").append(i).append(", \"sku\": \"s").append(i)
                    .append("\", \"meta\": {\"b\": 1, \"a\": [true, null, \":v0\"]}, \"gift\": false}");
        }
        many.append("]}");
        List<TableSpec> tables = TableSpec.parseList("carts");
        cycle(p, many.toString(), tables, () -> {
            assertThat(rows(p, "Scan {}", "carts")).hasSize(31);
            Map<String, Object> one = rows(p, "GetItem {\"Key\":{\"user\":{\"S\":\"ada\"},\"line\":{\"N\":\"1\"}}}", "carts").get(0);
            assertThat(one).containsEntry("gift", false).containsEntry("sku", "s1");
            assertThat(one.get("meta")).isEqualTo(Map.of("a", java.util.Arrays.asList(true, null, ":v0"), "b", 1L));
        }, () -> {
            p.execute(DbQuery.of("PutItem {\"Item\":{\"user\":{\"S\":\"bob\"},\"line\":{\"N\":\"1\"}}}").target("carts").build());
            p.execute(DbQuery.of("UpdateItem {\"Key\":{\"user\":{\"S\":\"ada\"},\"line\":{\"N\":\"2\"}},\"UpdateExpression\":\"SET sku = :s\","
                    + "\"ExpressionAttributeValues\":{\":s\":{\"S\":\"changed\"}}}").target("carts").build());
            p.execute(DbQuery.of("DeleteItem {\"Key\":{\"user\":{\"S\":\"ada\"},\"line\":{\"N\":\"3\"}}}").target("carts").build());
        }, "inserted carts 1, updated carts 1, deleted carts 1", () -> {
            assertThat(rows(p, "Scan {}", "carts")).containsExactly(Map.of("user", "before", "line", 0L));
        });
        // sets and binary keep their type: a pre-existing item the seed overwrites comes back as SS / NS / B, and an
        // item the app adds to a table keyed by a binary attribute is deleted by its B key
        p.execute(DbQuery.of("CreateTable {\"TableName\":\"prefs\",\"AttributeDefinitions\":[{\"AttributeName\":\"id\",\"AttributeType\":\"S\"}],"
                + "\"KeySchema\":[{\"AttributeName\":\"id\",\"KeyType\":\"HASH\"}],\"BillingMode\":\"PAY_PER_REQUEST\"}").build());
        p.execute(DbQuery.of("CreateTable {\"TableName\":\"blobs\",\"AttributeDefinitions\":[{\"AttributeName\":\"id\",\"AttributeType\":\"B\"}],"
                + "\"KeySchema\":[{\"AttributeName\":\"id\",\"KeyType\":\"HASH\"}],\"BillingMode\":\"PAY_PER_REQUEST\"}").build());
        p.execute(DbQuery.of("PutItem {\"Item\":{\"id\":{\"S\":\"k1\"},\"tags\":{\"SS\":[\"a\",\"b\"]},\"ns\":{\"NS\":[\"1\",\"2\"]},"
                + "\"blob1\":{\"B\":\"/w==\"}}}").target("prefs").build());
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("prefs.json", "{\"prefs\": [{\"id\": \"k1\", \"tags\": \"flat\"}]}", null), TableSpec.parseList("blobs"));
        p.execute(DbQuery.of("PutItem {\"Item\":{\"id\":{\"B\":\"AAI=\"}}}").target("blobs").build());   // the app
        f.teardown(st);
        assertThat(rows(p, "Scan {}", "blobs")).isEmpty();
        String typed = "Scan {\"FilterExpression\":\"attribute_type(tags, :ss) AND attribute_type(ns, :ns) AND attribute_type(blob1, :b)\","
                + "\"ExpressionAttributeValues\":{\":ss\":{\"S\":\"SS\"},\":ns\":{\"S\":\"NS\"},\":b\":{\"S\":\"B\"}}}";
        assertThat(rows(p, typed, "prefs")).hasSize(1);
        p.close();
    }

    // ---------------------------------------------------------------- Neo4j

    @Test
    void neo4j() {
        Neo4jDbProvider p = open(new Neo4jDbProvider(), DbConfig.builder("neo").url(http(NEO, 7474)).user("neo4j").password(PASS)
                .option("allowWrites", "true").build());
        p.fixtureWrite("CREATE (:Person {id: 0, name: 'before'})", Map.of());
        String fixture = "{\"Person\": [{\"id\": 1, \"name\": \"Ann\", \"tags\": [\"a\", \"b\"]}, {\"id\": 2, \"name\": \"Bob' }) DETACH DELETE n //\"}]}";
        List<TableSpec> tables = TableSpec.parseList("Person(id)");
        cycle(p, fixture, tables, () -> {
            assertThat(rows(p, "MATCH (n:Person) RETURN count(n) AS c", null)).containsExactly(Map.of("c", 3));
            assertThat(rows(p, "MATCH (n:Person {id: 2}) RETURN n.name AS name", null)).containsExactly(Map.of("name", "Bob' }) DETACH DELETE n //"));
        }, () -> {
            p.fixtureWrite("CREATE (:Person {id: 3, name: 'Cy'})", Map.of());
            p.fixtureWrite("MATCH (n:Person {id: 1}) SET n.name = $v", Map.of("v", "Annie"));
            p.fixtureWrite("MATCH (n:Person {id: 2}) DETACH DELETE n", Map.of());
        }, "inserted Person 1, updated Person 1, deleted Person 1", () -> {
            assertThat(rows(p, "MATCH (n:Person) RETURN n.id AS id, n.name AS name", null)).containsExactly(Map.of("id", 0, "name", "before"));
        });
        // query and execute stay read-only; the fixture path refuses schema, procedures and LOAD CSV
        assertThatThrownBy(() -> p.query(DbQuery.of("CREATE (:X)").build())).hasMessageContaining("read-only");
        assertThatThrownBy(() -> p.execute(DbQuery.of("CREATE (:X)").build())).hasMessageContaining("read-only");
        assertThatThrownBy(() -> p.fixtureWrite("CREATE INDEX FOR (n:X) ON (n.id)", Map.of())).hasMessageContaining("schema or admin");
        assertThatThrownBy(() -> p.fixtureWrite("CALL db.labels()", Map.of())).hasMessageContaining("CALL");
        Neo4jDbProvider ro = open(new Neo4jDbProvider(), DbConfig.builder("neo2").url(http(NEO, 7474)).user("neo4j").password(PASS).build());
        assertThatThrownBy(() -> ro.fixtureWrite("CREATE (:X)", Map.of())).hasMessageContaining("allowWrites=true");
        ro.close();
        // a keyless restore of a label whose nodes have relationships is refused rather than losing them
        p.fixtureWrite("CREATE (:Team {id: 1})-[:HAS]->(:Member {id: 1})", Map.of());
        DbFixtures f = new DbFixtures(p, "ds", true, null, false);
        DbFixtures.State st = new DbFixtures.State();
        f.seed(st, FixtureLoader.parse("t.json", "{\"Team\": [{\"id\": 2}]}", null), List.of());
        assertThatThrownBy(() -> f.teardown(st)).hasMessageContaining("1 relationship(s)").hasMessageContaining("Team(id)");
        assertThat(rows(p, "MATCH (:Team {id: 1})-[r:HAS]->(:Member) RETURN count(r) AS c", null)).containsExactly(Map.of("c", 1));
        p.fixtureWrite("MATCH (n:Team {id: 2}) DETACH DELETE n", Map.of());
        p.close();
    }

    /** Δ219: relationships between nodes of keyed labels are diffed, restored and torn down. */
    @Test
    void neo4jRelationships() {
        Neo4jDbProvider p = open(new Neo4jDbProvider(), DbConfig.builder("neo").url(http(NEO, 7474)).user("neo4j").password(PASS)
                .option("allowWrites", "true").build());
        p.fixtureWrite("CREATE (a:Dev {id: 10})-[:KNOWS {since: 1}]->(:Dev {id: 11}), (a)-[:WORKS_AT]->(:Firm {cid: 'c1'})", Map.of());
        String fixture = "{\"Dev\": [{\"id\": 12}], \"Firm\": [{\"cid\": \"c2\"}]}";
        String rels = "MATCH (a:Dev)-[r]->(b) RETURN a.id AS a, type(r) AS t, coalesce(b.id, b.cid) AS b, r.since AS since, r.role AS role ORDER BY a, t, b";
        List<Map<String, Object>> before = rows(p, rels, null);
        cycle(p, fixture, TableSpec.parseList("Dev(id),Firm(cid)"), () -> {
            assertThat(rows(p, "MATCH (n:Dev) RETURN count(n) AS c", null)).containsExactly(Map.of("c", 3));
        }, () -> {
            p.fixtureWrite("MATCH (n:Dev {id: 11}) DETACH DELETE n", Map.of());   // and its KNOWS with it
            p.fixtureWrite("MATCH (a:Dev {id: 12}), (b:Dev {id: 10}) CREATE (a)-[:KNOWS]->(b)", Map.of());
            p.fixtureWrite("MATCH (:Dev {id: 10})-[r:WORKS_AT]->() SET r.role = $v", Map.of("v", "lead"));
        }, "deleted Dev 1, deleted Dev:rels 1, inserted Dev:rels 1, updated Dev:rels 1", () -> {
            assertThat(rows(p, rels, null)).isEqualTo(before);
            assertThat(rows(p, "MATCH (n) WHERE n:Dev OR n:Firm RETURN count(n) AS c", null)).containsExactly(Map.of("c", 3));
        });
        p.fixtureWrite("MATCH (n) WHERE n:Dev OR n:Firm DETACH DELETE n", Map.of());
        p.close();
    }


    @Test
    void cassandra() {
        CassandraDbProvider admin = open(new CassandraDbProvider(), DbConfig.builder("cass0").url(CASSANDRA.getHost() + ":" + CASSANDRA.getMappedPort(9042))
                .option("datacenter", "datacenter1").build());
        admin.execute(DbQuery.of("create keyspace if not exists fx with replication = {'class': 'SimpleStrategy', 'replication_factor': 1}").build());
        admin.close();
        CassandraDbProvider p = open(new CassandraDbProvider(), DbConfig.builder("cass").url(CASSANDRA.getHost() + ":" + CASSANDRA.getMappedPort(9042))
                .option("datacenter", "datacenter1").option("keyspace", "fx").build());
        p.execute(DbQuery.of("create table if not exists fx.lines (cart text, line int, sku text, qty int, tags list<text>, at timestamp, primary key (cart, line))").build());
        p.execute(DbQuery.of("insert into fx.lines (cart, line, sku) values ('before', 0, 'k')").build());
        String fixture = "{\"lines\": [{\"cart\": \"c1\", \"line\": 1, \"sku\": \"a\", \"qty\": 2, \"tags\": [\"x\"], \"at\": \"2026-11-23T10:00:00Z\"},"
                + " {\"cart\": \"c1\", \"line\": 2, \"sku\": \"b'); DROP TABLE fx.lines; --\", \"qty\": 1}]}";
        List<TableSpec> tables = TableSpec.parseList("lines");
        cycle(p, fixture, tables, () -> {
            assertThat(rows(p, "select count(*) as c from fx.lines", null).get(0).get("c")).isEqualTo(3L);
            assertThat(rows(p, "select sku from fx.lines where cart = 'c1' and line = 2", null)).containsExactly(Map.of("sku", "b'); DROP TABLE fx.lines; --"));
        }, () -> {
            p.execute(DbQuery.of("insert into fx.lines (cart, line, sku) values ('c2', 1, 'z')").build());
            p.execute(DbQuery.of("update fx.lines set qty = 5 where cart = 'c1' and line = 1").build());
            p.execute(DbQuery.of("delete from fx.lines where cart = 'c1' and line = 2").build());
        }, "inserted lines 1, updated lines 1, deleted lines 1", () -> {
            assertThat(rows(p, "select cart, line, sku from fx.lines", null)).containsExactly(Map.of("cart", "before", "line", 0, "sku", "k"));
        });
        p.close();
    }
}
