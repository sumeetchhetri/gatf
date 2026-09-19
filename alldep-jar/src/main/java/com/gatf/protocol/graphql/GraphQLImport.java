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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ164: imported GraphQL bodies (Postman {@code body.mode = graphql}) become the {@code graphql} request type. Postman
 * {@code {{var}}} in the variables JSON becomes {@code ${var}} (a quoted value stays a string; an unquoted one is sent
 * as JSON via {@code ::json}). The query is kept as written: {@code {{var}}} in it is reported, never converted, since
 * the query is never templated. Pure.
 */
public final class GraphQLImport {

    /** The spec, plus notes for the import report. */
    public static final class Mapped {
        public final GraphQLSpec spec;
        public final List<String> notes;

        Mapped(GraphQLSpec spec, List<String> notes) {
            this.spec = spec;
            this.notes = notes;
        }
    }

    private static final Pattern BARE_VAR = Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_.\\-]*)\\s*\\}\\}");

    private GraphQLImport() {
    }

    public static Mapped postman(String query, String variables) {
        List<String> notes = new ArrayList<String>();
        GraphQLSpec s = new GraphQLSpec();
        s.setQuery(query == null ? "" : query);
        if (query != null && BARE_VAR.matcher(query).find()) {
            notes.add("the query uses Postman {{variables}}: kept as written (GATF never templates a GraphQL query) — pass them as GraphQL variables");
        }
        String v = variables == null ? "" : variables.trim();
        if (!v.isEmpty()) {
            String conv = postmanVariables(v);
            try {
                GraphQLVariables.render(conv, null);
            } catch (IllegalArgumentException e) {
                notes.add("variables: " + e.getMessage() + " — kept as written; the case fails until they are fixed");
            }
            s.setVariables(conv);
        }
        return new Mapped(s, notes);
    }

    /**
     * {@code {{id}}} inside a JSON string → {@code ${id}} (stays a string); outside a string (a bare value such as
     * {@code {"n": {{n}}}}) → {@code "${n}::json"}, sent as the JSON value it resolves to.
     */
    static String postmanVariables(String v) {
        StringBuilder b = new StringBuilder();
        boolean inString = false;
        int i = 0;
        while (i < v.length()) {
            char c = v.charAt(i);
            if (c == '{' && v.startsWith("{{", i)) {
                Matcher m = BARE_VAR.matcher(v).region(i, v.length());
                if (m.lookingAt()) {
                    b.append(inString ? "${" + m.group(1) + "}" : "\"${" + m.group(1) + "}::json\"");
                    i = m.end();
                    continue;
                }
            }
            if (inString && c == '\\' && i + 1 < v.length()) {
                b.append(c).append(v.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '"') inString = !inString;
            b.append(c);
            i++;
        }
        return b.toString();
    }
}
