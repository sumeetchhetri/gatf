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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.CassandraDbProvider;
import com.gatf.db.CassandraDbProviderTest;
import com.gatf.db.ClickHouseDbProvider;
import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbProviders;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DynamoDbProvider;
import com.gatf.db.ElasticDbProvider;
import com.gatf.db.HttpDbProvider;
import com.gatf.db.Neo4jDbProvider;

/**
 * Δ213 R2: the fixture dialects of the REST stores and Cassandra against recording fakes: what is sent (statement
 * shapes, batching, binds), what is refused, and how replies become snapshots.
 */
class StoreDialectsTest {

    static final ObjectMapper JSON = new ObjectMapper();

    /** A transport that records each request and answers with {@code reply}. */
    static final class Rec implements HttpDbProvider.Transport {
        final List<HttpDbProvider.Request> seen = new ArrayList<>();
        final Function<HttpDbProvider.Request, String> reply;
        final Map<String, List<String>> headers;
        int status = 200;

        Rec(Function<HttpDbProvider.Request, String> reply) {
            this(reply, Map.of());
        }

        Rec(Function<HttpDbProvider.Request, String> reply, Map<String, List<String>> headers) {
            this.reply = reply;
            this.headers = headers;
        }

        @Override
        public HttpDbProvider.Response send(HttpDbProvider.Request r) {
            seen.add(r);
            return new HttpDbProvider.Response(status, headers, reply.apply(r).getBytes(StandardCharsets.UTF_8));
        }

        String path(int i) {
            return seen.get(i).uri.getRawPath() + (seen.get(i).uri.getRawQuery() == null ? "" : "?" + URLDecoder.decode(seen.get(i).uri.getRawQuery(), StandardCharsets.UTF_8));
        }
    }

    static <P extends DbProvider> P open(P p, String... options) {
        DbConfig.Builder b = DbConfig.builder("ds").url("http://store:1234").user("u").password("store-Secret-913");
        for (String o : options) b.option(o.substring(0, o.indexOf('=')), o.substring(o.indexOf('=') + 1));
        p.open(b.build());
        return p;
    }

    @Test
    void everyBuiltInKindHasADialect() {
        for (String k : DbProviders.kinds(null)) assertThat(StoreDialect.of(DbProviders.create(k))).as(k).isNotNull();
        DbProvider other = new DbProvider() {
            @Override public String kind() { return "kv-test"; }
            @Override public void open(DbConfig config) { }
            @Override public DbResult query(DbQuery query) { return null; }
            @Override public long execute(DbQuery q) { return 0; }
            @Override public String describe() { return "kv-test"; }
            @Override public void close() { }
        };
        assertThatThrownBy(() -> StoreDialect.of(other)).hasMessageContaining("'kv-test' provider has no write dialect").hasMessageContaining("valkey");
    }

    @Test
    void tableSpecsAcceptRedisKeysAndIndexNames() {
        assertThat(TableSpec.parseList("user:1, {u1}:cart, orders-2024, 2fa, shop.orders(id)")).extracting(t -> t.table)
                .containsExactly("user:1", "{u1}:cart", "orders-2024", "2fa", "shop.orders");
        assertThat(DiffExpect.parse("inserted user:1 1, deleted orders-2024 >= 0").items()).extracting(i -> i.table).containsExactly("user:1", "orders-2024");
        assertThat(DbStepSpec.parse("seed kv f.json into user:1").into).isEqualTo("user:1");
        assertThatThrownBy(() -> TableSpec.parseList("orders; drop table x")).hasMessageContaining("can't read table");
        assertThatThrownBy(() -> TableSpec.parseList("a b")).hasMessageContaining("can't read table");
    }

    // ---------------------------------------------------------------- Elasticsearch / OpenSearch

