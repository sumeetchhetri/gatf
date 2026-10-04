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
package com.gatf.db.check;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.gatf.db.DbException;
import com.gatf.db.DbMask;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;
import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;

/**
 * Δ185: the expectations of one database assertion, parsed once and evaluated against each {@link DbResult} (pure: no
 * connection, no context).
 * <ul>
 * <li>Row count: {@code == 1}, {@code >= 1}, {@code == 0}, {@code != 0}, {@code > 2}, {@code <= 5}; a bare number
 * means {@code ==}.</li>
 * <li>Column checks, applied to every returned row: {@code <column> <op> <value>} with {@code ==}, {@code !=},
 * {@code ~} (regular expression, whole value), {@code !~}, and the numeric {@code >}, {@code >=}, {@code <},
 * {@code <=}. The value is {@code null} (SQL NULL or an absent field), a quoted literal ({@code 'PAID'},
 * {@code "a b"}), or the rest of the text as written. {@code ==}/{@code !=} compare unquoted numbers by value
 * ({@code 10.50 == 10.5}); a quoted value always compares as text ({@code zip == '01234'}).</li>
 * <li>Columns: a SQL column label (matched case-insensitively, so {@code status} finds H2's {@code STATUS}), a dotted
 * document path ({@code address.city}, {@code items.0.sku}), or a JSONPath into the row/document
 * ({@code $.items[0].sku}).</li>
 * </ul>
 * Expected values are passed through a templater (workflow or script variables) at evaluation time, never the query.
 */
public final class DbExpect {

    /** Mismatch lines kept per evaluation; the rest are counted. */
    static final int MAX_FAILURES = 10;

    private static final Pattern ROWS = Pattern.compile("^\\s*(==|!=|>=|<=|>|<|=)?\\s*(\\d+)\\s*$");
    private static final Configuration JP = Configuration.defaultConfiguration().addOptions(Option.SUPPRESS_EXCEPTIONS);
    private static final List<String> OPS = List.of("==", "!=", "~", "!~", ">", ">=", "<", "<=");

    /** A parsed row-count expectation. */
    public static final class RowCount {
        final String op;
        final int n;

        RowCount(String op, int n) {
            this.op = op;
            this.n = n;
        }

        boolean test(int actual) {
            switch (op) {
                case "==": return actual == n;
                case "!=": return actual != n;
                case ">": return actual > n;
                case ">=": return actual >= n;
                case "<": return actual < n;
                default: return actual <= n;
            }
        }

        @Override
        public String toString() {
            return "rows " + op + " " + n;
        }
    }

    /** A parsed column check. */
    public static final class ColumnCheck {
        final String column;
        final String op;
        /** null = the {@code null} keyword. */
        final String value;
        final boolean quoted;

        ColumnCheck(String column, String op, String value, boolean quoted) {
            this.column = column;
            this.op = op;
            this.value = value;
            this.quoted = quoted;
        }

        @Override
        public String toString() {
            return column + " " + op + " " + (value == null ? "null" : quoted ? "'" + value + "'" : value);
        }
    }

    private final RowCount rows;
    private final List<ColumnCheck> columns;

    private DbExpect(RowCount rows, List<ColumnCheck> columns) {
        this.rows = rows;
        this.columns = Collections.unmodifiableList(columns);
    }

    /**
     * @param rows    a row-count expectation, or null/blank
     * @param columns column checks, or null
     * @throws DbException on a syntax error, or when both are empty
     */
    public static DbExpect parse(String rows, List<String> columns) {
        RowCount rc = rows == null || rows.trim().isEmpty() ? null : rowCount(rows);
        List<ColumnCheck> cc = new ArrayList<>();
        if (columns != null) {
            for (String c : columns) {
                if (c != null && !c.trim().isEmpty()) cc.add(column(c));
            }
        }
        if (rc == null && cc.isEmpty()) {
            throw new DbException("a database assertion needs a row count (rows) or at least one column check");
        }
        return new DbExpect(rc, cc);
    }

    public static RowCount rowCount(String s) {
        Matcher m = ROWS.matcher(s);
        if (!m.matches()) {
            throw new DbException("row count must be [==|!=|>=|<=|>|<] <number>, got '" + s.trim() + "'");
        }
        String op = m.group(1) == null || m.group(1).equals("=") ? "==" : m.group(1);
        try {
            return new RowCount(op, Integer.parseInt(m.group(2)));
        } catch (NumberFormatException e) {
            throw new DbException("row count is too large: '" + s.trim() + "'");
        }
    }

