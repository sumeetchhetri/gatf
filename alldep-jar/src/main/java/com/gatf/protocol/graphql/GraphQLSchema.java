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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Δ164: the opt-in schema check. One introspection request per endpoint and run (the cache is keyed by the run's
 * context object, held weakly, so a new run introspects again); the selected operation's root fields must exist on
 * the root type. Only top-level fields are checked; the server still validates the rest and its errors are
 * surfaced by {@link GraphQLAssertions}.
 */
public final class GraphQLSchema {

    /** Root fields per operation type, or why introspection failed. */
    public static final class Roots {
        final Map<String, Set<String>> fields;
        final String error;

        Roots(Map<String, Set<String>> fields, String error) {
            this.fields = fields;
            this.error = error;
        }
    }

    /** Asks for the root types' fields only, deprecated ones included. */
    public static final String INTROSPECTION_QUERY = "query GatfIntrospectRoots { __schema {"
            + " queryType { name fields(includeDeprecated: true) { name } }"
            + " mutationType { name fields(includeDeprecated: true) { name } }"
            + " subscriptionType { name fields(includeDeprecated: true) { name } } } }";

    private static final Set<String> META = new LinkedHashSet<String>(java.util.Arrays.asList("__typename", "__schema", "__type"));

    private static final Map<Object, Map<String, Roots>> CACHE = Collections.synchronizedMap(new WeakHashMap<Object, Map<String, Roots>>());

    private GraphQLSchema() {
    }

    public static String introspectionBody() {
        return GraphQLBody.body(INTROSPECTION_QUERY, "GatfIntrospectRoots", null, null);
    }

    /** The cached roots for {@code url} in this run, fetched once with {@code fetch} (which returns the response body). */
    public static Roots roots(Object runKey, String url, Supplier<String> fetch) {
        Map<String, Roots> perRun;
        synchronized (CACHE) {
            perRun = CACHE.computeIfAbsent(runKey == null ? GraphQLSchema.class : runKey, k -> new ConcurrentHashMap<String, Roots>());
        }
        return perRun.computeIfAbsent(url, u -> {
            try {
                return parseIntrospection(fetch.get());
            } catch (RuntimeException e) {
                return new Roots(null, "introspection request failed: " + GraphQLVariables.firstLine(e.getMessage()));
            }
        });
    }

    static Roots parseIntrospection(String body) {
        GraphQLResponse r = GraphQLResponse.parse(body);
        if (r.invalid != null) return new Roots(null, "introspection: " + r.invalid);
        if (r.hasErrors()) return new Roots(null, "introspection refused: " + r.describeErrors().replace('\n', ';'));
        JsonNode s = r.data == null ? null : r.data.get("__schema");
        if (s == null || !s.isObject()) return new Roots(null, "introspection: no __schema in the response");
        Map<String, Set<String>> out = new HashMap<String, Set<String>>();
        String[][] kinds = { { "query", "queryType" }, { "mutation", "mutationType" }, { "subscription", "subscriptionType" } };
        for (String[] k : kinds) {
            JsonNode t = s.get(k[1]);
            if (t == null || t.isNull()) continue;
            Set<String> f = new LinkedHashSet<String>();
            for (JsonNode x : t.path("fields")) if (x.hasNonNull("name")) f.add(x.get("name").asText());
            out.put(k[0], f);
        }
        return new Roots(out, null);
    }

    /** Findings for the operation; empty when it fits the schema. */
    public static List<String> check(GraphQLQueryShape.Operation op, Roots roots) {
        List<String> out = new ArrayList<String>();
        if (roots.error != null) {
            out.add("schemaCheck: " + roots.error);
            return out;
        }
        Set<String> fields = roots.fields.get(op.type);
        if (fields == null) {
            out.add("schemaCheck: the schema has no " + op.type + " type");
            return out;
        }
        for (String f : op.rootFields) {
            if (META.contains(f)) continue;
            if (!fields.contains(f)) out.add("schemaCheck: field '" + f + "' is not on the " + op.type + " type");
        }
        return out;
    }

    /** Test hook: forget every cached schema. */
    static void clear() {
        CACHE.clear();
    }
}
