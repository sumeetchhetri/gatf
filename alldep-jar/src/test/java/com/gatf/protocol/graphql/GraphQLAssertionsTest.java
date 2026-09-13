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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** Δ164 R1: GraphQL responses, assertions, the query-shape parser and the schema check. */
class GraphQLAssertionsTest {

    static final String OK = "{\"data\":{\"user\":{\"id\":\"1\",\"name\":\"Alice\",\"age\":30,\"score\":1.50,\"roles\":[\"admin\",\"dev\"],\"boss\":null}}}";
    static final String ERR = "{\"data\":{\"user\":null},\"errors\":[{\"message\":\"Not found\",\"path\":[\"user\",0],\"extensions\":{\"code\":\"NOT_FOUND\"}},{\"message\":\"second\"}]}";

    static List<String> check(String body, boolean expectErrors, List<String> contains, String... data) {
        return GraphQLAssertions.check(GraphQLResponse.parse(body), expectErrors, contains, Arrays.asList(data));
    }

    @Test
    void http200WithErrorsFailsAndSurfacesEveryError() {
        List<String> f = check(ERR, false, null);
        assertEquals(1, f.size());
        assertEquals("GraphQL errors: Not found (at user.0, code NOT_FOUND); second", f.get(0));
    }

    @Test
    void expectedErrorsPassAndAMissingErrorFails() {
        assertTrue(check(ERR, true, null).isEmpty());
        assertTrue(check(ERR, false, Arrays.asList("Not found")).size() == 1);   // errorsContain implies expectErrors in the spec, not here
        assertTrue(check(ERR, true, Arrays.asList("Not found", "sec")).isEmpty());
        assertEquals(Arrays.asList("no GraphQL error message contains 'Forbidden'"), check(ERR, true, Arrays.asList("Forbidden")));
        assertEquals(Arrays.asList("expected GraphQL errors, got none"), check(OK, true, null));
        GraphQLSpec s = new GraphQLSpec();
        s.setErrorsContain(Arrays.asList("x"));
        assertTrue(s.isExpectErrors());
    }

    @Test
    void dataNodesAreRelativeToData() {
        assertTrue(check(OK, false, null, "user.name == Alice", "$.user.id == 1", "user.age == 30", "user.score == 1.5",
                "user.roles contains admin", "user.roles[1] == dev", "user.name != Bob", "user.name matches Al.*", "user.boss isnull",
                "user.nothing isnull", "user", "user.name notnull", "user.roles == [\"admin\",\"dev\"]", "[\"user\"].name == Alice").isEmpty());
        assertEquals(Arrays.asList("data.user.name is Alice, expected Bob"), check(OK, false, null, "user.name == Bob"));
        assertEquals(Arrays.asList("data.user.boss is null"), check(OK, false, null, "user.boss"));
        assertEquals(Arrays.asList("data.user.zip not found"), check(OK, false, null, "user.zip == 1"));
        assertEquals(Arrays.asList("data.user.roles [\"admin\",\"dev\"] has no element ops"), check(OK, false, null, "user.roles contains ops"));
        assertEquals(Arrays.asList("data.user.name: invalid regex ("), check(OK, false, null, "user.name matches ("));
        assertTrue(check(OK, false, null, "user.name is Alice").get(0).startsWith("dataNodes entry not understood"));
        assertEquals(Arrays.asList("data.user not found (response has no data)"), check("{\"data\":null}", false, null, "user"));
        // verifier minor 6: operators inside a JSONPath filter belong to the path
        String users = "{\"data\":{\"users\":[{\"id\":1,\"name\":\"Al ice\"},{\"id\":2,\"name\":\"Bob\"}]}}";
        assertTrue(check(users, false, null, "$.users[?(@.id == 1)].name contains Al ice", "users[?(@.name == 'Bob')].id contains 2",
                "$.users[?(@.id != 2)] notnull").isEmpty());
        assertEquals(Arrays.asList("data.users[?(@.id == 2)].name [\"Bob\"] has no element Al"),
                check(users, false, null, "users[?(@.id == 2)].name contains Al"));
        assertTrue(check(users, false, null, "users[?(@.id == 2)").get(0).startsWith("dataNodes entry not understood"));
    }

    @Test
    void responsesThatAreNotGraphQLFail() {
        assertEquals(Arrays.asList("not a GraphQL response: response is not JSON"), check("<html>", false, null));
        assertEquals(Arrays.asList("not a GraphQL response: response has neither data nor errors"), check("{\"x\":1}", false, null));
        assertEquals(Arrays.asList("not a GraphQL response: empty response body"), check("", true, null));
        assertTrue(check(OK, false, Collections.<String>emptyList()).isEmpty());
    }

