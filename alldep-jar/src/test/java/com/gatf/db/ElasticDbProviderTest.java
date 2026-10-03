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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

/** Δ200 R2: Elasticsearch / OpenSearch through the JDK HttpClient against a fake store. */
public class ElasticDbProviderTest {

    static final String HITS = "{\"hits\":{\"total\":{\"value\":2,\"relation\":\"eq\"},\"hits\":["
            + "{\"_index\":\"orders\",\"_id\":\"1\",\"_score\":1.0,\"_source\":{\"customer\":\"acme\",\"status\":\"NEW\",\"address\":{\"city\":\"Pune\"}}},"
            + "{\"_index\":\"orders\",\"_id\":\"2\",\"_score\":0.5,\"_source\":{\"customer\":\"acme\",\"status\":\"PAID\"}}]}}";

    static ElasticDbProvider open(FakeHttpStore store, boolean openSearch, String... options) {
        DbConfig.Builder b = DbConfig.builder("es").url(store.url()).user("elastic").password("es-Secret-771");
        for (String o : options) {
            int eq = o.indexOf('=');
            b.option(o.substring(0, eq), o.substring(eq + 1));
        }
        ElasticDbProvider p = new ElasticDbProvider(openSearch);
        p.open(b.build());
        return p;
    }

    static JsonNode body(FakeHttpStore.Seen s) throws Exception {
        return HttpDbProvider.JSON.readTree(s.body);
    }

