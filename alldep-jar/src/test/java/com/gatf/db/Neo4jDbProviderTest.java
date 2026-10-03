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

/** Δ200 R2: Neo4j over the HTTP transactional endpoint against a fake server. */
public class Neo4jDbProviderTest {

    static final String ROWS = "{\"results\":[{\"columns\":[\"name\",\"n\"],\"data\":["
            + "{\"row\":[\"Ann\",{\"name\":\"Ann\",\"age\":41}],\"meta\":[null,{\"id\":1,\"type\":\"node\"}]},"
            + "{\"row\":[\"Bob\",{\"name\":\"Bob\",\"age\":38}],\"meta\":[null,{\"id\":2,\"type\":\"node\"}]}]}],\"errors\":[]}";

    static Neo4jDbProvider open(FakeHttpStore store) {
        Neo4jDbProvider p = new Neo4jDbProvider();
        p.open(DbConfig.builder("graph").url(store.url()).user("neo4j").password("neo-Secret-55").option("database", "people").build());
        return p;
    }

    @Test
    void readBindsDollarParamsAndAPassingAndFailingAssertion() throws Exception {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, ROWS));
             Neo4jDbProvider p = open(store)) {
            String evil = "x'}) DETACH DELETE n //";
            DbResult r = p.query(DbQuery.of("MATCH (n:Person) WHERE n.team = $team AND n.age > $age RETURN n.name AS name, n")
                    .named(Map.of("team", evil, "age", 30, "Person", "ignored")).build());
            FakeHttpStore.Seen s = store.last();
            assertThat(s.pathAndQuery).isEqualTo("/db/people/tx/commit");
            assertThat(s.headers).containsEntry("access-mode", "READ");
            assertThat(s.headers.get("authorization")).startsWith("Basic ");
            JsonNode st = HttpDbProvider.JSON.readTree(s.body).path("statements").get(0);
            assertThat(st.path("statement").asText()).isEqualTo("MATCH (n:Person) WHERE n.team = $team AND n.age > $age RETURN n.name AS name, n");
            assertThat(st.path("parameters").path("team").asText()).isEqualTo(evil);
            assertThat(st.path("parameters").path("age").asInt()).isEqualTo(30);
            assertThat(st.path("parameters").has("Person")).isFalse();
            assertThat(r.columns()).containsExactly("name", "n");
            assertThat(r.toVarsByName(List.of("n.age"), List.of("age")).get(1)).containsEntry("age", "38");
            assertThat(r.size() == 2).isTrue();                          // passes
            assertThat("Bob".equals(r.rows().get(0).get("name"))).isFalse();   // fails
        }
    }

    @Test
    void writesAndPositionalBindsAreRefusedBeforeAnyRequest() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200, ROWS));
             Neo4jDbProvider p = open(store)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n) DETACH DELETE n").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("read-only");
            assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n) RETURN n").bind(1).build())).hasMessageContaining("positional");
            assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n {id: $id}) RETURN n").build())).hasMessageContaining("$id");
            assertThatThrownBy(() -> p.execute(DbQuery.of("CREATE (n)").build())).hasMessageContaining("read-only");
            assertThat(store.seen).isEmpty();
        }
    }

    @Test
    void cypherErrorsFailWithCodeAndMaskedMessage() {
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(200,
                "{\"results\":[],\"errors\":[{\"code\":\"Neo.ClientError.Statement.SyntaxError\",\"message\":\"Invalid input near password=neo-Secret-55\"}]}"));
             Neo4jDbProvider p = open(store)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("MATCH (n RETURN n").build()))
                    .isInstanceOf(DbException.class).hasMessageContaining("Neo.ClientError.Statement.SyntaxError")
                    .hasMessageNotContaining("neo-Secret-55");
        }
        try (FakeHttpStore store = new FakeHttpStore(s -> new FakeHttpStore.Reply(401, "{\"errors\":[{\"code\":\"Neo.ClientError.Security.Unauthorized\"}]}"));
             Neo4jDbProvider p = open(store)) {
            assertThatThrownBy(() -> p.query(DbQuery.of("RETURN 1").build())).hasMessageContaining("HTTP 401");
        }
    }

    @Test
    void databaseNameIsValidated() {
        assertThatThrownBy(() -> new Neo4jDbProvider().open(DbConfig.builder("g").url("http://localhost:7474").option("database", "../x").build()))
                .hasMessageContaining("invalid database name");
    }
}
