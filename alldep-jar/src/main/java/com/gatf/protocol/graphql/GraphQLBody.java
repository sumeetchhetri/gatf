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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ164: the GraphQL-over-HTTP POST body, {@code {"query", "operationName", "variables", "extensions"}}, built with
 * Jackson so no value is ever spliced into JSON text. Apollo automatic persisted queries put
 * {@code extensions.persistedQuery = {version: 1, sha256Hash}} in the body and omit the query on the first try.
 */
public final class GraphQLBody {

    private GraphQLBody() {
    }

    /** The two bodies of one request: {@code first} is sent first; {@code full} (with the query) is the APQ retry. */
    public static final class Bodies {
        public final String first;
        public final String full;
        public final ObjectNode variables;

        Bodies(String first, String full, ObjectNode variables) {
            this.first = first;
            this.full = full;
            this.variables = variables;
        }
    }

    /**
     * Builds both bodies for a spec. The query is used verbatim; only variable values pass through the templater.
     *
     * @throws IllegalArgumentException for a spec that cannot be sent (no query and no hash, bad variables, bad hash)
     */
    public static Bodies build(GraphQLSpec spec, UnaryOperator<String> templater) {
        String query = spec.getQuery();
        boolean hasQuery = query != null && !query.trim().isEmpty();
        String hash = spec.getPersistedQueryHash() == null ? null : spec.getPersistedQueryHash().trim();
        if (hash != null && hash.isEmpty()) hash = null;
        if (!hasQuery && hash == null) throw new IllegalArgumentException("graphql: a query (or a persistedQueryHash) is required");
        if (hash != null && !hash.matches("(?i)[0-9a-f]{64}")) throw new IllegalArgumentException("graphql: persistedQueryHash must be 64 hex digits (SHA-256)");
        ObjectNode vars = GraphQLVariables.render(spec.getVariables(), templater);
        String op = spec.getOperationName() == null || spec.getOperationName().trim().isEmpty() ? null : spec.getOperationName().trim();

        if (!spec.isPersisted()) {
            String b = body(query, op, vars, null);
            return new Bodies(b, b, vars);
        }
        String sha = hash != null ? hash.toLowerCase(Locale.ROOT) : sha256Hex(query);
        if (hash != null && hasQuery && !sha.equals(sha256Hex(query))) {
            throw new IllegalArgumentException("graphql: persistedQueryHash is not the SHA-256 of query (drop one of them)");
        }
        String first = body(null, op, vars, sha);
        String full = hasQuery ? body(query, op, vars, sha) : null;
        return new Bodies(first, full, vars);
    }

    static String body(String query, String op, ObjectNode vars, String sha) {
        ObjectNode b = GraphQLVariables.OM.createObjectNode();
        if (query != null) b.put("query", query);
        if (op != null) b.put("operationName", op);
        if (vars != null) b.set("variables", vars);
        if (sha != null) {
            ObjectNode pq = b.putObject("extensions").putObject("persistedQuery");
            pq.put("version", 1);
            pq.put("sha256Hash", sha);
        }
        return b.toString();
    }

    /** Lower-case hex SHA-256 of the query's UTF-8 bytes, as Apollo computes it. */
    public static String sha256Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(64);
            for (byte x : d) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
