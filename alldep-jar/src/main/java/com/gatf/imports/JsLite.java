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
package com.gatf.imports;

import java.util.ArrayList;
import java.util.List;

/**
 * Δ189: a small JavaScript/TypeScript lexer and token-level helpers for {@link PlaywrightImporter}: strings (with escapes
 * decoded), template literals, regex literals, comments, numbers and punctuation, each with its source line. It never
 * evaluates anything and never throws on malformed input: an unterminated string or comment simply ends at the end of
 * the source. Pure: no GATF runtime dependencies.
 */
final class JsLite {

    private JsLite() {}

    enum T { IDENT, STRING, TEMPLATE, NUMBER, REGEX, PUNCT }

    static final class Tok {
        final T type;
        /** identifier / punctuation text, the decoded string value, the regex source "/re/flags" */
        final String text;
        final int line;
        /** a template literal with ${…} substitutions */
        final boolean interpolated;

        Tok(T type, String text, int line, boolean interpolated) {
            this.type = type;
            this.text = text;
            this.line = line;
            this.interpolated = interpolated;
        }

        boolean is(String p) {
            return (type == T.PUNCT || type == T.IDENT) && text.equals(p);
        }

        boolean isString() {
            return type == T.STRING || (type == T.TEMPLATE && !interpolated);
        }

        @Override
        public String toString() {
            switch (type) {
                case STRING: return "'" + text + "'";
                case TEMPLATE: return "`" + text + "`";
                default: return text;
            }
        }
    }

    private static final String[] PUNCT3 = { "===", "!==", "...", "**=", "<<=", ">>=", "&&=", "||=", "??=", ">>>" };
    private static final String[] PUNCT2 = { "=>", "==", "!=", "<=", ">=", "&&", "||", "??", "?.", "++", "--", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "**", "<<", ">>" };