    @Test
    void persistedQueryNotFoundIsRecognised() {
        assertTrue(GraphQLResponse.parse("{\"errors\":[{\"message\":\"PersistedQueryNotFound\"}]}").persistedQueryNotFound());
        assertTrue(GraphQLResponse.parse("{\"errors\":[{\"message\":\"x\",\"extensions\":{\"code\":\"PERSISTED_QUERY_NOT_FOUND\"}}]}").persistedQueryNotFound());
        assertFalse(GraphQLResponse.parse(ERR).persistedQueryNotFound());
        assertTrue(GraphQLResponse.parse("{\"errors\":[{\"message\":\"PersistedQueryNotSupported\"}]}").persistedQueryNotFound());
        assertFalse(GraphQLResponse.parse("{\"errors\":\"boom\"}").persistedQueryNotFound());
        assertEquals("boom", GraphQLResponse.parse("{\"errors\":\"boom\"}").errors.get(0).message);
    }

    @Test
    void queryShapeFindsTheOperationsRootFields() {
        GraphQLQueryShape.Operation op = GraphQLQueryShape.parse("# c { x }\nquery U($id: ID! = \"{\", $f: In = {a: [1, 2]}) @cached(ttl: 5) {\n"
                + "  me: user(id: $id) { ...F name(f: \"}\") }\n  ... on Query { viewer { login } }\n  ...Top @include(if: true)\n"
                + "  ... @skip(if: false) { __typename }\n  d: description(t: \"\"\"block } \\\"\"\" str\"\"\")\n}\n"
                + "fragment Top on Query { secret, viewer }\nfragment F on User { id }\nmutation M { createOrder(qty: -1.5e3) { id } }", "U");
        assertEquals("query", op.type);
        assertEquals("U", op.name);
        assertEquals(Arrays.asList("user", "viewer", "secret", "__typename", "description"), new java.util.ArrayList<String>(op.rootFields));
        GraphQLQueryShape.Operation m = GraphQLQueryShape.parse("query A { a } mutation M { createOrder { id } }", "M");
        assertEquals("mutation", m.type);
        assertEquals(Arrays.asList("createOrder"), new java.util.ArrayList<String>(m.rootFields));
        assertEquals("query", GraphQLQueryShape.parse("{ a }", null).type);
        assertEquals("subscription", GraphQLQueryShape.parse("subscription { onEvent { id } }", null).type);
    }

    @Test
    void queryShapeRejectsWhatItCannotRead() {
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("query A { a } query B { b }", null)).getMessage().contains("set operationName"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ a }", "B")).getMessage().contains("'B' not found"));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ a ", null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ a(x: \"open) }", null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ ...Missing }", null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("", null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ a } %", null));
        assertThrows(IllegalArgumentException.class, () -> GraphQLQueryShape.parse("{ a(x: \"\\", null));
        // a cycle of fragments does not loop
        assertEquals(Arrays.asList("a"), new java.util.ArrayList<String>(GraphQLQueryShape.parse("{ ...A } fragment A on Q { a ...B } fragment B on Q { ...A }", null).rootFields));
    }

    @Test
    void schemaCheckUsesOneIntrospectionPerEndpointAndRun() {
        GraphQLSchema.clear();
        AtomicInteger fetches = new AtomicInteger();
        Object run1 = new Object(), run2 = new Object();
        String intro = GraphQLFixture.introspection().toString();
        GraphQLSchema.Roots r = GraphQLSchema.roots(run1, "http://h/graphql", () -> { fetches.incrementAndGet(); return intro; });
        GraphQLSchema.roots(run1, "http://h/graphql", () -> { fetches.incrementAndGet(); return intro; });
        assertEquals(1, fetches.get());
        GraphQLSchema.roots(run1, "http://other/graphql", () -> { fetches.incrementAndGet(); return intro; });
        GraphQLSchema.roots(run2, "http://h/graphql", () -> { fetches.incrementAndGet(); return intro; });
        assertEquals(3, fetches.get());

        assertTrue(GraphQLSchema.check(GraphQLQueryShape.parse("{ user { id } __typename }", null), r).isEmpty());
        assertEquals(Arrays.asList("schemaCheck: field 'users' is not on the query type"),
                GraphQLSchema.check(GraphQLQueryShape.parse("{ users { id } }", null), r));
        assertEquals(Arrays.asList("schemaCheck: the schema has no subscription type"),
                GraphQLSchema.check(GraphQLQueryShape.parse("subscription { x }", null), r));
        GraphQLSchema.Roots refused = GraphQLSchema.roots(new Object(), "u", () -> "{\"errors\":[{\"message\":\"introspection is disabled\"}]}");
        assertTrue(GraphQLSchema.check(GraphQLQueryShape.parse("{ a }", null), refused).get(0).contains("introspection refused: introspection is disabled"));
        GraphQLSchema.Roots down = GraphQLSchema.roots(new Object(), "u", () -> { throw new IllegalStateException("ConnectException"); });
        assertTrue(GraphQLSchema.check(GraphQLQueryShape.parse("{ a }", null), down).get(0).contains("introspection request failed: ConnectException"));
        assertNull(GraphQLSchema.parseIntrospection(intro).error);
    }
}
