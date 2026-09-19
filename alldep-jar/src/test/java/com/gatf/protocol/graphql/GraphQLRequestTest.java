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

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Δ164 R1: variables templated per value, the query never; bodies, persisted-query hashes, imports, masking. */
class GraphQLRequestTest {

    /** A stand-in for Velocity: ${name} from a map, everything else as written. */
    static UnaryOperator<String> vars(String... kv) {
        Map<String, String> m = new HashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return s -> {
            String out = s;
            for (Map.Entry<String, String> e : m.entrySet()) out = out.replace("${" + e.getKey() + "}", e.getValue());
            return out;
        };
    }

    static JsonNode json(String s) throws Exception {
        return GraphQLVariables.OM.readTree(s);
    }

    @Test
    void variableValuesAreTemplatedOneByOneAndStayStrings() {
        ObjectNode v = GraphQLVariables.render("{\"id\": \"${userId}\", \"f\": {\"tags\": [\"a-${t}\", 3]}, \"keep\": true}",
                vars("userId", "42", "t", "x"));
        assertEquals("42", v.get("id").asText());
        assertTrue(v.get("id").isTextual());
        assertEquals("a-x", v.get("f").get("tags").get(0).asText());
        assertEquals(3, v.get("f").get("tags").get(1).asInt());
        assertTrue(v.get("keep").booleanValue());
    }

    @Test
    void aResolvedValueCannotChangeTheRequestStructure() throws Exception {
        String evil = "1\", \"admin\": true, \"x\": \"";
        GraphQLSpec s = new GraphQLSpec();
        s.setQuery("query Q($id: ID!) { user(id: $id) { name } }");
        s.setVariables("{\"id\": \"${id}\"}");
        JsonNode body = json(GraphQLBody.build(s, vars("id", evil)).first);
        assertEquals(1, body.get("variables").size());
        assertEquals(evil, body.get("variables").get("id").asText());
        assertEquals(s.getQuery(), body.get("query").asText());
    }

    @Test
    void theQueryIsNeverTemplated() throws Exception {
        GraphQLSpec s = new GraphQLSpec();
        s.setQuery("query Q($id: ID!) { user(id: $id) { name } } # ${id} stays");
        s.setVariables("{\"id\": \"${id}\"}");
        int[] calls = { 0 };
        UnaryOperator<String> t = v -> {
            calls[0]++;
            assertFalse(v.contains("query"), "the templater saw the query: " + v);
            return v.replace("${id}", "7");
        };
        JsonNode body = json(GraphQLBody.build(s, t).first);
        assertEquals("query Q($id: ID!) { user(id: $id) { name } } # ${id} stays", body.get("query").asText());
        assertEquals("7", body.get("variables").get("id").asText());
        assertEquals(1, calls[0]);
    }

    @Test
    void castsTurnResolvedTextIntoJsonTypes() {
        ObjectNode v = GraphQLVariables.render("{\"n\": \"${n}::int\", \"p\": \"${p}::float\", \"b\": \"${b}::bool\", \"o\": \"${o}::json\", \"s\": \"x::string\", \"u\": \"a::b\"}",
                vars("n", "12", "p", "1.5", "b", "TRUE", "o", "{\"k\": [1]}"));
        assertTrue(v.get("n").isIntegralNumber());
        assertEquals(12, v.get("n").asInt());
        assertEquals(1.5, v.get("p").asDouble(), 0.0);
        assertTrue(v.get("b").booleanValue());
        assertEquals(1, v.get("o").get("k").get(0).asInt());
        assertEquals("x", v.get("s").asText());
        assertEquals("a::b", v.get("u").asText());   // not a known cast: left alone
    }

