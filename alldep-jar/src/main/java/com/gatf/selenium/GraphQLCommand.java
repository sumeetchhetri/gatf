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
package com.gatf.selenium;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Δ164: {@code graphql {url} {query|@file} [option ...]} — a GraphQL request from a script.
 * <p>
 * Options: {@code vars='{json}'}, {@code op=Name}, {@code header='Name: value'} (repeatable), {@code data='path == v'}
 * (repeatable), {@code errors-contain='text'} (repeatable), {@code expect-errors}, {@code persisted},
 * {@code hash=<sha256>}, {@code schema-check}, {@code save=var}. The query is never evaluated: `$` in it stays GraphQL
 * syntax; `${…}` is resolved in the URL, header values, each variable value and the expectations, at run time. The
 * query and variables reach the generated Java Base64-encoded inside {@code esc()}, so no character changes on the
 * way. Runtime: {@link com.gatf.protocol.graphql.GraphQLStep}.
 */
public class GraphQLCommand extends Command {

    String text;
    String url;
    String query;
    String vars = "";
    String op = "";
    String hash = "";
    String save;
    int flags;
    final List<String> headers = new ArrayList<String>();
    final List<String> data = new ArrayList<String>();
    final List<String> errorsContain = new ArrayList<String>();

    GraphQLCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        text = state.unsanitize(val.trim());
        String[] parts = val.trim().split("[\t ]+");
        if (parts.length < 2 || parts[0].isEmpty()) {
            throwParseError(cmdDetails, new RuntimeException("graphql needs a URL and a query: graphql {url} {query|@file} [options]"));
        }
        url = unSantizedUnQuoted(parts[0], state);
        query = unSantizedUnQuoted(parts[1], state);
        for (int i = 2; i < parts.length; i++) {
            String tok = state.unsanitize(parts[i]);
            int eq = tok.indexOf('=');
            String key = (eq < 0 ? tok : tok.substring(0, eq)).toLowerCase(java.util.Locale.ROOT);
            String v = eq < 0 ? null : unSantizedUnQuoted(tok.substring(eq + 1), state);
            switch (key) {
                case "expect-errors": flag(cmdDetails, key, v, com.gatf.protocol.graphql.GraphQLStep.EXPECT_ERRORS); break;
                case "persisted": flag(cmdDetails, key, v, com.gatf.protocol.graphql.GraphQLStep.PERSISTED); break;
                case "schema-check": flag(cmdDetails, key, v, com.gatf.protocol.graphql.GraphQLStep.SCHEMA_CHECK); break;
                case "vars": case "variables": vars = need(cmdDetails, key, v); break;
                case "op": case "operation": op = need(cmdDetails, key, v); break;
                case "hash": hash = need(cmdDetails, key, v); break;
                case "save": save = need(cmdDetails, key, v); break;
                case "header": headers.add(need(cmdDetails, key, v)); break;
                case "data": data.add(need(cmdDetails, key, v)); break;
                case "errors-contain": errorsContain.add(need(cmdDetails, key, v)); break;
                default:
                    throwParseError(cmdDetails, new RuntimeException("graphql: unknown option '" + tok + "' (vars=, op=, header=, data=, errors-contain=, expect-errors, persisted, hash=, schema-check, save=)"));
            }
        }
        if (save != null && !save.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throwParseError(cmdDetails, new RuntimeException("graphql: save= needs a variable name"));
        }
        for (String h : headers) {
            if (h.indexOf(':') <= 0) throwParseError(cmdDetails, new RuntimeException("graphql: header must be 'Name: value'"));
        }
        if (!hash.isEmpty() && !hash.matches("(?i)[0-9a-f]{64}") && !hash.contains("$")) {
            throwParseError(cmdDetails, new RuntimeException("graphql: hash must be 64 hex digits (SHA-256)"));
        }
        if (!vars.isEmpty()) {
            try {
                com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(vars);
                if (n == null || !n.isObject()) throw new IllegalArgumentException("not a JSON object");
            } catch (Exception e) {
                throwParseError(cmdDetails, new RuntimeException("graphql: vars must be a JSON object (" + String.valueOf(e.getMessage()).split("\n")[0] + ")"));
            }
        }
        if (!query.startsWith("@")) {
            try {
                com.gatf.protocol.graphql.GraphQLQueryShape.parse(query, op.isEmpty() ? null : op);
            } catch (IllegalArgumentException e) {
                throwParseError(cmdDetails, new RuntimeException("graphql: the query does not parse: " + e.getMessage()));
            }
        }
    }

    private void flag(Object[] cmdDetails, String key, String v, int bit) {
        if (v != null) throwParseError(cmdDetails, new RuntimeException("graphql: " + key + " takes no value"));
        flags |= bit;
    }

    private String need(Object[] cmdDetails, String key, String v) {
        if (v == null || v.isEmpty()) throwParseError(cmdDetails, new RuntimeException("graphql: " + key + "= needs a value"));
        return v;
    }

    String toCmd() {
        return "graphql " + text;
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String arr(List<String> l) {
        StringBuilder b = new StringBuilder("new String[] {");
        for (int i = 0; i < l.size(); i++) b.append(i == 0 ? "" : ", ").append('"').append(esc(l.get(i))).append('"');
        return b.append("}").toString();
    }

    String javacode() {
        String rv = state.varnamerandom();
        String lv = state.varnamerandom();
        StringBuilder b = new StringBuilder();
        b.append("Object ").append(rv).append(" = com.gatf.protocol.graphql.GraphQLStep.run(get___cxt___(), ").append(lv).append(" -> evaluate(")
                .append(lv).append("), \"")
                .append(esc(url)).append("\", \"").append(esc(b64(query))).append("\", \"").append(esc(vars.isEmpty() ? "" : b64(vars)))
                .append("\", \"").append(esc(op)).append("\", ").append(arr(headers)).append(", ").append(arr(data)).append(", ")
                .append(arr(errorsContain)).append(", \"").append(esc(hash)).append("\", ").append(flags).append(");\n");
        if (save != null) b.append("___add_var__(\"").append(esc(save)).append("\", ").append(rv).append(");\n");
        return b.toString();
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Send a GraphQL query or mutation (fails on GraphQL errors unless expected)",
            "\tgraphql {url} {query|@query-file} {vars='{json}'}? {op=Name}? {header='Name: value'}* {data='path == value'}* {errors-contain='text'}* {expect-errors}? {persisted}? {hash=sha256}? {schema-check}? {save=var}?",
            "Examples :-",
            "\tgraphql 'https://api.example.com/graphql' '{ viewer { login } }' header='Authorization: Bearer ${token}' data='viewer.login == octocat'",
            "\tgraphql 'https://api.example.com/graphql' 'query User($id: ID!) { user(id: $id) { name } }' vars='{\"id\": \"${userId}\"}' save=user",
            "\tgraphql 'https://api.example.com/graphql' '@queries/create-order.graphql' vars='{\"qty\": \"${qty}::int\"}' op=CreateOrder",
            "\tgraphql 'https://api.example.com/graphql' '{ secret }' expect-errors errors-contain='Not authorised'",
        };
    }
    /** Δ207: parse factory for `graphql` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new GraphQLCommand(cmd.substring(8).trim(), cmdDetails, state);
    }
}
