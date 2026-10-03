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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.gatf.db.ClickHouseDbProvider;
import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DynamoDbProvider;
import com.gatf.db.ElasticDbProvider;
import com.gatf.db.Neo4jDbProvider;

/**
 * Δ200: the REST stores against real servers, one passing and one failing assertion each. Opt-in, CI only:
 * {@code mvn -B -Pdb-it -pl alldep-jar -am verify}; skipped without Docker. Plain {@code GenericContainer}s, so the
 * db-it profile needs no new module.
 */
@Testcontainers(disabledWithoutDocker = true)
class HttpStoresIT {

    @Container
    static final GenericContainer<?> ES = new GenericContainer<>("docker.elastic.co/elasticsearch/elasticsearch:8.15.3")
            .withEnv("discovery.type", "single-node").withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m").withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health?wait_for_status=yellow").forPort(9200).withStartupTimeout(Duration.ofMinutes(3)));

    @Container
    static final GenericContainer<?> OS = new GenericContainer<>("opensearchproject/opensearch:2.17.1")
            .withEnv("discovery.type", "single-node").withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true").withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m").withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health?wait_for_status=yellow").forPort(9200).withStartupTimeout(Duration.ofMinutes(3)));

    @Container
    static final GenericContainer<?> CH = new GenericContainer<>("clickhouse/clickhouse-server:24.8-alpine")
            .withEnv("CLICKHOUSE_USER", "gatf").withEnv("CLICKHOUSE_PASSWORD", "gatf-it-pass")
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1").withExposedPorts(8123)
            .waitingFor(Wait.forHttp("/ping").forPort(8123));

    @Container
    static final GenericContainer<?> DDB = new GenericContainer<>("amazon/dynamodb-local:2.5.3").withExposedPorts(8000)
            .waitingFor(Wait.forListeningPort());

    @Container
    static final GenericContainer<?> NEO = new GenericContainer<>("neo4j:5.24-community")
            .withEnv("NEO4J_AUTH", "neo4j/gatf-it-pass").withExposedPorts(7474)
            .waitingFor(Wait.forHttp("/").forPort(7474).withStartupTimeout(Duration.ofMinutes(3)));

    static String url(GenericContainer<?> c, int port) {
        return "http://" + c.getHost() + ":" + c.getMappedPort(port);
    }

    static <P extends DbProvider> P open(P p, DbConfig cfg) {
        p.open(cfg);
        return p;
    }

    private static void search(ElasticDbProvider p) {
        p.execute(DbQuery.of("PUT /orders/_doc/1?refresh=true {\"customer\":\":c\",\"status\":\"NEW\",\"total\":10}").named(Map.of("c", "acme")).build());
        p.execute(DbQuery.of("POST /_bulk?refresh=true\n{\"index\":{\"_index\":\"orders\",\"_id\":\"2\"}}\n{\"customer\":\"acme\",\"status\":\"PAID\",\"total\":5}\n").build());
        DbResult hits = p.query(DbQuery.of("{\"query\":{\"term\":{\"customer.keyword\":\":c\"}},\"sort\":[{\"total\":\"desc\"}]}")
                .target("orders").named(Map.of("c", "acme")).build());
        assertThat(hits.size()).isEqualTo(2);                                    // pass
        assertThat(hits.rows().get(0).get("status")).isNotEqualTo("PAID");      // the failing form: status == PAID is false
        assertThat(p.query(DbQuery.of("{\"query\":{\"term\":{\"customer.keyword\":\":c\"}}}").target("orders")
                .named(Map.of("c", "acme\"}},\"size\":0,\"x\":{\"")).build()).size()).isZero();
        assertThat(p.query(DbQuery.of("count").target("orders").build()).rows().get(0).get("count")).isEqualTo(2);
        assertThatThrownBy(() -> p.query(DbQuery.of("{\"query\":{\"nope\":{}}}").target("orders").build())).isInstanceOf(DbException.class);
    }

    @Test
    void elasticsearch() {
        ElasticDbProvider p = open(new ElasticDbProvider(), DbConfig.builder("es").url(url(ES, 9200)).option("allowWrites", "true").build());
        search(p);
        DbResult sql = p.query(DbQuery.of("SELECT status FROM orders WHERE customer = ? ORDER BY total").bind("acme").build());
        assertThat(sql.rows()).extracting(r -> r.get("status")).containsExactly("PAID", "NEW");
        p.close();
    }

    @Test
    void opensearch() {
        ElasticDbProvider p = open(new ElasticDbProvider(true), DbConfig.builder("os").url(url(OS, 9200)).option("allowWrites", "true").build());
        search(p);
        assertThat(p.query(DbQuery.of("SELECT status FROM orders").build()).size()).isEqualTo(2);
        p.close();
    }

    @Test
    void clickhouse() {
        ClickHouseDbProvider p = open(new ClickHouseDbProvider(), DbConfig.builder("ch").url(url(CH, 8123)).user("gatf").password("gatf-it-pass")
                .option("allowWrites", "true").build());
        p.execute(DbQuery.of("CREATE TABLE orders (id UInt64, customer String, status String) ENGINE = MergeTree ORDER BY id").build());
        assertThat(p.execute(DbQuery.of("INSERT INTO orders VALUES (?, :c, 'NEW'), (2, :c, 'PAID')").bind(1).named(Map.of("c", "acme")).build())).isEqualTo(2);
        DbResult r = p.query(DbQuery.of("SELECT id, status FROM orders WHERE customer = {c:String} ORDER BY id").named(Map.of("c", "acme")).build());
        assertThat(r.rows()).containsExactly(Map.of("id", 1, "status", "NEW"), Map.of("id", 2, "status", "PAID"));   // pass
        assertThat(p.query(DbQuery.of("SELECT count() AS n FROM orders WHERE customer = :c").named(Map.of("c", "' OR 1=1 --")).build())
                .rows().get(0).get("n")).isEqualTo(0);                                                       // the injection is data
        assertThatThrownBy(() -> p.query(DbQuery.of("SELECT nope FROM orders").build())).isInstanceOf(DbException.class);   // fail
        p.close();
    }

    @Test
    void dynamodb() {
        DynamoDbProvider p = open(new DynamoDbProvider(), DbConfig.builder("ddb").url(url(DDB, 8000)).user("local").password("local-secret")
                .option("region", "us-east-1").option("allowWrites", "true").build());
        p.execute(DbQuery.of("CreateTable {\"TableName\":\"orders\",\"BillingMode\":\"PAY_PER_REQUEST\","
                + "\"AttributeDefinitions\":[{\"AttributeName\":\"pk\",\"AttributeType\":\"S\"},{\"AttributeName\":\"sk\",\"AttributeType\":\"N\"}],"
                + "\"KeySchema\":[{\"AttributeName\":\"pk\",\"KeyType\":\"HASH\"},{\"AttributeName\":\"sk\",\"KeyType\":\"RANGE\"}]}").build());
        p.execute(DbQuery.of("PutItem {\"Item\":{\"pk\":{\"S\":\":pk\"},\"sk\":{\"N\":\"1\"},\"status\":{\"S\":\"NEW\"}}}").target("orders").named(Map.of("pk", "c#1")).build());
        p.execute(DbQuery.of("PutItem {\"Item\":{\"pk\":{\"S\":\"c#1\"},\"sk\":{\"N\":\"2\"},\"status\":{\"S\":\"PAID\"}}}").target("orders").build());
        DbResult q = p.query(DbQuery.of("Query {\"KeyConditionExpression\":\"pk = :pk\"}").target("orders").named(Map.of("pk", "c#1")).build());
        assertThat(q.size()).isEqualTo(2);                                                                   // pass
        assertThat(p.query(DbQuery.of("GetItem {\"Key\":{\"pk\":{\"S\":\"c#1\"},\"sk\":{\"N\":\"1\"}}}").target("orders").build())
                .rows().get(0)).containsEntry("status", "NEW");
        assertThat(p.query(DbQuery.of("SELECT * FROM \"orders\" WHERE pk = ? AND sk = ?").bind("c#1", 2).build()).rows().get(0))
                .containsEntry("status", "PAID");
        assertThatThrownBy(() -> p.query(DbQuery.of("Scan {}").target("missing").build())).hasMessageContaining("ResourceNotFoundException");  // fail
        p.close();
    }

    @Test
    void neo4j() throws Exception {
        String auth = "Basic " + Base64.getEncoder().encodeToString("neo4j:gatf-it-pass".getBytes());
        HttpResponse<String> seed = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url(NEO, 7474) + "/db/neo4j/tx/commit"))
                .header("Authorization", auth).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"statements\":[{\"statement\":\"CREATE (:Person {name:'Ann', team:'core'}), (:Person {name:'Bob', team:'web'})\"}]}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(seed.body()).contains("\"errors\":[]");
        Neo4jDbProvider p = open(new Neo4jDbProvider(), DbConfig.builder("neo").url(url(NEO, 7474)).user("neo4j").password("gatf-it-pass").build());
        DbResult r = p.query(DbQuery.of("MATCH (n:Person) WHERE n.team = $team RETURN n.name AS name").named(Map.of("team", "core")).build());
        assertThat(r.toVarsByName(List.of("name"), List.of("name"))).containsExactly(Map.of("name", "Ann"));    // pass
        assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n:Person) RETURN n.name AS name ORDER BY nope(").build()))
                .isInstanceOf(DbException.class);                                                           // fail
        assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n) DETACH DELETE n").build())).hasMessageContaining("read-only");
        p.close();
    }
}
