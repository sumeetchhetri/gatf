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
package com.gatf.db.fixture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gatf.db.DbMask;
import com.gatf.secret.Redactor;

/**
 * Δ201: what a {@code db diff} expects: {@code inserted orders 1, updated payments 1, deleted audit >= 0}, or
 * {@code none}. Each item is {@code inserted|updated|deleted <table> [==|>=|<=|>|<] <count>} (default {@code ==}).
 *
 * <p>Strict: every change kind of every snapshot table that the expectation does not mention must be 0, so a diff
 * also proves nothing else changed. Use {@code >= 0} to ignore a kind on a table.
 */
public final class DiffExpect {

    private static final Pattern ITEM = Pattern.compile(
            "(?i)\\s*(inserted|updated|deleted)\\s+(" + TableSpec.NAME + ")\\s*(==|>=|<=|>|<|=)?\\s*(\\d+)\\s*");

    /** One expected count. */
    public static final class Item {
        public final String kind;
        public final String table;
        public final String op;
        public final int count;

        Item(String kind, String table, String op, int count) {
            this.kind = kind;
            this.table = table;
            this.op = op;
            this.count = count;
        }

        boolean matches(int actual) {
            switch (op) {
            case ">=": return actual >= count;
            case "<=": return actual <= count;
            case ">": return actual > count;
            case "<": return actual < count;
            default: return actual == count;
            }
        }

        @Override
        public String toString() {
            return kind + " " + table + " " + op + " " + count;
        }
    }

    private final List<Item> items;

    private DiffExpect(List<Item> items) {
        this.items = Collections.unmodifiableList(items);
    }

    public List<Item> items() { return items; }

    public static DiffExpect parse(String spec) {
        if (spec == null || spec.trim().isEmpty()) throw new IllegalArgumentException("db diff needs an expectation after 'expect' (or 'none')");
        String s = spec.trim();
        if (s.equalsIgnoreCase("none") || s.equalsIgnoreCase("nothing") || s.equalsIgnoreCase("no changes")) {
            return new DiffExpect(new ArrayList<>());
        }
        List<Item> out = new ArrayList<>();
        for (String part : s.split(",")) {
            Matcher m = ITEM.matcher(part);
            if (!m.matches()) {
                throw new IllegalArgumentException("db diff: can't read '" + part.trim()
                        + "'; use inserted|updated|deleted <table> [==|>=|<=|>|<] <count>");
            }
            String op = m.group(3) == null || m.group(3).equals("=") ? "==" : m.group(3);
            String kind = m.group(1).toLowerCase(Locale.ROOT);
            for (Item i : out) {   // Δ221: the same spelling only; a case variant is checked with the dialect (checkDistinct)
                if (i.kind.equals(kind) && i.table.equals(m.group(2))) {
                    throw new IllegalArgumentException("db diff: " + kind + " " + m.group(2) + " is given twice");
                }
            }
            out.add(new Item(kind, m.group(2), op, Integer.parseInt(m.group(4))));
        }
        return new DiffExpect(out);
    }

    /** The canonical text ({@code inserted orders == 1, ...} or {@code none}). */
    public String toSpec() {
        if (items.isEmpty()) return "none";
        StringBuilder b = new StringBuilder();
        for (Item i : items) {
            if (b.length() > 0) b.append(", ");
            b.append(i.kind).append(' ').append(i.table).append(' ').append(i.op).append(' ').append(i.count);
        }
        return b.toString();
    }

    /**
     * Δ221: refuses a kind given twice for one table. {@code ignoreCase}: the store's names ignore case (JDBC, Cassandra),
     * so {@code inserted Users 1, inserted users 1} names one table twice; on MongoDB, Redis, search, DynamoDB, Neo4j
     * and ClickHouse they are two tables.
     */
    public void checkDistinct(boolean ignoreCase) {
        for (int a = 0; a < items.size(); a++) {
            for (int b = 0; b < a; b++) {
                Item x = items.get(b), y = items.get(a);
                if (x.kind.equals(y.kind) && (ignoreCase ? x.table.equalsIgnoreCase(y.table) : x.table.equals(y.table))) {
                    throw new IllegalArgumentException("db diff: " + y.kind + " " + y.table + " is given twice");
                }
            }
        }
    }

    /**
     * Mismatches, empty when the diff meets the expectation. Each message names the table and kind, the expected and
     * the actual count, and the first rows involved (masked through {@link Redactor} and {@link DbMask}).
     */
    public List<String> check(List<DbDiff.TableDiff> diffs) {
        return check(diffs, true);
    }

    /**
     * Δ221: {@link #check(List)} on a store whose names are case-sensitive when {@code ignoreCase} is false: then
     * {@code users} matches only {@code users} (and {@code db.users}), never {@code Users}.
     */
    public List<String> check(List<DbDiff.TableDiff> diffs, boolean ignoreCase) {
        List<String> out = new ArrayList<>();
        for (Item i : items) {
            boolean known = false;
            for (DbDiff.TableDiff d : diffs) known |= sameTable(i.table, d.table, ignoreCase);
            if (!known) out.add("expected " + i + ", but " + i.table + " is not in the snapshot");
        }
        for (DbDiff.TableDiff d : diffs) {
            for (String kind : new String[] {"inserted", "updated", "deleted"}) {
                Item want = null;
                for (Item i : items) if (i.kind.equals(kind) && sameTable(i.table, d.table, ignoreCase)) want = i;
                int actual = d.count(kind);
                boolean ok = want == null ? actual == 0 : want.matches(actual);
                if (!ok) {
                    String expected = want == null ? kind + " " + d.table + " == 0 (not in the expectation)" : want.toString();
                    out.add("expected " + expected + ", got " + actual + rows(d, kind));
                }
            }
        }
        return out;
    }

    /** {@code orders} matches {@code orders}, {@code ORDERS} and {@code public.orders}; a qualified name matches only itself. */
    static boolean sameTable(String expected, String table) {
        return sameTable(expected, table, true);
    }

    /** Δ221: as {@link #sameTable(String, String)}, case-sensitive unless {@code ignoreCase}. */
    static boolean sameTable(String expected, String table, boolean ignoreCase) {
        if (!ignoreCase) return expected.equals(table) || expected.indexOf('.') < 0 && table.endsWith("." + expected);
        if (expected.equalsIgnoreCase(table)) return true;
        return expected.indexOf('.') < 0 && table.toLowerCase(Locale.ROOT).endsWith("." + expected.toLowerCase(Locale.ROOT));
    }

    private static String rows(DbDiff.TableDiff d, String kind) {
        String text;
        if (kind.equals("updated")) {
            List<String> parts = new ArrayList<>();
            for (int k = 0; k < d.updated.size() && k < 3; k++) {
                DbDiff.Change c = d.updated.get(k);
                StringBuilder b = new StringBuilder("{");
                for (String col : c.columns) {
                    if (b.length() > 1) b.append(", ");
                    b.append(col).append(": ").append(c.before.get(col)).append(" -> ").append(c.after.get(col));
                }
                parts.add(b.append('}').toString());
            }
            if (parts.isEmpty()) return "";
            text = parts + (d.updated.size() > 3 ? " … (" + (d.updated.size() - 3) + " more)" : "");
        } else {
            List<java.util.Map<String, Object>> rows = kind.equals("inserted") ? d.inserted : d.deleted;
            if (rows.isEmpty()) return "";
            text = DbDiff.sample(rows, 3);
        }
        return ": " + DbMask.mask(Redactor.mask(text));
    }
}
