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

/**
 * Δ184: a tiny SQL scanner shared by {@link SqlBinder} and {@link SqlKind}. It only knows where code ends and
 * literals/comments begin: {@code '...'} (with {@code ''}), {@code "..."}, {@code `...`}, {@code [...]} (SQL Server),
 * {@code E'..\'..'}, Postgres dollar quotes {@code $$...$$} / {@code $tag$...$tag$}, {@code -- ...} line comments
 * and {@code /* ... * /} block comments (nested, as Postgres allows). MySQL's {@code #} comment is not recognised,
 * because {@code #} is an operator in Postgres.
 */
final class SqlLexer {

    private SqlLexer() {
    }

    /**
     * If a literal, quoted identifier or comment starts at {@code i}, the index just past it; otherwise {@code i}.
     * An unterminated one runs to the end of the text.
     */
    static int skipNonCode(String s, int i) {
        int n = s.length();
        char c = s.charAt(i);
        char d = i + 1 < n ? s.charAt(i + 1) : 0;
        if (c == '-' && d == '-') return lineEnd(s, i);
        if (c == '/' && d == '*') {
            int depth = 0;
            int j = i;
            while (j < n) {
                if (j + 1 < n && s.charAt(j) == '/' && s.charAt(j + 1) == '*') { depth++; j += 2; continue; }
                if (j + 1 < n && s.charAt(j) == '*' && s.charAt(j + 1) == '/') { depth--; j += 2; if (depth == 0) return j; continue; }
                j++;
            }
            return n;
        }
        if ((c == 'E' || c == 'e') && d == '\'' && (i == 0 || !isIdentPart(s.charAt(i - 1)))) {
            return quoted(s, i + 1, '\'', true);
        }
        if (c == '\'') return quoted(s, i, '\'', false);
        if (c == '"') return quoted(s, i, '"', false);
        if (c == '`') return quoted(s, i, '`', false);
        if (c == '[' && i + 1 < n && Character.isLetter(d)) {
            int j = s.indexOf(']', i + 1);
            // only an identifier-looking [name] counts; ARRAY[1,2] and a[1] are code
            if (j > 0 && s.substring(i + 1, j).matches("[A-Za-z_][A-Za-z0-9_ ]*") && (i == 0 || !isIdentPart(s.charAt(i - 1)))) return j + 1;
            return i;
        }
        if (c == '$') {
            int j = i + 1;
            while (j < n && isIdentPart(s.charAt(j)) && !Character.isDigit(s.charAt(i + 1))) j++;
            if (j < n && s.charAt(j) == '$' && (i == 0 || !isIdentPart(s.charAt(i - 1)))) {
                String tag = s.substring(i, j + 1);
                int end = s.indexOf(tag, j + 1);
                return end < 0 ? n : end + tag.length();
            }
        }
        return i;
    }

    private static int lineEnd(String s, int i) {
        int j = s.indexOf('\n', i);
        return j < 0 ? s.length() : j + 1;
    }

    private static int quoted(String s, int i, char q, boolean backslash) {
        int n = s.length();
        int j = i + 1;
        while (j < n) {
            char c = s.charAt(j);
            if (backslash && c == '\\') { j += 2; continue; }
            if (c == q) {
                if (j + 1 < n && s.charAt(j + 1) == q) { j += 2; continue; }
                return j + 1;
            }
            j++;
        }
        return n;
    }

    static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