    /** The tokens of {@code src}; comments are dropped. */
    static List<Tok> lex(String src) {
        List<Tok> out = new ArrayList<Tok>();
        String s = src == null ? "" : src;
        int n = s.length(), i = 0, line = 1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') { line++; i++; continue; }
            if (Character.isWhitespace(c) || c == '﻿') { i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                if (end < 0) end = n - 2;
                for (int k = i; k < Math.min(n, end + 2); k++) if (s.charAt(k) == '\n') line++;
                i = Math.min(n, end + 2);
                continue;
            }
            if (c == '\'' || c == '"') {
                StringBuilder b = new StringBuilder();
                int start = line;
                i++;
                while (i < n && s.charAt(i) != c) {
                    char d = s.charAt(i);
                    if (d == '\n') { line++; break; }          // unterminated: ends at the line
                    if (d == '\\' && i + 1 < n) { i = escape(s, i + 1, b); if (s.charAt(i - 1) == '\n') line++; continue; }
                    b.append(d);
                    i++;
                }
                i++;
                out.add(new Tok(T.STRING, b.toString(), start, false));
                continue;
            }
            if (c == '`') {
                StringBuilder b = new StringBuilder();
                int start = line, depth = 0;
                boolean interp = false;
                i++;
                while (i < n) {
                    char d = s.charAt(i);
                    if (depth == 0 && d == '`') break;
                    if (d == '\n') line++;
                    if (depth == 0 && d == '\\' && i + 1 < n) { i = escape(s, i + 1, b); continue; }
                    if (d == '$' && i + 1 < n && s.charAt(i + 1) == '{') { interp = true; depth++; b.append("${"); i += 2; continue; }
                    if (depth > 0 && d == '{') depth++;
                    if (depth > 0 && d == '}') depth--;
                    b.append(d);
                    i++;
                }
                i++;
                out.add(new Tok(T.TEMPLATE, b.toString(), start, interp));
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int j = i + 1;
                while (j < n && Character.isJavaIdentifierPart(s.charAt(j))) j++;
                out.add(new Tok(T.IDENT, s.substring(i, j), line, false));
                i = j;
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int j = i + 1;
                while (j < n && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '.' || s.charAt(j) == '_')) j++;
                out.add(new Tok(T.NUMBER, s.substring(i, j).replace("_", ""), line, false));
                i = j;
                continue;
            }
            if (c == '/' && regexAllowed(out)) {
                int j = i + 1;
                boolean cls = false;
                while (j < n && s.charAt(j) != '\n') {
                    char d = s.charAt(j);
                    if (d == '\\') { j += 2; continue; }
                    if (d == '[') cls = true;
                    else if (d == ']') cls = false;
                    else if (d == '/' && !cls) break;
                    j++;
                }
                if (j < n && s.charAt(j) == '/') {
                    int k = j + 1;
                    while (k < n && Character.isLetter(s.charAt(k))) k++;
                    out.add(new Tok(T.REGEX, s.substring(i, k), line, false));
                    i = k;
                    continue;
                }
            }
            String p = null;
            for (String q : PUNCT3) if (s.startsWith(q, i)) { p = q; break; }
            if (p == null) for (String q : PUNCT2) if (s.startsWith(q, i)) { p = q; break; }
            if (p == null) p = String.valueOf(c);
            out.add(new Tok(T.PUNCT, p, line, false));
            i += p.length();
        }
        return out;
    }

    /** A '/' starts a regex literal after an operator, an opening bracket, a comma or a keyword; else it divides. */
    private static boolean regexAllowed(List<Tok> out) {
        if (out.isEmpty()) return true;
        Tok t = out.get(out.size() - 1);
        if (t.type == T.PUNCT) return !(t.text.equals(")") || t.text.equals("]") || t.text.equals("}"));
        if (t.type == T.IDENT) return t.text.equals("return") || t.text.equals("typeof") || t.text.equals("case") || t.text.equals("in")
                || t.text.equals("of") || t.text.equals("await") || t.text.equals("yield");
        return false;
    }

    /** Decodes the escape after a backslash at {@code i}; returns the index after it. */
    private static int escape(String s, int i, StringBuilder b) {
        char e = s.charAt(i);
        switch (e) {
            case 'n': b.append('\n'); return i + 1;
            case 'r': b.append('\r'); return i + 1;
            case 't': b.append('\t'); return i + 1;
            case 'b': b.append('\b'); return i + 1;
            case 'f': b.append('\f'); return i + 1;
            case 'v': b.append('\u000b'); return i + 1;
            case '0': b.append('\0'); return i + 1;
            case '\n': return i + 1;                                   // line continuation
            case 'x': return hex(s, i + 1, 2, b, e);
            case 'u':
                if (i + 1 < s.length() && s.charAt(i + 1) == '{') {
                    int end = s.indexOf('}', i + 2);
                    if (end > i + 2 && end - i < 10) {
                        try {
                            b.appendCodePoint(Integer.parseInt(s.substring(i + 2, end), 16));
                            return end + 1;
                        } catch (IllegalArgumentException bad) {
                            // fall through: keep it literal
                        }
                    }
                    b.append('u');
                    return i + 1;
                }
                return hex(s, i + 1, 4, b, e);
            default: b.append(e); return i + 1;
        }
    }

    private static int hex(String s, int i, int len, StringBuilder b, char e) {
        if (i + len <= s.length()) {
            String h = s.substring(i, i + len);
            if (h.chars().allMatch(ch -> Character.digit(ch, 16) >= 0)) {
                b.append((char) Integer.parseInt(h, 16));
                return i + len;
            }
        }
        b.append(e);
        return i;
    }

    // ------------------------------------------------------------------ token ranges

    /** Index of the bracket closing the one at {@code open} (or {@code to} when unbalanced). */
    static int close(List<Tok> t, int open, int to) {
        int depth = 0;
        for (int i = open; i < to; i++) {
            String x = t.get(i).type == T.PUNCT ? t.get(i).text : "";
            if (x.equals("(") || x.equals("[") || x.equals("{")) depth++;
            else if (x.equals(")") || x.equals("]") || x.equals("}")) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return to;
    }

    /** Splits [from, to) on top-level commas. Each element is {start, end}. */
    static List<int[]> args(List<Tok> t, int from, int to) {
        List<int[]> out = new ArrayList<int[]>();
        int depth = 0, start = from;
        for (int i = from; i < to; i++) {
            Tok k = t.get(i);
            if (k.type != T.PUNCT) continue;
            if (k.text.equals("(") || k.text.equals("[") || k.text.equals("{")) depth++;
            else if (k.text.equals(")") || k.text.equals("]") || k.text.equals("}")) depth--;
            else if (k.text.equals(",") && depth == 0) { if (i > start) out.add(new int[] { start, i }); start = i + 1; }
        }
        if (to > start) out.add(new int[] { start, to });
        return out;
    }

    private static final java.util.Set<String> CONTINUES = java.util.Set.of(".", "?.", ",", "(", "[", "{", "=", "+", "-", "*", "/", "%",
            "&&", "||", "??", "?", ":", "=>", "===", "!==", "==", "!=", "<", ">", "<=", ">=", "+=", "-=", "!", "&", "|", "^");

    /**
     * Splits [from, to) into statements: on ';' at depth 0, after a top-level {@code {…}} block that ends a statement
     * (an {@code if}/{@code for}/function body), and on a line break at depth 0 when nothing continues the expression.
     */
    static List<int[]> statements(List<Tok> t, int from, int to) {
        List<int[]> out = new ArrayList<int[]>();
        int depth = 0, start = from;
        for (int i = from; i < to; i++) {
            Tok k = t.get(i);
            if (k.type == T.PUNCT) {
                if (k.text.equals("(") || k.text.equals("[") || k.text.equals("{")) depth++;
                else if (k.text.equals(")") || k.text.equals("]") || k.text.equals("}")) {
                    depth--;
                    if (depth < 0) depth = 0;
                    if (depth == 0 && k.text.equals("}") && blockEndsStatement(t, start, i, to)) {
                        out.add(new int[] { start, i + 1 });
                        start = i + 1;
                        continue;
                    }
                } else if (k.text.equals(";") && depth == 0) {
                    if (i > start) out.add(new int[] { start, i });
                    start = i + 1;
                    continue;
                }
            }
            if (depth == 0 && i + 1 < to && t.get(i + 1).line > k.line && i >= start) {
                Tok next = t.get(i + 1);
                boolean cont = (k.type == T.PUNCT && CONTINUES.contains(k.text))
                        || (next.type == T.PUNCT && (next.text.equals(".") || next.text.equals("?.") || next.text.equals(")")
                                || next.text.equals("]") || CONTINUES.contains(next.text) && !next.text.equals("(") && !next.text.equals("[")
                                && !next.text.equals("{") && !next.text.equals("!") && !next.text.equals("-") && !next.text.equals("+")))
                        || (next.type == T.IDENT && (next.text.equals("else") || next.text.equals("catch") || next.text.equals("finally")));
                if (!cont) {
                    out.add(new int[] { start, i + 1 });
                    start = i + 1;
                }
            }
        }
        if (to > start) out.add(new int[] { start, to });
        return out;
    }

    /** A closing brace at depth 0 ends a statement when it closes a control/function/class block not followed by more. */
    private static boolean blockEndsStatement(List<Tok> t, int start, int closeIdx, int to) {
        if (start >= closeIdx) return false;
        Tok first = t.get(start);
        boolean control = first.type == T.IDENT && (first.text.equals("if") || first.text.equals("for") || first.text.equals("while")
                || first.text.equals("do") || first.text.equals("try") || first.text.equals("function") || first.text.equals("async")
                && start + 1 < closeIdx && t.get(start + 1).is("function") || first.text.equals("class") || first.text.equals("export")
                || first.text.equals("switch"));
        if (!control) return false;
        if (closeIdx + 1 >= to) return true;
        Tok next = t.get(closeIdx + 1);
        return !(next.is("else") || next.is("catch") || next.is("finally") || next.is("while") || next.is(")") || next.is(",") || next.is("."));
    }

    /** The source text of [from, to), tokens joined by single spaces (for messages). */
    static String text(List<Tok> t, int from, int to) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < to && i < t.size(); i++) {
            if (b.length() > 0) {
                String prev = t.get(i - 1).text, cur = t.get(i).text;
                boolean tight = t.get(i).type == T.PUNCT && (cur.equals(".") || cur.equals("(") || cur.equals(")") || cur.equals(",")
                        || cur.equals(";") || cur.equals("?.") || cur.equals("]") || cur.equals("["))
                        || t.get(i - 1).type == T.PUNCT && (prev.equals(".") || prev.equals("(") || prev.equals("?.") || prev.equals("["));
                if (!tight) b.append(' ');
            }
            b.append(t.get(i));
        }
        return b.toString();
    }
}
