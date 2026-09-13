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
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/** Δ164: a parsed GraphQL response: {@code data}, {@code errors} (message, path, extensions.code). Pure. */
public final class GraphQLResponse {

    /** One entry of {@code errors}. */
    public static final class Error {
        public final String message;
        public final String path;
        public final String code;

        Error(String message, String path, String code) {
            this.message = message;
            this.path = path;
            this.code = code;
        }

        /** {@code message (at a.b.0, code X)}. */
        public String describe() {
            StringBuilder b = new StringBuilder(message == null ? "(no message)" : message);
            List<String> extra = new ArrayList<String>();
            if (path != null) extra.add("at " + path);
            if (code != null) extra.add("code " + code);
            if (!extra.isEmpty()) b.append(" (").append(String.join(", ", extra)).append(")");
            return b.toString();
        }
    }

    public final JsonNode root;
    public final JsonNode data;
    public final List<Error> errors;
    /** Why the body is not a GraphQL response, or null. */
    public final String invalid;

    private GraphQLResponse(JsonNode root, JsonNode data, List<Error> errors, String invalid) {
        this.root = root;
        this.data = data;
        this.errors = errors;
        this.invalid = invalid;
    }

    public static GraphQLResponse parse(String body) {
        if (body == null || body.trim().isEmpty()) return new GraphQLResponse(null, null, Collections.<Error>emptyList(), "empty response body");
        JsonNode root;
        try {
            root = GraphQLVariables.OM.readTree(body);
        } catch (Exception e) {
            return new GraphQLResponse(null, null, Collections.<Error>emptyList(), "response is not JSON");
        }
        if (root == null || !root.isObject()) return new GraphQLResponse(root, null, Collections.<Error>emptyList(), "response is not a JSON object");
        JsonNode data = root.get("data");
        JsonNode errs = root.get("errors");
        if (data == null && errs == null) return new GraphQLResponse(root, null, Collections.<Error>emptyList(), "response has neither data nor errors");
        List<Error> list = new ArrayList<Error>();
        if (errs != null && !errs.isNull()) {
            if (!errs.isArray()) {
                list.add(new Error(errs.isTextual() ? errs.asText() : errs.toString(), null, null));
            } else {
                for (JsonNode e : errs) {
                    String msg = e.isObject() ? (e.hasNonNull("message") ? e.get("message").asText() : null) : e.asText();
                    String path = null;
                    if (e.isObject() && e.get("path") != null && e.get("path").isArray()) {
                        List<String> p = new ArrayList<String>();
                        for (JsonNode s : e.get("path")) p.add(s.asText());
                        path = String.join(".", p);
                    }
                    String code = e.isObject() && e.path("extensions").hasNonNull("code") ? e.path("extensions").get("code").asText() : null;
                    list.add(new Error(msg, path, code));
                }
            }
        }
        return new GraphQLResponse(root, data == null || data.isNull() ? null : data, Collections.unmodifiableList(list), null);
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    /**
     * Apollo's answer to a hash it does not know ({@code PersistedQueryNotFound}), or a server without persisted
     * queries ({@code PersistedQueryNotSupported}): either way the client resends with the query.
     */
    public boolean persistedQueryNotFound() {
        for (Error e : errors) {
            if ("PERSISTED_QUERY_NOT_FOUND".equals(e.code) || "PersistedQueryNotFound".equals(e.message)
                    || "PERSISTED_QUERY_NOT_SUPPORTED".equals(e.code) || "PersistedQueryNotSupported".equals(e.message)) return true;
        }
        return false;
    }

    /** All errors, one per line, for the report. */
    public String describeErrors() {
        List<String> l = new ArrayList<String>();
        for (Error e : errors) l.add(e.describe());
        return String.join("\n", l);
    }
}
