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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.gatf.db.DbMask;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;

/**
 * Δ185: the outcome of one database assertion, for the report and the trace: the masked query and binds, what was
 * expected, the first rows that came back (masked), the row count, timings and the mismatches. Nothing in it holds a
 * registered password or a resolved secret: every text passes {@link DbMask#mask} (which ends in the Δ174 redactor).
 */
public final class DbCheckResult {

    /** Longest cell text kept in the report. */
    static final int MAX_CELL = 200;

    public final String name;
    public final String dataSource;
    public final String target;
    public final String query;
    public final Map<String, String> binds;
    public final List<String> expected;
    public final List<String> columns;
    public final List<Map<String, String>> rows;
    public final int rowCount;
    public final long durationMs;
    public final long queryMs;
    public final int attempts;
    public final long withinMs;
    public final boolean passed;
    public final String message;
    public final List<String> mismatches;

    DbCheckResult(String name, String dataSource, String target, String query, Map<String, String> binds, List<String> expected,
            DbResult last, int showRows, long durationMs, int attempts, long withinMs, boolean passed, String message,
            List<String> mismatches) {
        this.name = name;
        this.dataSource = dataSource;
        this.target = target;
        this.query = DbMask.mask(query);
        this.binds = Collections.unmodifiableMap(new LinkedHashMap<>(binds));
        this.expected = Collections.unmodifiableList(new ArrayList<>(expected));
        List<String> cols = new ArrayList<>();
        List<Map<String, String>> shown = new ArrayList<>();
        int count = 0;
        long qms = 0;
        if (last != null) {
            cols.addAll(last.columns());
            count = last.size();
            qms = last.durationMs();
            for (int i = 0; i < Math.min(showRows, last.size()); i++) {
                Map<String, String> r = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : last.rows().get(i).entrySet()) {
                    r.put(e.getKey(), cell(DbValues.asString(e.getValue())));
                }
                shown.add(r);
            }
        }
        this.columns = Collections.unmodifiableList(cols);
        this.rows = Collections.unmodifiableList(shown);
        this.rowCount = count;
        this.queryMs = qms;
        this.durationMs = durationMs;
        this.attempts = attempts;
        this.withinMs = withinMs;
        this.passed = passed;
        this.message = message == null ? null : DbMask.mask(message);
        List<String> mm = new ArrayList<>();
        for (String s : mismatches) mm.add(DbMask.mask(s));
        this.mismatches = Collections.unmodifiableList(mm);
    }

    /** A cell for display: masked and cut to {@link #MAX_CELL} characters; null stays null. */
    static String cell(String s) {
        if (s == null) return null;
        String m = DbMask.mask(s);
        return m.length() > MAX_CELL ? m.substring(0, MAX_CELL) + "…(" + m.length() + " chars)" : m;
    }

    /** {@code db orders: ok, 1 row in 3 ms} / {@code db orders: FAILED (expected rows == 1, got 0)}. */
    public String summary() {
        String label = "db " + dataSource + (name != null && !name.isEmpty() ? " [" + name + "]" : "");
        if (passed) {
            return label + ": ok, " + rowCount + " row(s) in " + durationMs + " ms" + (attempts > 1 ? " (" + attempts + " attempts)" : "");
        }
        return label + ": FAILED " + (message == null ? "" : message);
    }

    /** Expected vs actual, one block of text (the report's error text). */
    public String detail() {
        StringBuilder b = new StringBuilder();
        b.append("db assertion on ").append(dataSource);
        if (name != null && !name.isEmpty()) b.append(" [").append(name).append("]");
        b.append("\n  query: ").append(query);
        if (target != null) b.append(" (collection ").append(target).append(")");
        if (!binds.isEmpty()) b.append("\n  binds: ").append(binds);
        b.append("\n  expected: ").append(String.join("; ", expected));
        b.append("\n  actual: ").append(rowCount).append(" row(s)");
        for (int i = 0; i < rows.size(); i++) b.append("\n    ").append(i + 1).append(": ").append(rows.get(i));
        if (rowCount > rows.size()) b.append("\n    ... ").append(rowCount - rows.size()).append(" more");
        for (String m : mismatches) b.append("\n  - ").append(m);
        if (message != null && mismatches.isEmpty()) b.append("\n  - ").append(message);
        return b.toString();
    }

    /** JSON-friendly map for {@code TestCaseReport.dbChecks}. */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        if (name != null && !name.isEmpty()) m.put("name", name);
        m.put("dataSource", dataSource);
        if (target != null) m.put("collection", target);
        m.put("query", query);
        if (!binds.isEmpty()) m.put("binds", binds);
        m.put("expected", expected);
        m.put("passed", passed);
        if (message != null) m.put("message", message);
        if (!mismatches.isEmpty()) m.put("mismatches", mismatches);
        m.put("rowCount", rowCount);
        m.put("columns", columns);
        m.put("rows", rows);
        m.put("durationMs", durationMs);
        m.put("queryMs", queryMs);
        m.put("attempts", attempts);
        if (withinMs > 0) m.put("withinMs", withinMs);
        return m;
    }

    @Override
    public String toString() {
        return summary();
    }
}
