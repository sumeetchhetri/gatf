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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Δ164: just enough of a GraphQL document parser for the schema check: which operation runs (by
 * {@code operationName}), its type (query / mutation / subscription), and the root fields it selects, following
 * fragment spreads and inline fragments at the top level. Nested selections, arguments and directives are skipped.
 * Pure, no dependency (graphql-java is not needed for this).
 */
public final class GraphQLQueryShape {

    /** The selected operation. */
    public static final class Operation {
        public final String type;
        public final String name;
        public final Set<String> rootFields;

        Operation(String type, String name, Set<String> rootFields) {
            this.type = type;
            this.name = name;
            this.rootFields = rootFields;
        }
    }

    private final List<String> tokens;
    private int pos;

    private GraphQLQueryShape(List<String> tokens) {
        this.tokens = tokens;
    }

    /**
     * @param operationName the operation to pick when the document has several (may be null)
     * @throws IllegalArgumentException when the document does not parse or the operation is missing/ambiguous
     */
    public static Operation parse(String doc, String operationName) {
        GraphQLQueryShape p = new GraphQLQueryShape(lex(doc));
        Map<String, List<Object>> fragments = new HashMap<String, List<Object>>();
        List<Object[]> ops = new ArrayList<Object[]>();   // {type, name, selection}
        while (p.pos < p.tokens.size()) {
            String t = p.peek();
            if (t.equals("{")) {
                ops.add(new Object[] { "query", null, p.selectionSet() });
            } else if (t.equals("query") || t.equals("mutation") || t.equals("subscription")) {
                p.pos++;
                String name = null;
                if (isName(p.peek())) name = p.next();
                if (p.peek().equals("(")) p.skipBalanced("(", ")");
                p.skipDirectives();
                ops.add(new Object[] { t, name, p.selectionSet() });
            } else if (t.equals("fragment")) {
                p.pos++;
                String name = p.next();
                p.expect("on");
                p.next();
                p.skipDirectives();
                fragments.put(name, p.selectionSet());
            } else {
                throw new IllegalArgumentException("unexpected '" + t + "' in the query document");
            }
        }
        if (ops.isEmpty()) throw new IllegalArgumentException("the query document has no operation");
        Object[] op = null;
        if (operationName != null && !operationName.trim().isEmpty()) {
            for (Object[] o : ops) if (operationName.trim().equals(o[1])) op = o;
            if (op == null) throw new IllegalArgumentException("operation '" + operationName.trim() + "' not found in the query document");
        } else if (ops.size() == 1) {
            op = ops.get(0);
        } else {
            throw new IllegalArgumentException("the query document has " + ops.size() + " operations: set operationName");
        }
        @SuppressWarnings("unchecked")
        List<Object> sel = (List<Object>) op[2];
        Set<String> fields = new LinkedHashSet<String>();
        collect(sel, fragments, fields, new HashSet<String>());
        return new Operation((String) op[0], (String) op[1], fields);
    }

    /** Selection entries: a String field name, {@code "...Name"} for a spread, or a nested List for an inline fragment. */
    @SuppressWarnings("unchecked")
    private static void collect(List<Object> sel, Map<String, List<Object>> frags, Set<String> out, Set<String> seen) {
        for (Object o : sel) {
            if (o instanceof List) {
                collect((List<Object>) o, frags, out, seen);
            } else {
                String s = (String) o;
                if (s.startsWith("...")) {
                    String f = s.substring(3);
                    if (!seen.add(f)) continue;
                    List<Object> fs = frags.get(f);
                    if (fs == null) throw new IllegalArgumentException("fragment '" + f + "' is not defined");
                    collect(fs, frags, out, seen);
                } else {
                    out.add(s);
                }
            }
        }
    }

    private List<Object> selectionSet() {
        expect("{");
        List<Object> out = new ArrayList<Object>();
        while (!peek().equals("}")) {
            String t = next();
            if (t.equals("...")) {
                if (peek().equals("on") || peek().equals("{") || peek().equals("@")) {
                    if (peek().equals("on")) {
                        pos++;
                        next();
                    }
                    skipDirectives();
                    out.add(selectionSet());
                } else {
                    out.add("..." + next());
                    skipDirectives();
                }
                continue;
            }
            if (!isName(t)) throw new IllegalArgumentException("unexpected '" + t + "' in a selection set");
            String field = t;
            if (peek().equals(":")) {
                pos++;
                field = next();   // alias: field
                if (!isName(field)) throw new IllegalArgumentException("unexpected '" + field + "' after an alias");
            }
            if (peek().equals("(")) skipBalanced("(", ")");
            skipDirectives();
            if (peek().equals("{")) skipBalanced("{", "}");
            out.add(field);
        }
        pos++;
        return out;
    }

    private void skipDirectives() {
        while (pos < tokens.size() && peek().equals("@")) {
            pos++;
            next();
            if (peek().equals("(")) skipBalanced("(", ")");
        }
    }

    private void skipBalanced(String open, String close) {
        expect(open);
        int depth = 1;
        while (depth > 0) {
            String t = next();
            if (t.equals(open)) depth++;
            else if (t.equals(close)) depth--;
        }
    }

    private void expect(String t) {
        String n = next();
        if (!n.equals(t)) throw new IllegalArgumentException("expected '" + t + "' but found '" + n + "'");
    }

    private String peek() {
        return pos < tokens.size() ? tokens.get(pos) : "";
    }

    private String next() {
        if (pos >= tokens.size()) throw new IllegalArgumentException("unexpected end of the query document");
        return tokens.get(pos++);
    }

    private static boolean isName(String t) {
        return !t.isEmpty() && (Character.isLetter(t.charAt(0)) || t.charAt(0) == '_');
    }

    /** Tokens: names, punctuators, and placeholders for strings and numbers; comments and commas dropped. */
    static List<String> lex(String s) {
        List<String> out = new ArrayList<String>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == ',' || c == '﻿') {
                i++;
            } else if (c == '#') {
                while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
            } else if (s.startsWith("\"\"\"", i)) {
                int e = i + 3;
                while (e < n && !(s.startsWith("\"\"\"", e) && s.charAt(e - 1) != '\\')) e++;
                if (e >= n) throw new IllegalArgumentException("unterminated block string");
                out.add("\"s");
                i = e + 3;
            } else if (c == '"') {
                int e = i + 1;
                while (e < n && s.charAt(e) != '"') {
                    if (s.charAt(e) == '\n') throw new IllegalArgumentException("unterminated string");
                    if (s.charAt(e) == '\\') e++;
                    e++;
                }
                if (e >= n) throw new IllegalArgumentException("unterminated string");
                out.add("\"s");
                i = e + 1;
            } else if (s.startsWith("...", i)) {
                out.add("...");
                i += 3;
            } else if ("{}()[]:!$@=|&".indexOf(c) >= 0) {
                out.add(String.valueOf(c));
                i++;
            } else if (Character.isLetter(c) || c == '_') {
                int e = i + 1;
                while (e < n && (Character.isLetterOrDigit(s.charAt(e)) || s.charAt(e) == '_')) e++;
                out.add(s.substring(i, e));
                i = e;
            } else if (Character.isDigit(c) || c == '-') {
                int e = i + 1;
                while (e < n && (Character.isLetterOrDigit(s.charAt(e)) || s.charAt(e) == '.' || s.charAt(e) == '+' || s.charAt(e) == '-')) e++;
                out.add("0");
                i = e;
            } else {
                throw new IllegalArgumentException("unexpected character '" + c + "' in the query document");
            }
        }
        return out;
    }
}
