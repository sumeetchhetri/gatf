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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Δ164 test fixture: a small public-style GraphQL server on loopback (JDK HttpServer). Schema:
 * {@code Query { user(id: ID!): User, viewer: Viewer, secret: String }}, {@code Mutation { createOrder(qty: Int!): Order }},
 * {@code User { id name roles }}. It answers introspection, Apollo persisted queries, and errors the way Apollo does
 * (HTTP 200 + {@code errors}). It records every request so tests can check what was sent.
 */
public final class GraphQLFixture implements AutoCloseable {

    static final ObjectMapper OM = new ObjectMapper();

    public final HttpServer server;
    public final String url;
    public final AtomicInteger introspections = new AtomicInteger();
    public final List<JsonNode> bodies = new CopyOnWriteArrayList<JsonNode>();
    public final List<Map<String, List<String>>> headers = new CopyOnWriteArrayList<Map<String, List<String>>>();
    final Map<String, String> persisted = new ConcurrentHashMap<String, String>();
    /** Status to answer validation errors with (Apollo 3: 200; graphql-over-http: 400). */
    volatile int validationStatus = 200;
    volatile boolean introspectionDisabled;

    public GraphQLFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/graphql", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/graphql";
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            JsonNode req = OM.readTree(ex.getRequestBody().readAllBytes());
            bodies.add(req);
            headers.add(ex.getRequestHeaders());
            ObjectNode out = answer(req);
            int status = out.has("__status") ? out.remove("__status").asInt() : 200;
            byte[] b = out.toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
        } catch (Exception e) {
            byte[] b = ("{\"errors\":[{\"message\":\"bad request: " + e.getClass().getSimpleName() + "\"}]}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(400, b.length);
            ex.getResponseBody().write(b);
        } finally {
            ex.close();
        }
    }

    ObjectNode answer(JsonNode req) {
        String query = req.hasNonNull("query") ? req.get("query").asText() : null;
        JsonNode pq = req.path("extensions").path("persistedQuery");
        if (!pq.isMissingNode()) {
            String sha = pq.path("sha256Hash").asText();
            if (query == null) {
                query = persisted.get(sha);
                if (query == null) return error("PersistedQueryNotFound", "PERSISTED_QUERY_NOT_FOUND", 200);
            } else {
                if (!GraphQLBody.sha256Hex(query).equals(sha)) return error("provided sha does not match query", "BAD_USER_INPUT", 400);
                persisted.put(sha, query);
            }
        }
        if (query == null) return error("Must provide query string.", "BAD_REQUEST", 400);
        if (query.contains("__schema")) {
            introspections.incrementAndGet();
            if (introspectionDisabled) return error("GraphQL introspection is not allowed", "GRAPHQL_VALIDATION_FAILED", validationStatus);
            return introspection();
        }
        GraphQLQueryShape.Operation op;
        try {
            op = GraphQLQueryShape.parse(query, req.hasNonNull("operationName") ? req.get("operationName").asText() : null);
        } catch (IllegalArgumentException e) {
            return error("Syntax Error: " + e.getMessage(), "GRAPHQL_PARSE_FAILED", validationStatus);
        }
        if (query.contains("salary")) {
            return error("Cannot query field \"salary\" on type \"User\".", "GRAPHQL_VALIDATION_FAILED", validationStatus);
        }
        JsonNode vars = req.path("variables");
        ObjectNode data = OM.createObjectNode();
        ObjectNode out = OM.createObjectNode();
        for (String f : op.rootFields) {
            switch (op.type + "." + f) {
                case "query.user": {
                    String id = vars.path("id").isMissingNode() ? "1" : vars.path("id").asText();
                    ObjectNode u = data.putObject("user");
                    u.put("id", id);
                    u.put("name", id.equals("1") ? "Alice" : "Bob");
                    ArrayNode roles = u.putArray("roles");
                    roles.add("admin");
                    roles.add("dev");
                    break;
                }
                case "query.viewer":
                    data.putObject("viewer").put("login", "octocat");
                    break;
                case "query.secret":
                    data.putNull("secret");
                    ObjectNode err = out.putArray("errors").addObject();
                    err.put("message", "Not authorised to read secret");
                    err.putArray("path").add("secret");
                    err.putObject("extensions").put("code", "FORBIDDEN");
                    break;
                case "query.echo":   // a server that echoes its input in errors (masking must catch it)
                    return error("rejected input " + vars, "BAD_USER_INPUT", 200);
                case "query.__typename":
                    data.put("__typename", "Query");
                    break;
                case "mutation.createOrder": {
                    JsonNode q = vars.path("qty");
                    if (!q.isInt()) return error("Variable \"$qty\" got invalid value " + q + "; Int cannot represent non-integer value", "BAD_USER_INPUT", validationStatus);
                    ObjectNode o = data.putObject("createOrder");
                    o.put("id", "o-" + q.asInt());
                    o.put("qty", q.asInt());
                    break;
                }
                default:
                    return error("Cannot query field \"" + f + "\" on type \"" + (op.type.equals("query") ? "Query" : "Mutation") + "\".",
                            "GRAPHQL_VALIDATION_FAILED", validationStatus);
            }
        }
        out.set("data", data);
        return out;
    }

    static ObjectNode introspection() {
        ObjectNode out = OM.createObjectNode();
        ObjectNode s = out.putObject("data").putObject("__schema");
        ObjectNode q = s.putObject("queryType");
        q.put("name", "Query");
        ArrayNode qf = q.putArray("fields");
        for (String f : new String[] { "user", "viewer", "secret" }) qf.addObject().put("name", f);
        ObjectNode m = s.putObject("mutationType");
        m.put("name", "Mutation");
        m.putArray("fields").addObject().put("name", "createOrder");
        s.putNull("subscriptionType");
        return out;
    }

    static ObjectNode error(String message, String code, int status) {
        ObjectNode out = OM.createObjectNode();
        ObjectNode e = out.putArray("errors").addObject();
        e.put("message", message);
        e.putObject("extensions").put("code", code);
        out.put("__status", status);
        return out;
    }
}
