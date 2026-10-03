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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Δ201: a SQL script (a fixture file) split into statements on top-level {@code ;}, with {@link SqlLexer}'s view of
 * literals and comments, so a {@code ;} inside {@code 'a;b'}, {@code $$...$$} or a comment never splits.
 * Statements that hold only comments are dropped.
 */
public final class SqlScript {

    private SqlScript() {
    }

    public static List<String> split(String script) {
        List<String> out = new ArrayList<>();
        if (script == null) return out;
        int n = script.length();
        int start = 0;
        int i = 0;
        while (i < n) {
            int j = SqlLexer.skipNonCode(script, i);
            if (j != i) { i = j; continue; }
            if (script.charAt(i) == ';') {
                add(out, script.substring(start, i));
                start = i + 1;
            }
            i++;
        }
        add(out, script.substring(Math.min(start, n)));
        return out;
    }

    private static void add(List<String> out, String stmt) {
        if (SqlKind.of(stmt) != SqlKind.EMPTY) out.add(stmt.trim());
    }

    /**
     * The table an {@code INSERT INTO <table>} / {@code REPLACE INTO} / {@code MERGE INTO} / {@code UPDATE <table>} /
     * {@code DELETE FROM <table>} / {@code TRUNCATE TABLE <table>} statement writes, as written (schema-qualified
     * names kept); null for anything else or a quoted name (list those tables explicitly).
     */
    public static String writeTarget(String stmt) {
        if (stmt == null) return null;
        List<String> words = new ArrayList<>(3);
        int n = stmt.length();
        int i = 0;
        while (i < n && words.size() < 3) {
            int j = SqlLexer.skipNonCode(stmt, i);
            if (j != i) {
                if (words.size() == 2) return null;   // a quoted identifier: don't guess
                i = j;
                continue;
            }
            char c = stmt.charAt(i);
            if (SqlLexer.isIdentStart(c)) {
                int k = i;
                while (k < n && (SqlLexer.isIdentPart(stmt.charAt(k)) || stmt.charAt(k) == '.')) k++;
                words.add(stmt.substring(i, k));
                i = k;
                continue;
            }
            if (Character.isWhitespace(c)) { i++; continue; }
            return null;
        }
        if (words.size() < 2) return null;
        String w0 = words.get(0).toLowerCase(Locale.ROOT);
        String w1 = words.get(1).toLowerCase(Locale.ROOT);
        if (w0.equals("update") && !w1.equals("only")) return words.get(1);
        if (words.size() < 3) return null;
        if ((w0.equals("insert") || w0.equals("replace") || w0.equals("merge") || w0.equals("upsert")) && w1.equals("into")) {
            return words.get(2);
        }
        if ((w0.equals("delete") && w1.equals("from")) || (w0.equals("truncate") && w1.equals("table"))) return words.get(2);
        return null;
    }

    /**
     * Δ201: the statement's code tokens in order, lower-cased: identifiers and keywords, plus {@code "("} for an
     * opening parenthesis; literals and comments are skipped. Used by the query console's function denylist.
     */
    public static List<String> codeWords(String sql) {
        List<String> out = new ArrayList<>();
        if (sql == null) return out;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) { i = j; continue; }
            char c = sql.charAt(i);
            if (SqlLexer.isIdentStart(c)) {
                int k = i;
                while (k < n && (SqlLexer.isIdentPart(sql.charAt(k)) || sql.charAt(k) == '$')) k++;
                out.add(sql.substring(i, k).toLowerCase(Locale.ROOT));
                i = k;
                continue;
            }
            if (c == '(') out.add("(");
            i++;
        }
        return out;
    }
}