    @Test
    void elasticSeedsWithBulkRefreshesBeforeChecksAndDeletesById() throws Exception {
        Rec t = new Rec(r -> {
            String path = r.uri.getRawPath();
            if (path.endsWith("/_count")) return "{\"count\": 1}";
            if (path.endsWith("/_search")) return "{\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_index\":\"orders\",\"_id\":\"7\",\"_score\":1.0,\"_source\":{\"total\":3}}]}}";
            if (path.endsWith("/_bulk")) return "{\"errors\": false, \"items\": [{}]}";
            return "{}";
        });
        ElasticDbProvider p = open(new ElasticDbProvider(true, t), "allowWrites=true");
        ElasticDialect d = new ElasticDialect();
        d.insertAll(p, "orders", List.of(Map.of("_id", 1, "customer", "\"}\n{\"delete\":{\"_id\":\"9\"}}"), Map.of("total", 5)));
        HttpDbProvider.Request bulk = t.seen.get(0);
        assertThat(t.path(0)).isEqualTo("/orders/_bulk?refresh=true");
        String[] lines = bulk.bodyText().split("\n");
        assertThat(lines).hasSize(4);
        assertThat(JSON.readTree(lines[0]).at("/index/_id").asText()).isEqualTo("1");
        assertThat(JSON.readTree(lines[1]).get("customer").asText()).isEqualTo("\"}\n{\"delete\":{\"_id\":\"9\"}}");
        assertThat(JSON.readTree(lines[2]).at("/index").size()).isZero();   // no _id: the store picks one

        TableSnapshot s = d.snapshot(p, "orders", List.of());
        assertThat(t.path(1)).isEqualTo("/orders/_refresh");
        assertThat(t.path(2)).isEqualTo("/orders/_count");
        assertThat(JSON.readTree(t.seen.get(3).bodyText()).get("size").asInt()).isEqualTo(StoreDialect.MAX_SNAPSHOT_ROWS);
        assertThat(s.key()).containsExactly("_id");
        assertThat(s.rows()).containsExactly(Map.of("_id", "7", "total", 3));

        d.delete(p, "orders", s.key(), s.rows().get(0));
        assertThat(t.path(4)).isEqualTo("/orders/_bulk?refresh=true");
        assertThat(JSON.readTree(t.seen.get(4).bodyText().trim()).at("/delete/_id").asText()).isEqualTo("7");

        for (String bad : new String[] {"orders,users", "orde*", "_all", "Orders", "../x", "-x"}) {
            assertThatThrownBy(() -> d.snapshot(p, bad, List.of())).as(bad).isInstanceOf(DbException.class);
            assertThatThrownBy(() -> d.deleteAll(p, bad)).as(bad).isInstanceOf(DbException.class);
        }
        assertThatThrownBy(() -> d.snapshot(p, "orders", List.of("customer"))).hasMessageContaining("_id");
        assertThatThrownBy(() -> p.refresh("_all")).hasMessageContaining("one explicit index");
    }

    @Test
    void elasticMissingIndexIsAnEmptySnapshotAndWritesNeedAllowWrites() {
        Rec t = new Rec(r -> "{\"error\":{\"type\":\"index_not_found_exception\"},\"status\":404}");
        t.status = 404;
        ElasticDbProvider p = open(new ElasticDbProvider(false, t));
        assertThat(new ElasticDialect().snapshot(p, "fresh", null).rows()).isEmpty();
        t.status = 200;
        assertThatThrownBy(() -> new ElasticDialect().insert(p, "fresh", Map.of("a", 1))).hasMessageContaining("allowWrites=true");
        t.status = 500;
        assertThatThrownBy(() -> new ElasticDialect().snapshot(p, "fresh", null)).isInstanceOf(DbException.class)
                .hasMessageNotContaining("store-Secret-913");
    }

    // ---------------------------------------------------------------- ClickHouse

