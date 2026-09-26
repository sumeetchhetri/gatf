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
package com.gatf.docs;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Δ190 — the rows of a seleasy data-provider loop, when they are known before a run (pure apart from reading files).
 *
 * <p>{@link #config} resolves {@code #provider} / {@code #p} names against the config's providers with inline values
 * ({@code InlineValueTestDataProvider}) or a csv file ({@code FileTestDataProvider}), and {@code #file <path> <vars>} csv
 * files. {@code #sql} / {@code #mongo} rows exist only at run time: they stay a note on the case. Δ175 data-matrix rows
 * plug in through {@link MatrixRows} (Δ190a).
 */
public interface DataRows {

    /** Rows of one loop, or null when they are not known before the run. */
    Table rows(String keyword, String spec, Path scriptFile);

    DataRows NONE = (k, s, f) -> null;

    /** A loop's rows. */
    final class Table {
        public final String source;
        public final List<String> columns = new ArrayList<String>();
        public final List<List<String>> rows = new ArrayList<List<String>>();

        public Table(String source) {
            this.source = source;
        }

        /** Δ190: values of credential columns (password, token, …) masked; other values with their tokens masked. */
        public void maskCredentials() {
            for (List<String> row : rows) {
                for (int i = 0; i < row.size(); i++) {
                    boolean secret = i < columns.size() && DocsRedact.sensitive(columns.get(i));
                    row.set(i, secret ? DocsRedact.MASK : DocsRedact.text(row.get(i)));
                }
            }
        }

        public String describe(int r) {
            StringBuilder b = new StringBuilder();
            List<String> row = rows.get(r);
            for (int i = 0; i < columns.size(); i++) {
                if (i > 0) b.append(", ");
                b.append(columns.get(i)).append('=').append(i < row.size() ? row.get(i) : "");
            }
            return b.toString();
        }
    }

    /**
     * Δ190a hook: Δ175 data-matrix rows of a case (profile × browser × data row) when that card merges. A non-null list
     * expands the case into one case per entry (its {@code variant} label), whatever {@code --data-rows} says.
     */
    interface MatrixRows {
        /** The variant labels of {@code doc}, e.g. {@code "staging/chrome/row 2"}; null = not a matrix case. */
        List<String> variants(TestDoc doc);

        MatrixRows NONE = d -> null;
    }

    /** Most rows read per loop (a docs sheet, not a data dump). */
    int MAX_ROWS = 500;

    /**
     * Config providers ({@code name → [className, properties, args...]}) and {@code #file} csv files resolved against
     * the script's folder, then {@code testDir}.
     */
    static DataRows config(Map<String, String[]> providers, File testDir) {
        return (kw, spec, script) -> {
            List<String> parts = tokens(spec);
            if (parts.isEmpty()) return null;
            if (kw.equals("#file")) {
                if (parts.size() != 2) return null;
                String path = parts.get(0), addl = "";
                if (path.contains("@")) {
                    addl = path.substring(path.indexOf('@') + 1);
                    path = path.substring(0, path.indexOf('@'));
                }
                File f = locate(path, script, testDir);
                if (f == null || !f.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) return null;
                return csv("data file " + path, f, Arrays.asList(parts.get(1).split(",")), addl);
            }
            if (!kw.matches("#provider|#p|#provider-sf|#p-sf|#optional|#o")) return null;
            String[] p = providers == null ? null : providers.get(parts.get(0));
            if (p == null) return null;
            String cls = p[0] == null ? "" : p[0];
            List<String> vars = new ArrayList<String>();
            for (String v : (p[1] == null ? "" : p[1]).split(",")) if (!v.trim().isEmpty()) vars.add(v.trim());
            if (vars.isEmpty()) return null;
            if (cls.endsWith("InlineValueTestDataProvider")) {
                Table t = new Table("data provider " + parts.get(0));
                t.columns.addAll(vars);
                int start = 2;
                boolean quoted = p.length > 2 && p[2] != null && p[2].trim().equalsIgnoreCase("quoted=true");
                if (quoted) start = 3;
                for (int j = start; j < p.length && t.rows.size() < MAX_ROWS; j++) {
                    if (p[j] == null) continue;
                    String a = p[j].trim();
                    String[] vals = quoted ? a.substring(1, Math.max(1, a.length() - 1)).split("\"[\\t ]*,[\\t ]*\"") : a.split(",");
                    List<String> row = new ArrayList<String>();
                    for (int i = 0; i < vars.size(); i++) row.add(i < vals.length ? vals[i] : "");
                    t.rows.add(row);
                }
                return range(t, parts);
            }
            if (cls.endsWith("FileTestDataProvider") && p.length > 3 && "csv".equalsIgnoreCase(p[3] == null ? "" : p[3].trim())) {
                File f = locate(p[2], script, testDir);
                if (f == null) return null;
                Table t = csv("data provider " + parts.get(0), f, vars, p.length > 4 && p[4] != null ? p[4] : "");
                return t == null ? null : range(t, parts);
            }
            return null;
        };
    }

    /** {@code #provider "name" from to} / {@code #provider "name" n}: the rows the loop actually visits. */
    private static Table range(Table t, List<String> parts) {
        try {
            if (parts.size() >= 3) {
                int a = Integer.parseInt(parts.get(1)), b = Integer.parseInt(parts.get(2));
                keep(t, a, b);
            } else if (parts.size() == 2) {
                int a = Integer.parseInt(parts.get(1));
                keep(t, a, a + 1);
            }
        } catch (NumberFormatException e) {
            // not an index range: all rows
        }
        return t;
    }

    private static void keep(Table t, int from, int to) {
        List<List<String>> k = new ArrayList<List<String>>();
        for (int i = Math.max(0, from); i < Math.min(to, t.rows.size()); i++) k.add(t.rows.get(i));
        t.rows.clear();
        t.rows.addAll(k);
    }

    private static Table csv(String source, File f, List<String> vars, String addl) {
        try {
            String a = addl == null ? "" : addl.trim().toLowerCase(Locale.ROOT);
            boolean header = a.matches("header=(true|yes|on|1)");
            char sep = a.startsWith("separator=") && addl.trim().length() > 10 ? addl.trim().charAt(10) : ',';
            List<String> lines = Files.readAllLines(f.toPath());
            Table t = new Table(source);
            for (String v : vars) t.columns.add(v.trim());
            for (int i = header ? 1 : 0; i < lines.size() && t.rows.size() < MAX_ROWS; i++) {
                if (lines.get(i).trim().isEmpty()) continue;
                List<String> cells = Sheets.splitCsvLine(lines.get(i), sep);
                List<String> row = new ArrayList<String>();
                for (int c = 0; c < t.columns.size(); c++) row.add(c < cells.size() ? cells.get(c) : "");
                t.rows.add(row);
            }
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    private static File locate(String path, Path script, File testDir) {
        if (path == null || path.trim().isEmpty()) return null;
        String p = SelDocs.unquote(path.trim());
        if (p.contains("$")) return null;   // a templated path is only known at run time
        File f = new File(p);
        if (f.isAbsolute()) return f.isFile() ? f : null;
        if (script != null && script.toAbsolutePath().getParent() != null) {
            File s = script.toAbsolutePath().getParent().resolve(p).toFile();
            if (s.isFile()) return s;
        }
        if (testDir != null && new File(testDir, p).isFile()) return new File(testDir, p);
        return null;
    }

    /** Space-separated tokens; a quoted token keeps its spaces (quotes removed). */
    static List<String> tokens(String s) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        char q = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q != 0) {
                if (c == q) q = 0;
                else cur.append(c);
            } else if (c == '"' || c == '\'') {
                q = c;
            } else if (c == ' ' || c == '\t') {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