    /** {@code <column> <op> <value>}; the column ends at the first blank outside brackets and quotes. */
    public static ColumnCheck column(String s) {
        String t = s.trim();
        int i = 0, depth = 0;
        char q = 0;
        for (; i < t.length(); i++) {
            char c = t.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
            } else if (c == '\'' || c == '"') {
                q = c;
            } else if (c == '[' || c == '(') {
                depth++;
            } else if (c == ']' || c == ')') {
                depth--;
            } else if (Character.isWhitespace(c) && depth <= 0) {
                break;
            }
        }
        String col = t.substring(0, i);
        String rest = t.substring(i).trim();
        int j = 0;
        while (j < rest.length() && !Character.isWhitespace(rest.charAt(j))) j++;
        String op = rest.substring(0, j);
        String val = rest.substring(j).trim();
        if (col.isEmpty() || !OPS.contains(op)) {
            throw new DbException("column check must be <column> <op> <value> with op one of " + OPS + ", got '" + t + "'");
        }
        if (val.isEmpty()) {
            throw new DbException("column check '" + t + "' has no value (use null for SQL NULL)");
        }
        boolean quoted = false;
        String v = val;
        if (val.equalsIgnoreCase("null")) {
            v = null;
        } else if (val.length() >= 2 && (val.charAt(0) == '\'' || val.charAt(0) == '"') && val.charAt(val.length() - 1) == val.charAt(0)) {
            v = unquote(val);
            quoted = true;
        }
        if (v == null && !op.equals("==") && !op.equals("!=")) {
            throw new DbException("column check '" + t + "': null only works with == and !=");
        }
        if (v != null && (op.equals("~") || op.equals("!~")) && v.indexOf('$') < 0) {
            try {
                Pattern.compile(v);
            } catch (PatternSyntaxException e) {
                throw new DbException("column check '" + t + "': bad regular expression: " + e.getDescription());
            }
        }
        return new ColumnCheck(col, op, v, quoted);
    }

    private static String unquote(String s) {
        char q = s.charAt(0);
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < s.length() - 1; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() - 1 && (s.charAt(i + 1) == q || s.charAt(i + 1) == '\\')) {
                b.append(s.charAt(++i));
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    public RowCount rows() { return rows; }
    public List<ColumnCheck> columns() { return columns; }

    /** The expectations as written (for the report). */
    public List<String> describe() {
        List<String> out = new ArrayList<>();
        if (rows != null) out.add(rows.toString());
        for (ColumnCheck c : columns) out.add(c.toString());
        return out;
    }

    /**
     * Mismatches of {@code result} against these expectations; empty when it passes. At most {@link #MAX_FAILURES}
     * lines, plus a count of the rest. Actual values are masked ({@link DbMask}).
     *
     * @param templater applied to expected values that contain {@code $}; may be null
     */
    public List<String> evaluate(DbResult result, UnaryOperator<String> templater) {
        List<String> out = new ArrayList<>();
        int more = 0;
        int n = result.size();
        if (rows != null && !rows.test(n)) {
            out.add("expected rows " + rows.op + " " + rows.n + ", got " + n);
        }
        for (ColumnCheck c : columns) {
            if (n == 0) {
                if (rows == null || rows.test(1)) {   // a check on no rows proves nothing, unless zero rows were expected
                    out.add("column " + c.column + ": no rows to check");
                }
                continue;
            }
            String expected = c.value;
            if (expected != null && templater != null && expected.indexOf('$') >= 0) {
                String t = templater.apply(expected);
                if (t != null) expected = t;
            }
            Pattern re = null;
            if (expected != null && (c.op.equals("~") || c.op.equals("!~"))) {
                try {
                    re = Pattern.compile(expected, Pattern.DOTALL);
                } catch (PatternSyntaxException e) {
                    out.add("column " + c.column + ": bad regular expression: " + e.getDescription());
                    continue;
                }
            }
            for (int i = 0; i < n; i++) {
                Map<String, Object> row = result.rows().get(i);
                Object[] found = lookup(row, c.column);
                if (found == null && !(c.column.startsWith("$") || (c.column.indexOf('.') > 0 && lookup(row, c.column.substring(0, c.column.indexOf('.'))) != null))) {
                    // a plain or dotted name whose first part is no column is a typo, not a null
                    if (out.size() < MAX_FAILURES) {
                        out.add("row " + (i + 1) + ": no column " + c.column + " (columns: " + String.join(", ", result.columns()) + ")");
                    } else {
                        more++;
                    }
                    continue;
                }
                String actual = found == null ? null : DbValues.asString(found[0]);
                String why = compare(c.op, actual, expected, re, c.quoted);
                if (why != null) {
                    if (out.size() < MAX_FAILURES) {
                        out.add("row " + (i + 1) + ": " + c.column + " expected " + c.op + " " + show(expected)
                                + ", got " + show(DbCheckResult.cell(actual)) + why);
                    } else {
                        more++;
                    }
                }
            }
        }
        if (more > 0) out.add("... and " + more + " more mismatch(es)");
        return out;
    }

    private static String show(String v) {
        return v == null ? "null" : "'" + DbMask.mask(v) + "'";
    }

    /** null when the check holds, else "" or a short reason suffix. */
    static String compare(String op, String actual, String expected, Pattern re, boolean text) {
        switch (op) {
            case "==":
                return eq(actual, expected, text) ? null : "";
            case "!=":
                return eq(actual, expected, text) ? "" : null;
            case "~":
                return actual != null && re.matcher(actual).matches() ? null : "";
            case "!~":
                return actual == null || !re.matcher(actual).matches() ? null : "";   // NULL matches no pattern, as with !=
            default: {
                BigDecimal a = num(actual), e = num(expected);
                if (a == null || e == null) return " (not a number)";
                int c = a.compareTo(e);
                boolean ok = op.equals(">") ? c > 0 : op.equals(">=") ? c >= 0 : op.equals("<") ? c < 0 : c <= 0;
                return ok ? null : "";
            }
        }
    }

    /** {@code text}: the expected value was quoted, so compare as text ({@code '01234'} is not {@code 1234}). */
    private static boolean eq(String actual, String expected, boolean text) {
        if (actual == null || expected == null) return actual == null && expected == null;
        if (actual.equals(expected)) return true;
        if (text) return false;
        BigDecimal a = num(actual), e = num(expected);
        return a != null && e != null && a.compareTo(e) == 0;
    }

    private static BigDecimal num(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 64) return null;
        char c = t.charAt(0);
        if (!(Character.isDigit(c) || c == '-' || c == '+' || c == '.')) return null;
        try {
            return new BigDecimal(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The value of {@code col} in {@code row}, wrapped (so a present null is {@code [null]}); null when absent. An
     * exact key wins, then a case-insensitive key, then a JSONPath ({@code $...}) or a dotted path.
     */
    static Object[] lookup(Map<String, Object> row, String col) {
        if (row.containsKey(col)) return new Object[] {row.get(col)};
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(col)) return new Object[] {e.getValue()};
        }
        if (col.startsWith("$")) {
            try {
                Object v = JsonPath.using(JP).parse(row).read(col);
                if (v == null && !pathExists(row, col)) return null;
                return new Object[] {v};
            } catch (RuntimeException e) {   // InvalidPathException (incl. PathNotFoundException), bad input
                return null;
            }
        }
        if (col.indexOf('.') > 0) return dotted(row, col);
        return null;
    }

    private static boolean pathExists(Map<String, Object> row, String col) {
        try {
            JsonPath.read(row, col);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Object[] dotted(Map<String, Object> doc, String path) {
        Object cur = doc;
        for (String part : path.split("\\.")) {
            if (cur instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) cur;
                Object hit = null;
                boolean found = false;
                if (m.containsKey(part)) {
                    hit = m.get(part);
                    found = true;
                } else {
                    for (Map.Entry<?, ?> e : m.entrySet()) {
                        if (String.valueOf(e.getKey()).equalsIgnoreCase(part)) {
                            hit = e.getValue();
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) return null;
                cur = hit;
            } else if (cur instanceof List && part.matches("\\d+")) {
                List<?> l = (List<?>) cur;
                int i = Integer.parseInt(part);
                if (i >= l.size()) return null;
                cur = l.get(i);
            } else {
                return null;
            }
        }
        return new Object[] {cur};
    }

    @Override
    public String toString() {
        return String.join(", ", describe());
    }
}