    @Test
    void clickhouseSeedsJsonEachRowAndDeletesWithASyncMutation() throws Exception {
        Rec t = new Rec(r -> {
            String body = r.bodyText();
            if (body.startsWith("SELECT * FROM events")) {
                return "{\"meta\":[{\"name\":\"id\",\"type\":\"UInt32\"},{\"name\":\"kind\",\"type\":\"String\"}],"
                        + "\"data\":[{\"id\":1,\"kind\":\"a\"},{\"id\":2,\"kind\":\"b\"}]}";
            }
            if (body.startsWith("SELECT * FROM hits")) {
                return "{\"meta\":[{\"name\":\"day\",\"type\":\"Date\"}],\"data\":[{\"day\":\"2026-11-23\"},{\"day\":\"2026-11-23\"}]}";
            }
            return "";
        }, Map.of("X-ClickHouse-Summary", List.of("{\"written_rows\":\"2\"}")));
        ClickHouseDbProvider p = open(new ClickHouseDbProvider(t), "allowWrites=true");
        ClickHouseDialect d = new ClickHouseDialect();
        d.insertAll(p, "events", List.of(Map.of("id", 1, "kind", "x'); DROP TABLE events; --"), Map.of("id", 2, "kind", "{gatf_p1:String}")));
        assertThat(t.path(0)).contains("query=INSERT INTO events FORMAT JSONEachRow");
        String[] rows = t.seen.get(0).bodyText().split("\n");
        assertThat(rows).hasSize(2);
        assertThat(JSON.readTree(rows[0]).get("kind").asText()).isEqualTo("x'); DROP TABLE events; --");
        assertThat(JSON.readTree(rows[1]).get("kind").asText()).isEqualTo("{gatf_p1:String}");

        assertThat(d.snapshot(p, "events", null).key()).isEmpty();   // a ClickHouse primary key is never assumed unique
        TableSnapshot s = d.snapshot(p, "events", List.of("ID"));
        assertThat(s.key()).containsExactly("id");
        d.delete(p, "events", s.key(), Map.of("id", 2, "kind", "b"));
        HttpDbProvider.Request del = t.seen.get(t.seen.size() - 1);
        assertThat(del.bodyText()).isEqualTo("ALTER TABLE events DELETE WHERE id = {gatf_p1:Int64}");
        assertThat(t.path(t.seen.size() - 1)).contains("mutations_sync=2").contains("param_gatf_p1=2");

        assertThatThrownBy(() -> d.snapshot(p, "hits", List.of("day"))).hasMessageContaining("not unique");
        assertThatThrownBy(() -> d.insert(p, "events; drop", Map.of("a", 1))).hasMessageContaining("not a plain ClickHouse identifier");
        assertThatThrownBy(() -> d.insert(p, "events", Map.of("a b", 1))).hasMessageContaining("not a plain ClickHouse identifier");
        assertThatThrownBy(() -> p.execute(DbQuery.of("TRUNCATE TABLE events").build(), Map.of("readonly", "0"))).hasMessageContaining("setting not allowed");
        ClickHouseDbProvider ro = open(new ClickHouseDbProvider(t));
        assertThatThrownBy(() -> ro.insertJsonEachRow("events", List.of(Map.of("id", 1)))).hasMessageContaining("allowWrites=true");
    }

