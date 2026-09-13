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
package com.gatf.protocol.graphql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ164 R2: the send path (schema check, persisted-query retry) and the seleasy step runtime against the fixture server. */
class GraphQLStepTest {

    GraphQLFixture fx;
    final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        fx = new GraphQLFixture();
        GraphQLSchema.clear();
    }

    @AfterEach
    void stop() {
        fx.close();
    }

    static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    Object run(String query, String vars, String op, String[] headers, String[] data, String[] contains, String hash, int flags) throws Exception {
        return GraphQLStep.run(null, client, GraphQLRequestTest.vars("uid", "2", "token", "tok-123456", "qty", "3"), fx.url, b64(query),
                vars == null ? "" : b64(vars), op, headers, data, contains, hash, flags);
    }

    @Test
    void aQueryPassesAndReturnsData() throws Exception {
        Object d = run("query U($id: ID!) { user(id: $id) { id name roles } }", "{\"id\": \"${uid}\"}", "U",
                new String[] { "Authorization: Bearer ${token}" }, new String[] { "user.name == Bob", "user.roles contains dev" }, new String[0], "", 0);
        assertEquals("Bob", ((Map<?, ?>) ((Map<?, ?>) d).get("user")).get("name"));
        assertEquals("Bearer tok-123456", fx.headers.get(0).get("Authorization").get(0));
        assertEquals("application/json", fx.headers.get(0).get("Content-type").get(0));
        assertEquals("U", fx.bodies.get(0).get("operationName").asText());
    }

    @Test
    void aSchemaViolatingQueryFailsWithTheServersError() {
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> run("{ user(id: \"1\") { salary } }", null, "", new String[0], new String[0], new String[0], "", 0));
        assertTrue(e.getMessage().contains("GraphQL errors: Cannot query field \"salary\" on type \"User\". (code GRAPHQL_VALIDATION_FAILED)"), e.getMessage());
        assertTrue(e.getMessage().contains("(HTTP 200)"), e.getMessage());
    }

    @Test
    void expectedErrorsPassAndTheirAbsenceFails() throws Exception {
        assertNull(((Map<?, ?>) run("{ secret }", null, "", null, null, new String[] { "Not authorised" }, "", 0)).get("secret"));
        run("{ secret }", null, "", null, null, null, "", GraphQLStep.EXPECT_ERRORS);
        RuntimeException e = assertThrows(RuntimeException.class, () -> run("{ viewer { login } }", null, "", null, null, null, "", GraphQLStep.EXPECT_ERRORS));
        assertTrue(e.getMessage().contains("expected GraphQL errors, got none"), e.getMessage());
    }

    @Test
    void typedVariablesReachTheServerAsNumbers() throws Exception {
        Object d = run("mutation C($qty: Int!) { createOrder(qty: $qty) { id } }", "{\"qty\": \"${qty}::int\"}", "", null, new String[] { "createOrder.id == o-3" }, null, "", 0);
        assertEquals("o-3", ((Map<?, ?>) ((Map<?, ?>) d).get("createOrder")).get("id"));
        assertTrue(fx.bodies.get(0).at("/variables/qty").isInt());
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> run("mutation C($qty: Int!) { createOrder(qty: $qty) { id } }", "{\"qty\": \"${qty}\"}", "", null, null, null, "", 0));
        assertTrue(e.getMessage().contains("Int cannot represent"), e.getMessage());
    }

    @Test
    void persistedQueriesRetryOnceWithTheQueryAndThenHitTheCache() throws Exception {
        run("{ viewer { login } }", null, "", null, new String[] { "viewer.login == octocat" }, null, "", GraphQLStep.PERSISTED);
        assertEquals(2, fx.bodies.size());
        assertFalse(fx.bodies.get(0).has("query"));
        assertTrue(fx.bodies.get(1).has("query"));
        run("{ viewer { login } }", null, "", null, null, null, "", GraphQLStep.PERSISTED);
        assertEquals(3, fx.bodies.size());   // known hash now: no retry
        assertFalse(fx.bodies.get(2).has("query"));
        String sha = GraphQLBody.sha256Hex("{ viewer { login } }");
        run("", null, "", null, null, null, sha, 0);   // a known hash alone
        RuntimeException e = assertThrows(RuntimeException.class, () -> run("", null, "", null, null, null, GraphQLBody.sha256Hex("other"), 0));
        assertTrue(e.getMessage().contains("PersistedQueryNotFound"), e.getMessage());
    }

    @Test
    void theSchemaCheckIntrospectsOncePerRunAndReportsUnknownRootFields() throws Exception {
        Object runKey = new Object();
        GraphQLStep.run(runKey, client, null, fx.url, b64("{ viewer { login } }"), "", "", null, null, null, "", GraphQLStep.SCHEMA_CHECK);
        GraphQLStep.run(runKey, client, null, fx.url, b64("{ user(id: \"1\") { id } }"), "", "", null, null, null, "", GraphQLStep.SCHEMA_CHECK);
        assertEquals(1, fx.introspections.get());
        RuntimeException e = assertThrows(RuntimeException.class, () -> GraphQLStep.run(runKey, client, null, fx.url, b64("{ users { id } }"),
                "", "", null, null, null, "", GraphQLStep.SCHEMA_CHECK));
        assertTrue(e.getMessage().contains("schemaCheck: field 'users' is not on the query type"), e.getMessage());
        assertTrue(e.getMessage().contains("Cannot query field \"users\""), e.getMessage());   // the server's own error too
        assertEquals(1, fx.introspections.get());
        fx.introspectionDisabled = true;
        RuntimeException off = assertThrows(RuntimeException.class, () -> GraphQLStep.run(new Object(), client, null, fx.url,
                b64("{ viewer { login } }"), "", "", null, null, null, "", GraphQLStep.SCHEMA_CHECK));
        assertTrue(off.getMessage().contains("introspection refused"), off.getMessage());
    }

    @Test
    void aQueryFileIsReadAndSecretsNeverReachTheError(@TempDir Path dir) throws Exception {
        Path q = dir.resolve("q.graphql");
        Files.write(q, "query L($password: String) { echo(p: $password) }".getBytes(StandardCharsets.UTF_8));
        RuntimeException e = assertThrows(RuntimeException.class, () -> GraphQLStep.run(null, client, GraphQLRequestTest.vars("pw", "hunter2-secret"), fx.url,
                b64("@" + q), b64("{\"password\": \"${pw}\"}"), "", new String[] { "X-Api-Key: ${pw}" }, null, null, "", 0));
        assertTrue(e.getMessage().contains("rejected input"), e.getMessage());
        assertTrue(e.getMessage().contains(GraphQLRedact.MASK), e.getMessage());
        assertFalse(e.getMessage().contains("hunter2-secret"), e.getMessage());
        assertEquals("hunter2-secret", fx.bodies.get(0).at("/variables/password").asText());   // sent, not reported
        assertThrows(IllegalArgumentException.class, () -> run("@" + dir.resolve("missing.graphql"), null, "", null, null, null, "", 0));
    }

    @Test
    void compressedBodiesAreRead() throws Exception {
        byte[] plain = "{\"errors\":[{\"message\":\"PersistedQueryNotFound\"}]}".getBytes(StandardCharsets.UTF_8);
        for (String enc : new String[] { "gzip", "deflate", "deflate-raw", "identity" }) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            java.io.OutputStream o = enc.equals("gzip") ? new java.util.zip.GZIPOutputStream(bo)
                    : enc.equals("deflate") ? new java.util.zip.DeflaterOutputStream(bo)
                    : enc.equals("deflate-raw") ? new java.util.zip.DeflaterOutputStream(bo, new java.util.zip.Deflater(9, true)) : bo;
            o.write(plain);
            o.close();
            byte[] body = bo.toByteArray();
            String header = enc.startsWith("deflate") ? "deflate" : enc;
            java.net.http.HttpResponse<byte[]> resp = fake(body, header);
            assertTrue(GraphQLResponse.parse(GraphQLHttp.bodyText(resp)).persistedQueryNotFound(), enc);
        }
    }

    @SuppressWarnings("unchecked")
    static java.net.http.HttpResponse<byte[]> fake(byte[] body, String encoding) {
        java.net.http.HttpHeaders h = java.net.http.HttpHeaders.of(java.util.Collections.singletonMap("Content-Encoding", java.util.Arrays.asList(encoding)), (a, b) -> true);
        return (java.net.http.HttpResponse<byte[]>) java.lang.reflect.Proxy.newProxyInstance(GraphQLStepTest.class.getClassLoader(),
                new Class<?>[] { java.net.http.HttpResponse.class }, (p, m, a) -> m.getName().equals("body") ? body : m.getName().equals("headers") ? h : null);
    }

    @Test
    void aServerThatIsNotGraphQLFailsWithItsStatus() {
        RuntimeException e = assertThrows(RuntimeException.class, () -> GraphQLStep.run(null, client, null, fx.url.replace("/graphql", "/nope"),
                b64("{ a }"), "", "", null, null, null, "", 0));
        assertTrue(e.getMessage().contains("HTTP 404"), e.getMessage());
        assertEquals("http://127.0.0.1:1/x", GraphQLStep.safeUrl("http://user:pw@127.0.0.1:1/x?key=secret"));
        List<String> none = GraphQLVariables.sensitiveValues(null);
        assertTrue(none.isEmpty());
    }
}
