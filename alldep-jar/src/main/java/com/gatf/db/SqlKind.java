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

import java.util.Locale;
import java.util.Set;

/**
 * Δ184: what a SQL statement does, from its first keyword after comments, whitespace and opening parens.
 * Replaces the old {@code text.toLowerCase().startsWith("select ")} test, which missed {@code WITH}, leading
 * whitespace or comments, {@code SELECT\n}, {@code VALUES}, {@code SHOW} and {@code EXPLAIN}.
 *
 * <p>{@code WITH} is decided by the first top-level (paren depth 0) keyword after the CTE list, so
 * {@code WITH x AS (...) DELETE ...} is a write, not a query.
 */
public enum SqlKind {
    /** Returns rows and changes nothing: SELECT, WITH ... SELECT, VALUES, TABLE, SHOW, EXPLAIN, DESCRIBE. */
    QUERY,
    /** INSERT, UPDATE, DELETE, MERGE, UPSERT, REPLACE (and WITH ... one of them). */
    DML,
    /** CREATE, ALTER, DROP, TRUNCATE, RENAME, COMMENT, GRANT, REVOKE. */
    DDL,
    /** Anything else (CALL, EXEC, SET, BEGIN, a vendor command); runs, but is never treated as read-only. */
    OTHER,
    /** Only whitespace and comments. */
    EMPTY;

    private static final Set<String> QUERY_WORDS = Set.of("select", "values", "table", "show", "explain", "describe", "desc");
    private static final Set<String> DML_WORDS = Set.of("insert", "update", "delete", "merge", "upsert", "replace");
    private static final Set<String> DDL_WORDS = Set.of("create", "alter", "drop", "truncate", "rename", "comment", "grant", "revoke");

    public static SqlKind of(String sql) {
        if (sql == null) return EMPTY;
        String first = null;
        boolean with = false;
        int depth = 0;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) { i = j; continue; }
            char c = sql.charAt(i);
            if (c == '(') { depth++; i++; continue; }
            if (c == ')') { depth = Math.max(0, depth - 1); i++; continue; }
            if (SqlLexer.isIdentStart(c)) {
                int k = i;
                while (k < n && SqlLexer.isIdentPart(sql.charAt(k))) k++;
                String w = sql.substring(i, k).toLowerCase(Locale.ROOT);
                i = k;
                if (first == null) {
                    first = w;
                    if (!w.equals("with")) return classify(w);
                    with = true;
                    continue;
                }
                if (with && depth == 0) {
                    if (QUERY_WORDS.contains(w) || DML_WORDS.contains(w)) return classify(w);
                }
                continue;
            }
            i++;
        }
        if (first == null) return EMPTY;
        return with ? OTHER : classify(first);
    }

    private static final Set<String> WRITE_WORDS_ANYWHERE = Set.of("insert", "update", "delete", "merge", "upsert",
            "create", "alter", "drop", "truncate", "rename", "grant", "revoke", "into", "lock", "call", "exec", "execute", "copy");

    /** True when the text holds more than one statement (a top-level {@code ;} followed by more code). */
    public static boolean isMultiStatement(String sql) {
        if (sql == null) return false;
        int n = sql.length();
        int i = 0;
        boolean sawSemicolon = false;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) { i = j; continue; }
            char c = sql.charAt(i);
            if (c == ';') sawSemicolon = true;
            else if (sawSemicolon && !Character.isWhitespace(c)) return true;
            i++;
        }
        return false;
    }

    /**
     * Δ184 read-only check: a single {@link #QUERY} statement with no data-changing keyword at any depth (this refuses
     * {@code WITH d AS (DELETE ... RETURNING *) SELECT}, {@code SELECT * FROM OLD TABLE (DELETE ...)},
     * {@code SELECT ... INTO t2}, {@code SELECT ... FOR UPDATE}); {@code replace(...)} stays allowed, it is a string
     * function when nested. It can't see side effects inside functions, so the JDBC provider also runs read-only
     * statements in a read-only transaction that is rolled back.
     */
    public static boolean isReadOnlySafe(String sql) {
        if (of(sql) != QUERY || isMultiStatement(sql)) return false;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) { i = j; continue; }
            char c = sql.charAt(i);
            if (SqlLexer.isIdentStart(c)) {
                int k = i;
                while (k < n && SqlLexer.isIdentPart(sql.charAt(k))) k++;
                if (WRITE_WORDS_ANYWHERE.contains(sql.substring(i, k).toLowerCase(Locale.ROOT))) return false;
                i = k;
                continue;
            }
            i++;
        }
        return true;
    }

    private static SqlKind classify(String w) {
        if (QUERY_WORDS.contains(w)) return QUERY;
        if (DML_WORDS.contains(w)) return DML;
        if (DDL_WORDS.contains(w)) return DDL;
        return OTHER;
    }
}
