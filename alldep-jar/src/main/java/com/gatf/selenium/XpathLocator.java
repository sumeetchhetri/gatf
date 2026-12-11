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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Δ244b (E1/E2): seleasy's {@code or} / {@code and} between two XPath locators, and top-level {@code |} handling.
 * <p>
 * {@code xpath@(A)[2] or (B)[2]} is valid XPath, but a boolean: no browser can use it as a locator ("The result is not
 * a node set"). A top-level {@code or} / {@code and} (outside quotes, brackets and parentheses; any case; spaces on
 * both sides) between location paths therefore has a locator meaning, rewritten here into plain XPath 1.0:
 * <ul>
 * <li>{@code A or B}: fallback, A's matches if A matches anything, else B's: {@code A | (B)[not(A)]};</li>
 * <li>{@code A and B}: A's elements, when B also finds something: {@code (A)[(B)]}.</li>
 * </ul>
 * {@code and} binds tighter than {@code or}; chains run left to right; parentheses group. Every operand must be an
 * absolute path ({@code //}, {@code (//}): {@code not(A)} and {@code count(B)} are evaluated from the document.
 * An {@code or} / {@code and} inside a predicate ({@code //a[@x='1' or @y='2']}) is left alone.
 * <p>
 * The rewrite runs at transpile time for a literal locator ({@link FindCommand}) and at run time, after substitution,
 * for a templated one ({@link SeleniumTest#getElements}). It is idempotent: a rewritten expression has no top-level
 * {@code or} / {@code and}. {@link #FALLBACK} is the reading of {@code or}; switch it to make {@code or} a plain union.
 */
public final class XpathLocator {

    /**
     * Δ244b: {@code A or B} = "A, falling back to B only when A finds nothing" (the orchestrator's reading, not yet
     * confirmed). false makes it "match either", {@code A | B}, in one place.
     */
    static final boolean FALLBACK = true;

    private XpathLocator() {
    }

    /** A locator that can't be a usable XPath locator: one line, no stack for the user (the cause goes to debug). */
    public static final class InvalidXpath extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final String locator;
        public final String reason;

        public InvalidXpath(String locator, String reason, Throwable cause) {
            super("Invalid XPath: " + locator + ": " + reason, cause);
            this.locator = locator;
            this.reason = reason;
        }

        /** {@code Invalid XPath at line N: <locator>: <reason>}. */
        public String at(int line) {
            return line > 0 ? "Invalid XPath at line " + line + ": " + locator + ": " + reason : getMessage();
        }
    }

    public static final String NOT_A_NODE_SET = "the expression is not a node set";

    /** Whether a browser's XPath error says the result isn't a node set (Chrome / Firefox / Safari wordings). */
    public static boolean isNotNodeSet(String browserMessage) {
        if (browserMessage == null) return false;
        String m = browserMessage.toLowerCase(Locale.ROOT);
        return m.contains("not a node set") || m.contains("not a node-set") || m.contains("result type mismatch")
                || m.contains("type conversion failed")
                || m.contains("can not convert") && m.contains("nodelist");
    }

    /** The XPath to give the browser for {@code xpath}: or / and rewritten wherever they join paths, else unchanged. */
    public static String forBrowser(String xpath) {
        if (xpath == null || !mentions(xpath)) return xpath;
        String r = rw(xpath);
        return r.equals(xpath.trim()) ? xpath : r;
    }

    /** Cheap pre-check: the text has an or / and word at all. */
    private static boolean mentions(String xpath) {
        String l = xpath.toLowerCase(Locale.ROOT);
        return l.contains("or") || l.contains("and");
    }

    /** Whether {@code xpath} has an or / and at its top level (outside quotes, brackets and parentheses). */
    public static boolean hasLogical(String xpath) {
        if (xpath == null || !mentions(xpath)) return false;
        return split(xpath, "or").size() > 1 || split(xpath, "and").size() > 1;
    }

    /**
     * The plain XPath 1.0 for a locator with or / and between paths: at its top level, inside a parenthesised group
     * ({@code (A or B)[2]}), or as one side of a union ({@code (A or B) | C}).
     *
     * @throws IllegalArgumentException with the reason, when a side is not an absolute path or is empty
     */
    public static String rewrite(String xpath) {
        return rw(xpath);
    }

    private static final java.util.regex.Pattern DANGLING = java.util.regex.Pattern.compile("^(or|and)\\s.*|.*\\s(or|and)$", java.util.regex.Pattern.DOTALL);

    private static String rw(String expr) {
        String e = expr.trim();
        if (DANGLING.matcher(e).matches())
            throw new IllegalArgumentException("`" + e + "` has an `or` / `and` with nothing on one side: give a location path on both sides");
        List<String> ors = split(e, "or");
        if (ors.size() > 1) {
            // A or B or C = A | (B)[not(A)] | (C)[not(A | B)]: each side once more per later side, never nested
            List<String> sides = new ArrayList<String>();
            for (String o : ors) sides.add(and(o, expr));
            if (!FALLBACK) return String.join(" | ", sides);
            StringBuilder b = new StringBuilder(sides.get(0));
            for (int k = 1; k < sides.size(); k++) {
                b.append(" | (").append(sides.get(k)).append(")[not(").append(String.join(" | ", sides.subList(0, k))).append(")]");
            }
            return b.toString();
        }
        if (split(e, "and").size() > 1) return and(e, expr);
        List<String> u = unionOperands(e);
        if (u.size() > 1) {
            List<String> parts = new ArrayList<String>();
            for (String x : u) parts.add(x.trim().isEmpty() ? x.trim() : rw(x));
            return String.join(" | ", parts);
        }
        if (e.startsWith("(")) {
            int close = matching(e, 0);
            if (close > 0) {
                String inner = e.substring(1, close);
                if (mentions(inner)) {
                    String r = rw(inner);
                    if (!r.equals(inner.trim())) return "(" + r + ")" + e.substring(close + 1);
                }
            }
        }
        return e;
    }

    /**
     * One side of an or: {@code A and B and C} = A's elements, when B and C are also on the page:
     * {@code (A)[(B) and (C)]}. Each side is a path (a group is rewritten inside).
     */
    private static String and(String expr, String whole) {
        List<String> ands = split(expr, "and");
        String first = side(ands.get(0), whole);
        if (ands.size() == 1) return first;
        List<String> also = new ArrayList<String>();
        for (String a : ands.subList(1, ands.size())) also.add("(" + side(a, whole) + ")");
        return "(" + first + ")[" + String.join(" and ", also) + "]";
    }

    private static final java.util.regex.Pattern TWO = java.util.regex.Pattern.compile(
            "(?i)xpath@([\"'])((?:(?!\\1).)*)\\1\\s+(or|and)\\s+xpath@([\"'])((?:(?!\\4).)*)\\4");

    /**
     * A step line with two quoted xpath locators joined by or / and ({@code ? xpath@"A" and xpath@"B"}) with them
     * written as one ({@code ? xpath@"A and B"}); chains too, and either quote. Anything else unchanged.
     */
    public static String joinLocators(String line) {
        if (line == null || line.indexOf('@') < 0) return line;
        String l = line;
        for (int i = 0; i < 32; i++) {
            java.util.regex.Matcher m = TWO.matcher(l);
            if (!m.find()) break;
            String q = m.group(1);
            if (m.group(5).contains(q)) q = m.group(4);
            if (m.group(2).contains(q) || m.group(5).contains(q)) break;   // both quotes used inside: left as written
            String r = "xpath@" + q + m.group(2) + " " + m.group(3).toLowerCase(Locale.ROOT) + " " + m.group(5) + q;
            l = l.substring(0, m.start()) + r + l.substring(m.end());
        }
        return l;
    }

    /** One side of an or / and: rewritten inside when it is a group or union, then every union operand must be absolute. */
    private static String side(String raw, String whole) {
        String s = raw.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("an `or` / `and` needs a locator on both sides in " + whole);
        String r = rw(s);
        for (String u : unionOperands(s)) {
            if (!absolute(u)) {
                throw new IllegalArgumentException("`" + u.trim() + "` is not an absolute location path: each side of an `or` / `and` locator must start with // or (//");
            }
        }
        return r;
    }

    /** Whether a path starts at the document: {@code /…}, {@code (//…)}, {@code ((/…)[1])}. */
    static boolean absolute(String p) {
        String s = p.trim();
        int i = 0;
        while (i < s.length() && (s.charAt(i) == '(' || Character.isWhitespace(s.charAt(i)))) i++;
        return i < s.length() && s.charAt(i) == '/';
    }

    /** {@code xpath} split at its top-level {@code |} (outside quotes, brackets and parentheses), operands untrimmed. */
    public static List<String> unionOperands(String xpath) {
        List<String> out = new ArrayList<String>();
        int depth = 0, start = 0;
        char q = 0;
        for (int i = 0; i < xpath.length(); i++) {
            char c = xpath.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == '|' && depth == 0) {
                out.add(xpath.substring(start, i));
                start = i + 1;
            }
        }
        out.add(xpath.substring(start));
        return out;
    }

    /** {@code xpath} split at a top-level keyword with whitespace on both sides, any case. */
    static List<String> split(String xpath, String kw) {
        List<String> out = new ArrayList<String>();
        int depth = 0, start = 0, n = xpath.length(), k = kw.length();
        char q = 0;
        for (int i = 0; i < n; i++) {
            char c = xpath.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (depth == 0 && Character.isWhitespace(c) && i + k + 1 < n && xpath.regionMatches(true, i + 1, kw, 0, k)
                    && Character.isWhitespace(xpath.charAt(i + k + 1))) {
                out.add(xpath.substring(start, i));
                start = i + k + 1;
                i = start - 1;
            }
        }
        out.add(xpath.substring(start));
        return out;
    }

    /** Index of the bracket closing the one at {@code open}, or -1. */
    static int matching(String s, int open) {
        int depth = 0;
        char q = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                if (--depth == 0) return i;
            }
        }
        return -1;
    }

    /**
     * The words of a find command with an unquoted {@code xpath@} locator that has spaces in it
     * ({@code xpath@(A)[2] | (B)[2] click}, {@code xpath@//input[@a and @b] type "x"}) joined back into one locator
     * word: the words around {@code |} / {@code or} / {@code and}, and the words up to a closing bracket or quote.
     * Anything else unchanged.
     */
    public static String[] joinUnquoted(String[] parts) {
        return joinUnquoted(parts, 0, " ");
    }

    /**
     * {@link #joinUnquoted(String[])} for the locator word at {@code at}, joined with {@code sep}. A command parser
     * that reads the action and value by word position calls this first (with a separator it turns back into spaces),
     * so that the locator is one word and the action after it stays where the parser looks for it.
     */
    public static String[] joinUnquoted(String[] parts, int at, String sep) {
        if (parts == null || at < 0 || parts.length < at + 2 || parts[at].length() < 7
                || !parts[at].regionMatches(true, 0, "xpath@", 0, 6)) return parts;
        char f = parts[at].charAt(6);
        if (f == '"' || f == '\'') return parts;
        List<String> l = new ArrayList<String>(java.util.Arrays.asList(parts));
        while (l.size() > at + 1) {
            String head = l.get(at), nx = l.get(at + 1);
            boolean op = nx.equals("|") || nx.equalsIgnoreCase("or") || nx.equalsIgnoreCase("and");
            if (op && l.size() > at + 2) {
                l.set(at, head + sep + nx + sep + l.get(at + 2));
                l.remove(at + 2);
                l.remove(at + 1);
            } else if (!op && (head.endsWith("|") || nx.startsWith("|") || open(head.substring(6)))) {
                l.set(at, head + sep + nx);
                l.remove(at + 1);
            } else {
                break;
            }
        }
        return l.size() == parts.length ? parts : l.toArray(new String[0]);
    }

    /** Whether an unquoted {@code xpath@} word is followed by a {@code |} / {@code or} / {@code and} with nothing after it. */
    public static boolean dangling(String locatorWord, String next) {
        return locatorWord != null && locatorWord.regionMatches(true, 0, "xpath@", 0, 6) && locatorWord.length() > 6
                && locatorWord.charAt(6) != '"' && locatorWord.charAt(6) != '\''
                && (next.equals("|") || next.equalsIgnoreCase("or") || next.equalsIgnoreCase("and"));
    }

    /** Whether {@code x} has a bracket, parenthesis or quote that is still open at its end. */
    private static boolean open(String x) {
        int depth = 0;
        char q = 0;
        for (int i = 0; i < x.length(); i++) {
            char c = x.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '[' || c == '(') {
                depth++;
            } else if (c == ']' || c == ')') {
                depth--;
            }
        }
        return q != 0 || depth > 0;
    }

    /** {@code xpath} with every {@code |} outside string literals read as {@code or}: same grammar, no node-set rule. */
    static String unionsAsOr(String xpath) {
        StringBuilder b = new StringBuilder(xpath.length() + 8);
        char q = 0;
        for (int i = 0; i < xpath.length(); i++) {
            char c = xpath.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '|') {
                b.append(" or ");
                continue;
            }
            b.append(c);
        }
        return b.toString();
    }
}
