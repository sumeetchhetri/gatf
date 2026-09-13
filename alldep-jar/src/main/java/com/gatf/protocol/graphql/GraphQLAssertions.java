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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.fasterxml.jackson.databind.JsonNode;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;

/**
 * Δ164: GraphQL-aware assertions. A response with {@code errors} fails unless errors are expected (HTTP 200 included),
 * {@code errorsContain} texts must each match an error message, and {@code dataNodes} are JSONPath checks relative to
 * {@code data}. Returns the failures; empty means pass. Pure.
 */
public final class GraphQLAssertions {


    private GraphQLAssertions() {
    }

    /**
     * @param expectErrors  the case is a negative test
     * @param errorsContain texts each GraphQL error message list must contain (may be null)
     * @param dataNodes     resolved {@code dataNodes} entries (may be null)
     */
    public static List<String> check(GraphQLResponse r, boolean expectErrors, List<String> errorsContain, List<String> dataNodes) {
        List<String> out = new ArrayList<String>();
        if (r.invalid != null) {
            out.add("not a GraphQL response: " + r.invalid);
            return out;
        }
        if (r.hasErrors() && !expectErrors) {
            List<String> l = new ArrayList<String>();
            for (GraphQLResponse.Error e : r.errors) l.add(e.describe());
            out.add("GraphQL errors: " + String.join("; ", l));
        }
        if (expectErrors && !r.hasErrors()) out.add("expected GraphQL errors, got none");
        if (errorsContain != null) {
            for (String want : errorsContain) {
                if (want == null || want.isEmpty()) continue;
                boolean found = false;
                for (GraphQLResponse.Error e : r.errors) found |= e.message != null && e.message.contains(want);
                if (!found) out.add("no GraphQL error message contains '" + want + "'");
            }
        }
        if (dataNodes != null) {
            for (String n : dataNodes) {
                if (n == null || n.trim().isEmpty()) continue;
                String f = dataNode(r.data, n.trim());
                if (f != null) out.add(f);
            }
        }
        return out;
    }

    private static final String[] BINARY = { "==", "!=", "contains", "matches" };
    private static final String[] UNARY_OPS = { "isnull", "notnull" };

    /**
     * Splits an entry into {path, op, value}: the operator is the first one surrounded by whitespace outside brackets,
     * parentheses and quotes, so a JSONPath filter such as {@code $.users[?(@.id == 1)].name == Alice} keeps its
     * own {@code ==}. Null when the entry has no recognisable form.
     */
    static String[] split(String entry) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < entry.length(); i++) {
            char c = entry.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') quote = c;
            else if (c == '[' || c == '(') depth++;
            else if (c == ']' || c == ')') depth--;
            else if (depth == 0 && Character.isWhitespace(c)) {
                String path = entry.substring(0, i);
                String rest = entry.substring(i).trim();
                for (String op : BINARY) {
                    if (rest.startsWith(op) && rest.length() > op.length() && Character.isWhitespace(rest.charAt(op.length()))) {
                        return new String[] { path, op, rest.substring(op.length()).trim() };
                    }
                }
                for (String op : UNARY_OPS) if (rest.equals(op)) return new String[] { path, op, null };
                return null;
            }
        }
        return quote == 0 && depth == 0 ? new String[] { entry, "notnull", null } : null;
    }

    /** One {@code dataNodes} entry; null when it holds. */
    static String dataNode(JsonNode data, String entry) {
        String[] parts = split(entry);
        if (parts == null || parts[0].isEmpty()) {
            return "dataNodes entry not understood: " + entry + " (use: path, path == value, path != value, path contains value, path matches regex, path isnull, path notnull)";
        }
        String path = parts[0], op = parts[1], want = parts[2];
        String jp = toDataPath(path);
        boolean found = true;
        Object actual = null;
        if (data == null) {
            found = false;
        } else {
            try {
                actual = JsonPath.read(data.toString(), jp);
            } catch (PathNotFoundException e) {
                found = false;
            } catch (Exception e) {
                return "data." + path + ": invalid JSONPath (" + GraphQLVariables.firstLine(e.getMessage()) + ")";
            }
        }
        switch (op) {
            case "isnull":
                return !found || actual == null ? null : "data." + path + " is " + text(actual) + ", expected null";
            case "notnull":
                if (!found) return "data." + path + " not found" + (data == null ? " (response has no data)" : "");
                return actual == null ? "data." + path + " is null" : null;
            default:
                break;
        }
        if (!found) return "data." + path + " not found" + (data == null ? " (response has no data)" : "");
        switch (op) {
            case "==":
                return equal(actual, want) ? null : "data." + path + " is " + text(actual) + ", expected " + want;
            case "!=":
                return !equal(actual, want) ? null : "data." + path + " is " + want + ", expected a different value";
            case "contains":
                if (actual instanceof Collection) {
                    for (Object o : (Collection<?>) actual) if (equal(o, want)) return null;
                    return "data." + path + " " + text(actual) + " has no element " + want;
                }
                return text(actual).contains(want) ? null : "data." + path + " is " + text(actual) + ", expected it to contain " + want;
            default:   // matches
                try {
                    return Pattern.compile(want, Pattern.DOTALL).matcher(text(actual)).matches() ? null
                            : "data." + path + " is " + text(actual) + ", expected it to match " + want;
                } catch (PatternSyntaxException e) {
                    return "data." + path + ": invalid regex " + want;
                }
        }
    }

    /** {@code user.name} → {@code $.user.name}; {@code $…} and {@code [..]} paths are already relative to data. */
    static String toDataPath(String p) {
        if (p.equals("$") || p.startsWith("$.") || p.startsWith("$[")) return p;
        if (p.startsWith("[")) return "$" + p;
        if (p.startsWith(".")) return "$" + p;
        return "$." + p;
    }

    private static boolean equal(Object actual, String want) {
        if (actual instanceof Map || actual instanceof Collection) {
            try {
                JsonNode a = GraphQLVariables.OM.valueToTree(actual);
                return a.equals(GraphQLVariables.OM.readTree(want));
            } catch (Exception e) {
                return false;
            }
        }
        if (actual instanceof Number && want.matches("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?")) {
            return new java.math.BigDecimal(actual.toString()).compareTo(new java.math.BigDecimal(want)) == 0;
        }
        return text(actual).equals(want);
    }

    static String text(Object o) {
        if (o == null) return "null";
        if (o instanceof Map || o instanceof Collection) {
            try {
                return GraphQLVariables.OM.writeValueAsString(o);
            } catch (Exception e) {
                return String.valueOf(o);
            }
        }
        return String.valueOf(o);
    }
}