    @Test
    void dslSearchMapsHitsAndAPassingAndFailingAssertion() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, HITS));
             ElasticDbProvider p = open(store, false)) {
            DbResult r = p.query(DbQuery.of("{\"query\":{\"term\":{\"customer\":\":c\"}}}").target("orders")
                    .named(Map.of("c", "acme")).build());
            FakeHttpStore.Seen s = store.last();
            assertThat(s.method).isEqualTo("POST");
            assertThat(s.pathAndQuery).isEqualTo("/orders/_search");
            assertThat(s.headers.get("authorization")).startsWith("Basic ");
            assertThat(body(s).at("/query/term/customer").asText()).isEqualTo("acme");
            assertThat(r.columns()).startsWith("_id", "_index", "_score", "customer", "status");
            assertThat(r.size()).isEqualTo(2);
            // the assertion a Δ185 step makes: rows == 2 passes, status == PAID on row 1 fails
            assertThat(r.size() == 2).isTrue();
            assertThat("PAID".equals(r.rows().get(0).get("status"))).isFalse();
            assertThat(r.toVarsByName(List.of("address.city"), List.of("city")).get(0)).containsEntry("city", "Pune");
        }
    }

    @Test
    void boundInjectionValueStaysAJsonString() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "{\"hits\":{\"hits\":[]}}"));
             ElasticDbProvider p = open(store, false)) {
            String evil = "\"},\"script\":{\"source\":\"ctx._source.x=1\"},\"q\":{\"";
            p.query(DbQuery.of("{\"query\":{\"match\":{\"customer\":\":c\"}}}").target("orders").named(Map.of("c", evil)).build());
            JsonNode b = body(store.last());
            assertThat(b.at("/query/match/customer").asText()).isEqualTo(evil);
            assertThat(b.has("script")).isFalse();
            assertThatThrownBy(() -> p.query(DbQuery.of("{\"query\":{\"term\":{\"x\":\":missing\"}}}").target("orders").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining(":missing");
            assertThatThrownBy(() -> p.query(DbQuery.of("{\"query\":{}}").target("orders").bind("x").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("named binds");
        }
    }

    @Test
    void sizeZeroGivesTotalAndAggregationsCountGivesCount() {
        try (FakeHttpStore store = new FakeHttpStore(s -> s.pathAndQuery.endsWith("/_count")
                ? new FakeHttpStore.Reply(200, "{\"count\":7,\"_shards\":{}}")
                : new FakeHttpStore.Reply(200, "{\"hits\":{\"total\":{\"value\":7},\"hits\":[]},\"aggregations\":"
                        + "{\"revenue\":{\"value\":123.5},\"by_status\":{\"buckets\":[{\"key\":\"NEW\",\"doc_count\":3}]}}}"));
             ElasticDbProvider p = open(store, false)) {
            DbResult a = p.query(DbQuery.of("{\"size\":0,\"aggs\":{}}").target("orders").build());
            assertThat(a.size()).isEqualTo(1);
            assertThat(a.rows().get(0)).containsEntry("_total", 7).containsEntry("revenue", 123.5);
            assertThat(a.rows().get(0).get("by_status")).isInstanceOf(Map.class);
            DbResult c = p.query(DbQuery.of("count {\"query\":{\"term\":{\"status\":\":s\"}}}").target("orders").named(Map.of("s", "NEW")).build());
            assertThat(c.rows().get(0)).containsEntry("count", 7);
            assertThat(store.last().pathAndQuery).isEqualTo("/orders/_count");
            assertThat(p.query(DbQuery.of("count").target("orders").build()).rows().get(0)).containsEntry("count", 7);
        }
    }

    @Test
    void elasticsearchSqlBindsParamsAndFollowsTheCursor() throws Exception {
        int[] calls = {0};
        try (FakeHttpStore store = new FakeHttpStore(s -> {
                if (s.pathAndQuery.equals("/_sql/close")) return new FakeHttpStore.Reply(200, "{\"succeeded\":true}");
                calls[0]++;
                return calls[0] == 1
                        ? new FakeHttpStore.Reply(200, "{\"columns\":[{\"name\":\"id\",\"type\":\"long\"},{\"name\":\"status\",\"type\":\"keyword\"}],"
                                + "\"rows\":[[1,\"NEW\"]],\"cursor\":\"c1\"}")
                        : new FakeHttpStore.Reply(200, "{\"rows\":[[2,\"PAID\"]]}");
             });
             ElasticDbProvider p = open(store, false)) {
            DbResult r = p.query(DbQuery.of("SELECT id, status FROM orders WHERE customer = :c AND id > ?")
                    .bind(0).named(Map.of("c", "' OR 1=1 --")).build());
            assertThat(r.columns()).containsExactly("id", "status");
            assertThat(r.size()).isEqualTo(2);
            JsonNode first = body(store.seen.get(0));
            assertThat(store.seen.get(0).pathAndQuery).isEqualTo("/_sql?format=json");
            assertThat(first.path("query").asText()).isEqualTo("SELECT id, status FROM orders WHERE customer = ? AND id > ?");
            assertThat(first.path("params").get(0).asText()).isEqualTo("' OR 1=1 --");
            assertThat(first.path("params").get(1).asInt()).isZero();
            assertThat(body(store.seen.get(1)).path("cursor").asText()).isEqualTo("c1");
        }
    }

    @Test
    void sqlIsReadOnlyAndOpenSearchRefusesBindsRatherThanSplicing() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"schema\":[{\"name\":\"status\",\"type\":\"keyword\"}],\"datarows\":[[\"NEW\"]],\"total\":1,\"size\":1,\"status\":200}"));
             ElasticDbProvider os = open(store, true)) {
            assertThat(os.kind()).isEqualTo("opensearch");
            DbResult r = os.query(DbQuery.of("SELECT status FROM orders").build());
            assertThat(store.last().pathAndQuery).isEqualTo("/_plugins/_sql?format=jdbc");
            assertThat(r.rows()).containsExactly(Map.of("status", "NEW"));
            assertThatThrownBy(() -> os.query(DbQuery.of("SELECT status FROM orders WHERE c = :c").named(Map.of("c", "x")).build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("never spliced");
            assertThatThrownBy(() -> os.query(DbQuery.of("DELETE FROM orders").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("single read statement");
            int before = store.seen.size();
            assertThatThrownBy(() -> os.query(DbQuery.of("{}").target("../_cluster").build())).isInstanceOf(DbException.class);
            assertThatThrownBy(() -> os.query(DbQuery.of("{}").build())).hasMessageContaining("need an index");
            assertThat(store.seen).hasSize(before);
        }
    }

    @Test
    void httpErrorsFailWithAMaskedShortBody() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(400,
                "{\"error\":{\"type\":\"parsing_exception\",\"reason\":\"bad password=es-Secret-771 \"}}"));
             ElasticDbProvider p = open(store, false)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("{\"query\":{\"bogus\":{}}}").target("orders").build()))
                    .isInstanceOf(DbException.class)
                    .hasMessageContaining("HTTP 400").hasMessageContaining("parsing_exception")
                    .hasMessageNotContaining("es-Secret-771");
        }
    }

    @Test
    void writesNeedAllowWritesAndCountDocuments() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> {
                if (s.pathAndQuery.startsWith("/_bulk")) return new FakeHttpStore.Reply(200, "{\"errors\":false,\"items\":[{\"index\":{}},{\"index\":{}}]}");
                if (s.pathAndQuery.contains("_delete_by_query")) return new FakeHttpStore.Reply(200, "{\"deleted\":3}");
                return new FakeHttpStore.Reply(201, "{\"result\":\"created\"}");
             })) {
            try (ElasticDbProvider ro = open(store, false)) {
                assertThatThrownBy(() -> ro.execute(DbQuery.of("PUT /orders/_doc/1 {}").build()))
                        .isInstanceOf(DbException.class).hasMessageContaining("allowWrites=true");
            }
            assertThat(store.seen).isEmpty();
            try (ElasticDbProvider p = open(store, false, "allowWrites=true")) {
                assertThat(p.execute(DbQuery.of("PUT /orders/_doc/1?refresh=true {\"customer\":\":c\"}").named(Map.of("c", "acme")).build())).isEqualTo(1);
                assertThat(store.last().method).isEqualTo("PUT");
                assertThat(body(store.last()).path("customer").asText()).isEqualTo("acme");
                assertThat(p.execute(DbQuery.of("POST /_bulk\n{\"index\":{\"_index\":\"orders\",\"_id\":\"1\"}}\n{\"status\":\":s\"}\n")
                        .named(Map.of("s", "NEW")).build())).isEqualTo(2);
                assertThat(store.last().headers.get("content-type")).isEqualTo("application/x-ndjson");
                assertThat(store.last().body).endsWith("{\"status\":\"NEW\"}\n");
                assertThat(p.execute(DbQuery.of("POST /orders/_delete_by_query {\"query\":{\"match_all\":{}}}").build())).isEqualTo(3);
                assertThatThrownBy(() -> p.execute(DbQuery.of("DELETE /orders*").build())).hasMessageContaining("explicit index");
                assertThatThrownBy(() -> p.execute(DbQuery.of("DELETE /_all").build())).hasMessageContaining("explicit index");
                assertThatThrownBy(() -> p.execute(DbQuery.of("GET /orders/_doc/1").build())).hasMessageContaining("PUT|POST|DELETE");
                assertThatThrownBy(() -> p.execute(DbQuery.of("PUT http://evil/x {}").build())).hasMessageContaining("Invalid write path");
                assertThatThrownBy(() -> p.execute(DbQuery.of("PUT /orders/../x {}").build())).hasMessageContaining("Invalid write path");
                assertThatThrownBy(() -> p.execute(DbQuery.of("PUT /orders/_doc/1 {}").readOnly(true).build())).hasMessageContaining("Read-only");
            }
        }
    }

    @Test
    void apiKeyAndUrlUserInfoAuth() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "{\"count\":0}"))) {
            ElasticDbProvider k = new ElasticDbProvider();
            k.open(DbConfig.builder("es").url(store.url()).option("apiKey", "QXBpS2V5LXNlY3JldA==").build());
            k.query(DbQuery.of("count").target("orders").build());
            assertThat(store.last().headers.get("authorization")).isEqualTo("ApiKey QXBpS2V5LXNlY3JldA==");
            assertThat(k.describe()).doesNotContain("QXBpS2V5LXNlY3JldA==");
            k.close();
            ElasticDbProvider u = new ElasticDbProvider();
            u.open(DbConfig.builder("es").url(store.url().replace("http://", "http://bob:url-Pass-42@") + "/").build());
            u.query(DbQuery.of("count").target("orders").build());
            assertThat(store.last().pathAndQuery).isEqualTo("/orders/_count");
            assertThat(store.last().headers.get("authorization")).isEqualTo("Basic "
                    + java.util.Base64.getEncoder().encodeToString("bob:url-Pass-42".getBytes()));
            assertThat(u.describe()).contains("user=bob").doesNotContain("url-Pass-42");
            u.close();
            assertThatThrownBy(() -> u.query(DbQuery.of("count").target("orders").build())).hasMessageContaining("not open");
        }
    }

    @Test
    void badUrlsAreRefused() {
        assertThatThrownBy(() -> new ElasticDbProvider().open(DbConfig.builder("es").url("ftp://x").build()))
                .isInstanceOf(DbException.class).hasMessageContaining("http(s)");
        assertThatThrownBy(() -> new ElasticDbProvider().open(DbConfig.builder("es").url("http://x:9200/?pretty").build()))
                .isInstanceOf(DbException.class).hasMessageContaining("options");
    }

    @Test
    void exactTotalsAndWritePathsNeedOneExplicitIndex() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, "{\"hits\":{\"total\":{\"value\":12345},\"hits\":[]},\"result\":\"created\"}"));
             ElasticDbProvider p = open(store, false, "allowWrites=true")) {
            assertThat(p.query(DbQuery.of("{\"size\":0}").target("orders").build()).rows().get(0)).containsEntry("_total", 12345);
            assertThat(body(store.last()).path("track_total_hits").asBoolean()).isTrue();
            p.query(DbQuery.of("{\"track_total_hits\":false}").target("orders").build());
            assertThat(body(store.last()).path("track_total_hits").asBoolean()).isFalse();
            for (String bad : new String[] {"POST /*/_delete_by_query {}", "PUT /_cluster/settings {}", "PUT /a,b/_doc/1 {}",
                    "POST /_all/_update_by_query {}", "POST /_delete_by_query {}"}) {
                assertThatThrownBy(() -> p.execute(DbQuery.of(bad).build())).as(bad).hasMessageContaining("explicit index");
            }
            assertThat(p.execute(DbQuery.of("PUT /_index_template/t {\"index_patterns\":[\"o*\"]}").build())).isEqualTo(1);
        }
    }
}