    @Test
    void aFailedCastNamesTheVariableNotTheValue() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GraphQLVariables.render("{\"auth\": {\"pin\": \"${pin}::int\"}}", vars("pin", "s3cr3t-value")));
        assertTrue(e.getMessage().contains("$.auth.pin"), e.getMessage());
        assertFalse(e.getMessage().contains("s3cr3t-value"), e.getMessage());
    }

    @Test
    void badVariablesAreReported() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GraphQLVariables.render("{\"a\":", null)).getMessage().contains("not valid JSON"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GraphQLVariables.render("[1]", null)).getMessage().contains("JSON object"));
        assertNull(GraphQLVariables.render("  ", null));
        assertNull(GraphQLVariables.render("null", null));
    }

    @Test
    void bodyHasOperationNameAndNoNulls() throws Exception {
        GraphQLSpec s = new GraphQLSpec();
        s.setQuery("{ viewer { login } }");
        GraphQLBody.Bodies b = GraphQLBody.build(s, null);
        assertEquals("{\"query\":\"{ viewer { login } }\"}", b.first);
        assertEquals(b.first, b.full);
        s.setOperationName(" V ");
        assertEquals("V", json(GraphQLBody.build(s, null).first).get("operationName").asText());
    }

    @Test
    void persistedQueriesSendTheHashFirstAndKeepTheFullBodyForTheRetry() throws Exception {
        GraphQLSpec s = new GraphQLSpec();
        s.setQuery("{ viewer { login } }");
        s.setPersisted(true);
        GraphQLBody.Bodies b = GraphQLBody.build(s, null);
        JsonNode first = json(b.first), full = json(b.full);
        assertFalse(first.has("query"));
        assertEquals(GraphQLBody.sha256Hex("{ viewer { login } }"), first.at("/extensions/persistedQuery/sha256Hash").asText());
        assertEquals(1, first.at("/extensions/persistedQuery/version").asInt());
        assertEquals("{ viewer { login } }", full.get("query").asText());
        assertEquals(first.at("/extensions/persistedQuery/sha256Hash"), full.at("/extensions/persistedQuery/sha256Hash"));
    }

    @Test
    void sha256MatchesTheStandardVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", GraphQLBody.sha256Hex("abc"));
    }

    @Test
    void anExplicitHashWorksWithoutAQueryButMustBeSha256() throws Exception {
        GraphQLSpec s = new GraphQLSpec();
        s.setPersistedQueryHash("ECF4EDB46DB40B5132295C0291D62FB65D6759A9EEDFA4D5D612DD5EC54A6B38");
        assertTrue(s.isPersisted());
        GraphQLBody.Bodies b = GraphQLBody.build(s, null);
        assertEquals("ecf4edb46db40b5132295c0291d62fb65d6759a9eedfa4d5d612dd5ec54a6b38", json(b.first).at("/extensions/persistedQuery/sha256Hash").asText());
        assertNull(b.full);
        GraphQLSpec both = new GraphQLSpec();   // verifier minor 5: a hash that is not the query's fails early
        both.setQuery("{ a }");
        both.setPersistedQueryHash(GraphQLBody.sha256Hex("{ b }"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GraphQLBody.build(both, null)).getMessage().contains("not the SHA-256 of query"));
        both.setPersistedQueryHash(GraphQLBody.sha256Hex("{ a }").toUpperCase());
        assertEquals(json(GraphQLBody.build(both, null).full).get("query").asText(), "{ a }");
        s.setPersistedQueryHash("abc");
        assertThrows(IllegalArgumentException.class, () -> GraphQLBody.build(s, null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLBody.build(new GraphQLSpec(), null));
    }

    @Test
    void blankSpecsAreNotGraphQLCases() {
        GraphQLSpec s = new GraphQLSpec();
        assertTrue(s.isBlank());
        s.setDataNodes(Arrays.asList("", " "));
        s.setExpectErrors(false);
        assertTrue(s.isBlank());
        s.setQuery("{ a }");
        assertFalse(s.isBlank());
        GraphQLSpec c = new GraphQLSpec(s);
        assertEquals("{ a }", c.getQuery());
    }

    @Test
    void postmanVariablesBecomeGatfVariables() {
        assertEquals("{\"id\": \"${uid}\", \"n\": \"${n}::json\", \"s\": \"pre-${x}-post\", \"q\": \"a\\\"${b}\"}",
                GraphQLImport.postmanVariables("{\"id\": \"{{uid}}\", \"n\": {{n}}, \"s\": \"pre-{{x}}-post\", \"q\": \"a\\\"{{b}}\"}"));
        GraphQLImport.Mapped m = GraphQLImport.postman("query { me(id: \"{{id}}\") { id } }", "{\"a\":1}");
        assertEquals("query { me(id: \"{{id}}\") { id } }", m.spec.getQuery());
        assertEquals(1, m.notes.size());
        assertTrue(m.notes.get(0).contains("kept as written"));
        GraphQLImport.Mapped bad = GraphQLImport.postman("{ a }", "{\"a\":");
        assertTrue(bad.notes.get(0).startsWith("variables:"));
        assertEquals("{\"a\":", bad.spec.getVariables());
    }

    @Test
    void credentialLikeVariablesAreMasked() {
        ObjectNode v = GraphQLVariables.render("{\"input\": {\"email\": \"a@b.c\", \"password\": \"hunter22\", \"apiKey\": \"k-\\\"1234\"}, \"token\": \"abc\"}", null);
        List<String> secrets = GraphQLVariables.sensitiveValues(v);
        assertEquals(Arrays.asList("hunter22", "k-\"1234"), secrets);   // "abc" is too short to mask safely
        String report = "{\"variables\":" + v + "} hunter22";
        String masked = GraphQLRedact.mask(report, secrets);
        assertFalse(masked.contains("hunter22"), masked);
        assertFalse(masked.contains("k-\\\"1234"), masked);
        assertTrue(masked.contains("a@b.c"));
        assertTrue(masked.contains(GraphQLRedact.MASK));
    }
}