    // ---------------------------------------------------------------- DynamoDB

    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void dynamoBatchesTwentyFiveTypesValuesAndFailsOnUnprocessedItems() throws Exception {
        String[] unprocessed = {"{}"};
        Rec t = new Rec(r -> {
            String op = r.headers.get("X-Amz-Target");
            if (op.endsWith("DescribeTable")) return "{\"Table\":{\"KeySchema\":[{\"AttributeName\":\"line\",\"KeyType\":\"RANGE\"},{\"AttributeName\":\"user\",\"KeyType\":\"HASH\"}]}}";
            if (op.endsWith("Scan")) return "{\"Items\":[{\"user\":{\"S\":\"a\"},\"line\":{\"N\":\"1\"},\"m\":{\"M\":{\"z\":{\"N\":\"1\"},\"a\":{\"S\":\"x\"}}}}]}";
            if (op.endsWith("BatchWriteItem")) return "{\"UnprocessedItems\":" + unprocessed[0] + "}";
            return "{}";
        });
        DynamoDbProvider p = new DynamoDbProvider(t, CLOCK, Map.of());
        p.open(DbConfig.builder("ddb").url("http://localhost:8000").user("AKIDEXAMPLE").password("ddb-Secret-1").option("region", "us-east-1")
                .option("allowWrites", "true").build());
        DynamoDialect d = new DynamoDialect();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) rows.add(Map.of("user", ":v0", "line", i, "ok", true, "tags", List.of("a", Map.of("n", 1.5)), "gone", false));
        d.insertAll(p, "carts", rows);
        assertThat(t.seen).hasSize(2);
        JsonNode first = JSON.readTree(t.seen.get(0).bodyText());
        assertThat(first.at("/RequestItems/carts").size()).isEqualTo(25);
        assertThat(JSON.readTree(t.seen.get(1).bodyText()).at("/RequestItems/carts").size()).isEqualTo(5);
        JsonNode item = first.at("/RequestItems/carts/0/PutRequest/Item");
        assertThat(item.at("/user/S").asText()).isEqualTo(":v0");   // a fixture value that looks like a bind stays a value
        assertThat(item.at("/line/N").asText()).isEqualTo("0");
        assertThat(item.at("/ok/BOOL").asBoolean()).isTrue();
        assertThat(item.at("/tags/L/1/M/n/N").asText()).isEqualTo("1.5");

        TableSnapshot s = d.snapshot(p, "carts", null);
        assertThat(s.key()).containsExactly("user", "line");
        assertThat(String.valueOf(s.rows().get(0).get("m"))).isEqualTo("{a=x, z=1}");   // nested maps in key order

        d.delete(p, "carts", s.key(), s.rows().get(0));
        JsonNode del = JSON.readTree(t.seen.get(t.seen.size() - 1).bodyText());
        assertThat(del.get("TableName").asText()).isEqualTo("carts");
        assertThat(del.at("/Key/user/S").asText()).isEqualTo("a");
        assertThat(del.at("/Key/line/N").asText()).isEqualTo("1");

