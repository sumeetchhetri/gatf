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
package com.gatf.db;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Δ200: a small Cypher scanner for the Neo4j provider. It skips string literals ({@code '...'}, {@code "..."} with
 * backslash escapes), {@code `quoted`} names and comments, then
 * <ul>
 * <li>{@link #params} lists the {@code $name} parameters, and</li>
 * <li>{@link #writeReason} names the first clause that could change the graph or the server.</li>
 * </ul>
 * The check fails closed: a keyword used as a label, property or map key is ignored ({@code n.set},
 * {@code :Delete}, <code>{set: 1}</code>), anything else that looks like a write is refused. It can't see inside
 * a procedure or function body, which is why only a short list of read-only procedures may be called. For a hard
 * guarantee, connect with a Neo4j user that has only the {@code reader} role.
 */
public final class CypherGuard {

    private static final Set<String> WRITE_WORDS = Set.of("create", "merge", "delete", "detach", "set", "remove", "drop",
            "load", "foreach", "alter", "grant", "deny", "revoke", "terminate", "rename", "insert", "deallocate",
            "reallocate");

    /** Admin commands that are only refused as the statement's first word ({@code start} is also a common variable). */
    private static final Set<String> LEADING_WRITE_WORDS = Set.of("start", "stop", "enable", "suspend", "dryrun");

    /** APOC namespaces whose functions only compute; any other {@code apoc.*} call (cypher.run*, periodic, create, ...) is refused. */
    private static final Set<String> APOC_READ = Set.of("apoc.text.", "apoc.coll.", "apoc.map.", "apoc.convert.",
            "apoc.date.", "apoc.temporal.", "apoc.math.", "apoc.number.", "apoc.agg.", "apoc.label.", "apoc.meta.cypher.type");

    /** Read-only procedures a query may CALL (anything else, including APOC, is refused). */
    private static final Set<String> READ_PROCEDURES = Set.of("db.labels", "db.relationshiptypes", "db.propertykeys",
            "db.schema.visualization", "db.schema.nodetypeproperties", "db.schema.reltypeproperties");

    private CypherGuard() {
    }

    /** The parameter names used as {@code $name} or {@code $`name`}, in order of first use. */
    public static Set<String> params(String cypher) {
        Set<String> out = new LinkedHashSet<>();
        int n = cypher.length();
        int i = 0;
        while (i < n) {
            int j = skip(cypher, i);
            if (j != i) { i = j; continue; }
            if (cypher.charAt(i) == '$' && i + 1 < n) {
                char d = cypher.charAt(i + 1);
                if (d == '`') {
                    int e = cypher.indexOf('`', i + 2);
                    if (e > 0) { out.add(cypher.substring(i + 2, e)); i = e + 1; continue; }
                } else if (Character.isLetterOrDigit(d) || d == '_') {
                    int k = i + 1;
                    while (k < n && (Character.isLetterOrDigit(cypher.charAt(k)) || cypher.charAt(k) == '_')) k++;
                    out.add(cypher.substring(i + 1, k));
                    i = k;
                    continue;
                }
            }
            i++;
        }
        return out;
    }

    /** Δ213: the write clauses a fixture statement may use (nodes only: no schema, admin, procedure or LOAD). */
    private static final Set<String> FIXTURE_WRITE_WORDS = Set.of("create", "merge", "delete", "detach", "set");

    /** Δ213: words after CREATE that make it a schema or admin command, refused even on the fixture path. */
    private static final Set<String> CREATE_ADMIN = Set.of("index", "constraint", "database", "composite", "alias", "user",
            "role", "server", "or", "text", "range", "point", "lookup", "fulltext", "btree", "vector");

    /** Null when the statement is read-only as far as the scanner can tell; else why it is refused. */
    public static String writeReason(String cypher) {
        return reason(cypher, false);
    }

    /**
     * Δ213: the check for the Neo4j <b>fixture-only</b> write path ({@code Neo4jDbProvider#fixtureWrite}): null when
     * the one statement only reads or uses {@code CREATE} / {@code MERGE} / {@code SET} / {@code DELETE} /
     * {@code DETACH DELETE} on nodes and relationships; else why it is refused. {@code CALL} (any procedure or
     * subquery), {@code LOAD CSV}, {@code FOREACH}, {@code REMOVE}, schema and admin commands and multiple
     * statements are still refused.
     */
    public static String fixtureWriteReason(String cypher) {
        return reason(cypher, true);
    }

    private static String reason(String cypher, boolean fixture) {
        int n = cypher.length();
        int i = 0;
        char prev = ' ';
        int statements = 0;
        boolean code = false;
        int wordIdx = 0;
        String firstWord = null;
        while (i < n) {
            int j = skip(cypher, i);
            if (j != i) {
                if (!isComment(cypher, i)) {
                    if (cypher.charAt(i) == '`') wordIdx++;   // a quoted name is a word (USE `db` STOP ...)
                    prev = 'x';
                    code = true;
                }
                i = j;
                continue;
            }
            char c = cypher.charAt(i);
            if (c == ';') {
                if (code) statements++;
                code = false;
                wordIdx = 0;
                firstWord = null;
                prev = c;
                i++;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int k = i;
                while (k < n && (Character.isLetterOrDigit(cypher.charAt(k)) || cypher.charAt(k) == '_')) k++;
                String w = cypher.substring(i, k).toLowerCase(Locale.ROOT);
                if (prev != '.' && k < n && cypher.charAt(k) == '.') {
                    // a qualified name: apoc.cypher.runFirstColumnSingle(...), gds.graph.drop(...)
                    int e = k;
                    while (e < n && (Character.isLetterOrDigit(cypher.charAt(e)) || cypher.charAt(e) == '_' || cypher.charAt(e) == '.')) e++;
                    String q = cypher.substring(i, e);
                    if (nextCode(cypher, e) == '(' && !callAllowed(q.toLowerCase(Locale.ROOT))) return q + "(...) may write";
                }
                boolean leading = wordIdx == 0 || "use".equals(firstWord) && wordIdx == 2;
                if (leading && LEADING_WRITE_WORDS.contains(w)) {
                    return w.toUpperCase(Locale.ROOT) + " is an administration command";
                }
                if (wordIdx == 0) firstWord = w;
                wordIdx++;
                boolean nameLike = prev == '.' || prev == ':' || prev == '$' || nextCode(cypher, k) == ':' && !w.equals("call");
                if (!nameLike) {
                    if (fixture && FIXTURE_WRITE_WORDS.contains(w)) {
                        if (w.equals("create")) {
                            String next = nextWord(cypher, k);
                            if (CREATE_ADMIN.contains(next)) return "CREATE " + next.toUpperCase(Locale.ROOT) + " is a schema or admin command";
                        }
                    } else if (WRITE_WORDS.contains(w)) {
                        return w.toUpperCase(Locale.ROOT) + " is a write clause";
                    }
                    if (fixture && w.equals("call")) return "CALL is not allowed in a fixture statement";
                    if (w.equals("call")) {
                        int p = skipSpace(cypher, k);
                        if (p < n && cypher.charAt(p) != '{' && cypher.charAt(p) != '(') {
                            int e = p;
                            while (e < n && (Character.isLetterOrDigit(cypher.charAt(e)) || cypher.charAt(e) == '_' || cypher.charAt(e) == '.')) e++;
                            String proc = cypher.substring(p, e).toLowerCase(Locale.ROOT);
                            if (!READ_PROCEDURES.contains(proc)) return "CALL " + cypher.substring(p, e) + " is not a known read-only procedure";
                        }
                    }
                }
                code = true;
                prev = 'x';
                i = k;
                continue;
            }
            if (!isSpace(c)) { prev = c; code = true; }
            i++;
        }
        if (code) statements++;
        if (statements > 1) return "more than one statement";
        if (statements == 0) return "empty statement";
        return null;
    }

    /** A qualified function or procedure name that may be called from a read. */
    static boolean callAllowed(String qualified) {
        if (READ_PROCEDURES.contains(qualified)) return true;
        if (qualified.startsWith("apoc.")) {
            for (String p : APOC_READ) if (qualified.startsWith(p)) return true;
            return false;
        }
        return !qualified.startsWith("gds.") && !qualified.startsWith("dbms.") && !qualified.startsWith("db.create")
                && !qualified.startsWith("db.index.fulltext.create") && !qualified.contains(".write");
    }

    private static boolean isComment(String s, int i) {
        return i + 1 < s.length() && s.charAt(i) == '/' && (s.charAt(i + 1) == '/' || s.charAt(i + 1) == '*');
    }

    /**
     * Δ213: whitespace as Cypher's lexer sees it, Unicode spaces (U+00A0, U+2007, U+202F, ...) and format characters
     * included, so a no-break space can't hide the word after CREATE from the guard.
     */
    static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u0085' || Character.getType(c) == Character.FORMAT;
    }

    private static int skipSpace(String s, int i) {
        int n = s.length();
        while (i < n) {
            int j = skip(s, i);
            if (j != i && isComment(s, i)) { i = j; continue; }
            if (!isSpace(s.charAt(i))) break;
            i++;
        }
        return i;
    }

    /** The next word (lower case) after {@code i}, skipping spaces and comments; "" when none. */
    private static String nextWord(String s, int i) {
        int p = skipSpace(s, i);
        int e = p;
        while (e < s.length() && (Character.isLetterOrDigit(s.charAt(e)) || s.charAt(e) == '_')) e++;
        return s.substring(p, e).toLowerCase(Locale.ROOT);
    }

    private static char nextCode(String s, int i) {
        int p = skipSpace(s, i);
        return p < s.length() ? s.charAt(p) : 0;
    }

    /** If a string, quoted name or comment starts at {@code i}, the index past it; else {@code i}. */
    static int skip(String s, int i) {
        int n = s.length();
        char c = s.charAt(i);
        char d = i + 1 < n ? s.charAt(i + 1) : 0;
        if (c == '/' && d == '/') {
            int e = s.indexOf('\n', i);
            return e < 0 ? n : e;
        }
        if (c == '/' && d == '*') {
            int e = s.indexOf("*/", i + 2);
            return e < 0 ? n : e + 2;
        }
        if (c == '\'' || c == '"') {
            int j = i + 1;
            while (j < n) {
                char x = s.charAt(j);
                if (x == '\\') { j += 2; continue; }
                if (x == c) return j + 1;
                j++;
            }
            return n;
        }
        if (c == '`') {
            int j = i + 1;
            while (j < n) {
                if (s.charAt(j) == '`') {
                    if (j + 1 < n && s.charAt(j + 1) == '`') { j += 2; continue; }
                    return j + 1;
                }
                j++;
            }
            return n;
        }
        return i;
    }
}
