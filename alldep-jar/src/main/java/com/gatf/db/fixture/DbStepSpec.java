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
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Δ201: the seleasy fixture and state-diff steps (the text after {@code db}):
 * <pre>
 * db seed     {dsn} {file .sql|.json|.csv} [into {table}] [tables {t1[(k1+k2)]},...]
 * db restore  {dsn} [tables {t1},...]
 * db teardown {dsn}
 * db snapshot {dsn} tables {t1[(key)]},... as {name}
 * db diff     {name} expect {inserted|updated|deleted} {table} [op] {n}, ... | none
 * </pre>
 * {@code dsn} and {@code file} may be quoted and may hold {@code ${...}} (evaluated at run time); table lists,
 * snapshot names and the expectation are literal and checked here, so a typo fails at parse time.
 */
public final class DbStepSpec {

    public static final List<String> VERBS = List.of("seed", "restore", "teardown", "snapshot", "diff");
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_\\-]*");

    public final String verb;
    public final String dsn;
    public final String file;
    public final String into;
    public final List<TableSpec> tables;
    public final String name;
    public final DiffExpect expect;

    private DbStepSpec(String verb, String dsn, String file, String into, List<TableSpec> tables, String name, DiffExpect expect) {
        this.verb = verb;
        this.dsn = dsn;
        this.file = file;
        this.into = into;
        this.tables = tables;
        this.name = name;
        this.expect = expect;
    }

    /** True for {@code db seed|restore|teardown|snapshot|diff ...} (the fixture family, not Δ185's query/assert). */
    public static boolean matches(String cmd) {
        if (cmd == null) return false;
        String l = cmd.trim().toLowerCase(Locale.ROOT);
        for (String v : VERBS) if (l.startsWith("db " + v + " ")) return true;
        return false;
    }

    /** @param text the step after {@code db } */
    public static DbStepSpec parse(String text) {
        List<String> t = tokens(text == null ? "" : text.trim());
        if (t.isEmpty()) throw new IllegalArgumentException("db: expected seed, restore, teardown, snapshot or diff");
        String verb = t.get(0).toLowerCase(Locale.ROOT);
        if (!VERBS.contains(verb)) throw new IllegalArgumentException("db " + t.get(0) + ": expected seed, restore, teardown, snapshot or diff");
        if (t.size() < 2) throw new IllegalArgumentException("db " + verb + ": a data source name is required");
        switch (verb) {
        case "seed": {
            if (t.size() < 3) throw new IllegalArgumentException("db seed: usage db seed {dsn} {file} [into {table}] [tables {t1},...]");
            String into = null;
            List<TableSpec> tables = new ArrayList<>();
            int i = 3;
            while (i < t.size()) {
                String kw = t.get(i).toLowerCase(Locale.ROOT);
                if (kw.equals("into") && i + 1 < t.size() && into == null) {
                    into = t.get(i + 1);
                    i += 2;
                } else if (kw.equals("tables") && i + 1 < t.size() && tables.isEmpty()) {
                    int end = until(t, i + 1, "into");
                    tables = TableSpec.parseList(join(t, i + 1, end));
                    i = end;
                } else {
                    throw new IllegalArgumentException("db seed: unexpected '" + t.get(i) + "'; usage db seed {dsn} {file} [into {table}] [tables {t1},...]");
                }
            }
            if (into != null && !into.matches(TableSpec.NAME)) throw new IllegalArgumentException("db seed: bad table name after into: " + into);
            return new DbStepSpec(verb, t.get(1), t.get(2), into, tables, null, null);
        }
        case "restore": {
            List<TableSpec> tables = new ArrayList<>();
            if (t.size() > 2) {
                if (!t.get(2).equalsIgnoreCase("tables") || t.size() < 4) throw new IllegalArgumentException("db restore: usage db restore {dsn} [tables {t1},...]");
                tables = TableSpec.parseList(join(t, 3, t.size()));
            }
            return new DbStepSpec(verb, t.get(1), null, null, tables, null, null);
        }
        case "teardown":
            if (t.size() > 2) throw new IllegalArgumentException("db teardown: usage db teardown {dsn}");
            return new DbStepSpec(verb, t.get(1), null, null, new ArrayList<>(), null, null);
        case "snapshot": {
            int as = -1;
            for (int i = 2; i < t.size(); i++) if (t.get(i).equalsIgnoreCase("as")) as = i;
            if (t.size() < 6 || !t.get(2).equalsIgnoreCase("tables") || as < 4 || as != t.size() - 2) {
                throw new IllegalArgumentException("db snapshot: usage db snapshot {dsn} tables {t1},... as {name}");
            }
            String name = t.get(as + 1);
            if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("db snapshot: bad snapshot name " + name);
            List<TableSpec> tables = TableSpec.parseList(join(t, 3, as));
            if (tables.isEmpty()) throw new IllegalArgumentException("db snapshot: at least one table is required");
            return new DbStepSpec(verb, t.get(1), null, null, tables, name, null);
        }
        default: {   // diff
            String name = t.get(1);
            if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("db diff: bad snapshot name " + name);
            if (t.size() < 4 || !t.get(2).equalsIgnoreCase("expect")) {
                throw new IllegalArgumentException("db diff: usage db diff {name} expect inserted {table} {n}, ... | none");
            }
            DiffExpect e = DiffExpect.parse(join(t, 3, t.size()));
            return new DbStepSpec(verb, null, null, null, new ArrayList<>(), name, e);
        }
        }
    }

    /** The canonical step (after {@code db }), quoting the data source and the file. */
    public String toCmd() {
        StringBuilder b = new StringBuilder(verb);
        switch (verb) {
        case "seed":
            b.append(' ').append(q(dsn)).append(' ').append(q(file));
            if (into != null) b.append(" into ").append(into);
            if (!tables.isEmpty()) b.append(" tables ").append(TableSpec.toSpec(tables));
            break;
        case "restore":
            b.append(' ').append(q(dsn));
            if (!tables.isEmpty()) b.append(" tables ").append(TableSpec.toSpec(tables));
            break;
        case "teardown":
            b.append(' ').append(q(dsn));
            break;
        case "snapshot":
            b.append(' ').append(q(dsn)).append(" tables ").append(TableSpec.toSpec(tables)).append(" as ").append(name);
            break;
        default:
            b.append(' ').append(name).append(" expect ").append(expect.toSpec());
        }
        return b.toString();
    }

    private static String q(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static int until(List<String> t, int from, String stop) {
        int i = from;
        while (i < t.size() && !t.get(i).equalsIgnoreCase(stop)) i++;
        return i;
    }

    private static String join(List<String> t, int from, int to) {
        return String.join(" ", t.subList(from, to));
    }

    /** Whitespace-separated tokens; {@code "..."} and {@code '...'} group (backslash escapes the quote). */
    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            StringBuilder b = new StringBuilder();
            if (c == '"' || c == '\'') {
                int j = i + 1;
                boolean closed = false;
                while (j < n) {
                    char d = s.charAt(j);
                    if (d == '\\' && j + 1 < n && (s.charAt(j + 1) == c || s.charAt(j + 1) == '\\')) { b.append(s.charAt(j + 1)); j += 2; continue; }
                    if (d == c) { closed = true; j++; break; }
                    b.append(d);
                    j++;
                }
                if (!closed) throw new IllegalArgumentException("db: unterminated quote");
                out.add(b.toString());
                i = j;
                continue;
            }
            int j = i;
            while (j < n && !Character.isWhitespace(s.charAt(j))) j++;
            out.add(s.substring(i, j));
            i = j;
        }
        return out;
    }
}