        unprocessed[0] = "{\"carts\":[{\"PutRequest\":{}}]}";
        assertThatThrownBy(() -> d.insert(p, "carts", Map.of("user", "u", "line", 1))).hasMessageContaining("not processed");
        assertThatThrownBy(() -> d.insert(p, "c", Map.of("user", "u"))).hasMessageContaining("not a DynamoDB table name");
    }

    @Test
    void dynamoSetsAndBinaryKeepTheirTypeThroughARestore() throws Exception {
        Rec t = new Rec(r -> {
            String op = r.headers.get("X-Amz-Target");
            if (op.endsWith("DescribeTable")) return "{\"Table\":{\"KeySchema\":[{\"AttributeName\":\"id\",\"KeyType\":\"HASH\"}]}}";
            if (op.endsWith("Scan")) return "{\"Items\":[{\"id\":{\"B\":\"AAE=\"},\"tags\":{\"SS\":[\"b\",\"a\"]},"
                    + "\"ns\":{\"NS\":[\"10\",\"9\"]},\"m\":{\"M\":{\"bs\":{\"BS\":[\"AQ==\"]}}}}]}";
            return "{}";
        });
        DynamoDbProvider p = new DynamoDbProvider(t, CLOCK, Map.of());
        p.open(DbConfig.builder("ddb").url("http://localhost:8000").user("AKIDEXAMPLE").password("ddb-Secret-1").option("region", "us-east-1")
                .option("allowWrites", "true").build());
        DynamoDialect d = new DynamoDialect();
        TableSnapshot s = d.snapshot(p, "blobs", null);
        Map<String, Object> row = s.rows().get(0);
        assertThat(String.valueOf(row.get("tags"))).isEqualTo("{\"SS\":[\"a\",\"b\"]}");   // set order is not significant
        assertThat(String.valueOf(row.get("ns"))).isEqualTo("{\"NS\":[\"9\",\"10\"]}");

        d.update(p, "blobs", s.key(), List.of("tags"), row);
        HttpDbProvider.Request put = t.seen.get(t.seen.size() - 1);
        JsonNode item = JSON.readTree(put.bodyText()).get("Item");
        assertThat(item.at("/id/B").asText()).isEqualTo("AAE=");
        assertThat(item.at("/tags/SS").toString()).isEqualTo("[\"a\",\"b\"]");
        assertThat(item.at("/ns/NS").toString()).isEqualTo("[\"9\",\"10\"]");
        assertThat(item.at("/m/M/bs/BS").toString()).isEqualTo("[\"AQ==\"]");

        d.delete(p, "blobs", s.key(), row);   // a binary key is deleted by its B value
        assertThat(JSON.readTree(t.seen.get(t.seen.size() - 1).bodyText()).at("/Key/id/B").asText()).isEqualTo("AAE=");
    }

    // ---------------------------------------------------------------- Neo4j

    @Test
    void neo4jKeylessRestoreIsRefusedWhenNodesHaveRelationshipsOrOtherLabels() throws Exception {
        long[] counts = {3, 0};
        Rec t = new Rec(r -> {
            String b = r.bodyText();
            if (b.contains("count(r)")) return "{\"results\":[{\"columns\":[\"c\"],\"data\":[{\"row\":[" + counts[0] + "]}]}],\"errors\":[]}";
            if (b.contains("size(labels(n))")) return "{\"results\":[{\"columns\":[\"c\"],\"data\":[{\"row\":[" + counts[1] + "]}]}],\"errors\":[]}";
            return "{\"results\":[{\"columns\":[],\"data\":[],\"stats\":{\"nodes_deleted\":1}}],\"errors\":[]}";
        });
        Neo4jDbProvider p = open(new Neo4jDbProvider(t), "allowWrites=true");
        Neo4jDialect d = new Neo4jDialect();
        assertThatThrownBy(() -> d.deleteAll(p, "Person")).hasMessageContaining("3 relationship(s)").hasMessageContaining("Person(id)");
        counts[0] = 0;
        counts[1] = 2;
        assertThatThrownBy(() -> d.deleteAll(p, "Person")).hasMessageContaining("other labels of 2 node(s)");
        assertThat(t.seen).noneMatch(r -> r.bodyText().contains("DETACH DELETE"));
        counts[1] = 0;
        d.deleteAll(p, "Person");
        assertThat(t.seen.get(t.seen.size() - 1).bodyText()).contains("MATCH (n:`Person`) DETACH DELETE n");
    }

    @Test
    void neo4jWritesOnlyThroughTheFixturePath() throws Exception {
        Rec t = new Rec(r -> r.bodyText().contains("properties(n)")
                ? "{\"results\":[{\"columns\":[\"n\"],\"data\":[{\"row\":[{\"id\":1,\"name\":\"Ann\"}]}]}],\"errors\":[]}"
                : "{\"results\":[{\"columns\":[],\"data\":[],\"stats\":{\"nodes_created\":2,\"nodes_deleted\":0}}],\"errors\":[]}");
        Neo4jDbProvider p = open(new Neo4jDbProvider(t), "allowWrites=true");
        Neo4jDialect d = new Neo4jDialect();
        d.insertAll(p, "Person", List.of(Map.of("id", 1, "name", "x' }) DETACH DELETE n //"), Map.of("id", 2)));
        HttpDbProvider.Request w = t.seen.get(0);
        assertThat(w.headers).containsEntry("access-mode", "WRITE");
        JsonNode st = JSON.readTree(w.bodyText()).at("/statements/0");
        assertThat(st.get("statement").asText()).isEqualTo("UNWIND $rows AS r CREATE (n:`Person`) SET n = r");
        assertThat(st.at("/parameters/rows/0/name").asText()).isEqualTo("x' }) DETACH DELETE n //");

        TableSnapshot s = d.snapshot(p, "Person", List.of("id"));
        assertThat(t.seen.get(1).headers).containsEntry("access-mode", "READ");
        assertThat(s.rows()).containsExactly(Map.of("id", 1, "name", "Ann"));
        d.delete(p, "Person", s.key(), s.rows().get(0));
        assertThat(JSON.readTree(t.seen.get(2).bodyText()).at("/statements/0/statement").asText())
                .isEqualTo("MATCH (n:`Person`) WHERE n.`id` = $k0 DETACH DELETE n");
        d.update(p, "Person", s.key(), List.of("name"), s.rows().get(0));
        assertThat(JSON.readTree(t.seen.get(3).bodyText()).at("/statements/0/statement").asText())
                .isEqualTo("MERGE (n:`Person` {`id`: $k0}) SET n = $props");

        assertThatThrownBy(() -> d.insert(p, "Person`) DETACH DELETE (m", Map.of("id", 1))).hasMessageContaining("not a plain Neo4j name");
        assertThatThrownBy(() -> d.insert(p, "Person", Map.of("a`b", 1))).hasMessageContaining("not a plain Neo4j name");
        assertThatThrownBy(() -> p.execute(DbQuery.of("CREATE (n)").build())).hasMessageContaining("read-only");
        assertThatThrownBy(() -> p.query(DbQuery.of("CREATE (n)").build())).hasMessageContaining("read-only");
        Neo4jDbProvider ro = open(new Neo4jDbProvider(t));
        int before = t.seen.size();
        assertThatThrownBy(() -> d.insert(ro, "Person", Map.of("id", 1))).hasMessageContaining("allowWrites=true");
        assertThat(t.seen).hasSize(before);
    }

    // ---------------------------------------------------------------- Cassandra

    @Test
    void cassandraReadsTheKeyFromSystemSchemaAndBindsEveryValue() {
        CassandraDbProviderTest.FakeCql cql = new CassandraDbProviderTest.FakeCql();
        CassandraDbProvider p = new CassandraDbProvider(cfg -> cql);
        p.open(DbConfig.builder("c").url("localhost").option("keyspace", "Shop").build());
        CassandraDialect d = new CassandraDialect();
        cql.types = List.of("text", "int", "list<text>");
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("cart", "x'); DROP TABLE lines; --");
        row.put("line", 1);
        row.put("tags", List.of("a"));
        d.insert(p, "lines", row);
        assertThat(cql.requests.get(0).cql).isEqualTo("INSERT INTO lines (cart, line, tags) VALUES (?, ?, ?)");
        assertThat(cql.requests.get(0).values).containsExactly("x'); DROP TABLE lines; --", 1, List.of("a"));

        cql.types = List.of("text", "text");
        cql.columns = List.of("column_name", "kind", "position");
        cql.rows = List.of(List.of("line", "clustering", 0), List.of("cart", "partition_key", 0), List.of("sku", "regular", -1));
        assertThat(CassandraDialect.primaryKey(p, "lines")).containsExactly("cart", "line");
        assertThat(cql.requests.get(1).values).containsExactly("shop", "lines");

        cql.types = List.of("text", "int");
        d.delete(p, "lines", List.of("cart", "line"), Map.of("cart", "c1", "line", 2));
        assertThat(cql.requests.get(2).cql).isEqualTo("DELETE FROM lines WHERE cart = ? AND line = ?");
        d.deleteAll(p, "shop.lines");
        assertThat(cql.requests.get(3).cql).isEqualTo("TRUNCATE shop.lines");
        assertThatThrownBy(() -> d.insert(p, "lines; drop", Map.of("a", 1))).hasMessageContaining("not a plain CQL identifier");
        assertThatThrownBy(() -> d.delete(p, "lines", List.of("cart"), Map.of())).hasMessageContaining("is null");
        CassandraDbProvider noKs = new CassandraDbProvider(cfg -> cql);
        noKs.open(DbConfig.builder("c").url("localhost").build());
        assertThatThrownBy(() -> CassandraDialect.primaryKey(noKs, "lines")).hasMessageContaining("keyspace");
    }
}
