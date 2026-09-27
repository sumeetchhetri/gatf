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
package com.gatf.executor.matrix;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.ShardSplitter;

/**
 * Δ175: what {@code gatf test --matrix <spec>} runs: a matrix of environment profiles, browsers and data rows.
 *
 * <p>The spec is a JSON file:
 * <pre>
 * { "mode": "cartesian",                      // or "zip"
 *   "profiles": ["dev", "staging"],
 *   "browsers": ["chrome", "firefox"],
 *   "data": { "file": "data/users.csv", "header": true, "idColumn": "user" },
 *   "maxRows": 256 }
 * </pre>
 * or an inline form, {@code profiles=dev,staging;browsers=chrome,firefox;mode=zip}. {@code data} is one of
 * {@code {"rows": [{...}, ...]}} (inline), {@code {"file": "x.csv", "header": true, "columns": [...], "separator": ","}}
 * or {@code {"provider": "name"}} (a config data provider whose rows are known before the run: inline values or a csv
 * file). {@code idColumn} names the column whose value keys the row (default: its 1-based number).
 *
 * <p>{@code cartesian} runs every combination (profiles outermost, data innermost); {@code zip} pairs the axes by
 * position (all axes the same length; a one-value axis applies to every row). Pure apart from reading the data file.
 */
public final class MatrixSpec {

    public static final String CARTESIAN = "cartesian", ZIP = "zip";
    /** Default and hard ceiling for the number of rows a matrix may expand to. */
    public static final int DEFAULT_MAX_ROWS = 256, MAX_ROWS = 4096;

    public String mode = CARTESIAN;
    public final List<String> profiles = new ArrayList<String>(), browsers = new ArrayList<String>();
    /** Data rows (column → value), resolved; empty = no data axis. */
    public final List<Map<String, String>> data = new ArrayList<Map<String, String>>();
    /** Column whose value keys a data row; null = its 1-based number. */
    public String idColumn;
    public int maxRows = DEFAULT_MAX_ROWS;
    /** Minutes a row's process may run before it is stopped and the row fails; 0 = no limit. */
    public int rowTimeoutMinutes;
    /** Where the data came from (for messages): "inline rows", "data file x.csv", "data provider users". */
    public String dataSource;

    /** A data provider lookup: name → rows (column → value), or null when its rows are only known at run time. */
    public interface Providers {
        List<Map<String, String>> rows(String name);
    }

    private static final ObjectMapper OM = new ObjectMapper();

    /**
     * Parses {@code spec}: a path to a JSON file (resolved against {@code cwd}), inline JSON, or the {@code k=v;k=v} form.
     * Data files resolve against {@code dataDir} first, then {@code cwd}. Throws IllegalArgumentException with a
     * message that names the problem (never a data value).
     */
    public static MatrixSpec parse(String spec, File cwd, File dataDir, Providers providers) {
        if (spec == null || spec.trim().isEmpty()) throw new IllegalArgumentException("--matrix needs a spec file or profiles=..;browsers=..");
        String s = spec.trim();
        File f = new File(s);
        if (!f.isAbsolute() && cwd != null) f = new File(cwd, s);
        try {
            if (s.startsWith("{")) return fromJson(OM.readTree(s), cwd, dataDir, providers);
            if (f.isFile()) return fromJson(OM.readTree(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)), cwd, dataDir, providers);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("--matrix: " + (s.startsWith("{") ? "inline JSON" : f.getName()) + " is not valid JSON (" + e.getClass().getSimpleName() + ")");
        }
        if (s.contains("=")) return inline(s);
        throw new IllegalArgumentException("--matrix: no such spec file: " + s);
    }

    static MatrixSpec inline(String s) {
        MatrixSpec m = new MatrixSpec();
        for (String part : s.split(";")) {
            if (part.trim().isEmpty()) continue;
            int eq = part.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("--matrix: expected key=value, got '" + part.trim() + "'");
            String k = part.substring(0, eq).trim().toLowerCase(Locale.ROOT), v = part.substring(eq + 1).trim();
            switch (k) {
                case "profile": case "profiles": m.profiles.addAll(list(v)); break;
                case "browser": case "browsers": m.browsers.addAll(list(v)); break;
                case "mode": m.mode = mode(v); break;
                case "maxrows": m.maxRows = maxRows(v); break;
                default: throw new IllegalArgumentException("--matrix: unknown key '" + k + "' (inline form: profiles, browsers, mode, maxRows; data needs a spec file)");
            }
        }
        m.validate();
        return m;
    }

    static MatrixSpec fromJson(JsonNode n, File cwd, File dataDir, Providers providers) {
        if (n == null || !n.isObject()) throw new IllegalArgumentException("--matrix: the spec must be a JSON object");
        MatrixSpec m = new MatrixSpec();
        for (Iterator<String> it = n.fieldNames(); it.hasNext();) {
            String k = it.next();
            if (!k.matches("mode|profiles?|browsers?|data|maxRows|idColumn|rowTimeoutMinutes|description|\\$schema")) {
                throw new IllegalArgumentException("--matrix: unknown key '" + k + "' (use mode, profiles, browsers, data, idColumn, maxRows, rowTimeoutMinutes)");
            }
        }
        if (n.hasNonNull("mode")) m.mode = mode(n.get("mode").asText());
        if (n.hasNonNull("maxRows")) m.maxRows = maxRows(n.get("maxRows").asText());
        if (n.hasNonNull("rowTimeoutMinutes")) {
            int t = n.get("rowTimeoutMinutes").asInt(-1);
            if (t < 0 || t > 24 * 60) throw new IllegalArgumentException("--matrix: rowTimeoutMinutes must be 0..1440");
            m.rowTimeoutMinutes = t;
        }
        m.profiles.addAll(strings(n.has("profiles") ? n.get("profiles") : n.get("profile"), "profiles"));
        m.browsers.addAll(strings(n.has("browsers") ? n.get("browsers") : n.get("browser"), "browsers"));
        JsonNode d = n.get("data");
        String idCol = n.hasNonNull("idColumn") ? n.get("idColumn").asText() : null;
        if (d != null && !d.isNull()) {
            if (d.isArray()) d = OM.createObjectNode().set("rows", d);
            if (!d.isObject()) throw new IllegalArgumentException("--matrix: data must be {rows|file|provider: ...}");
            if (d.hasNonNull("idColumn")) idCol = d.get("idColumn").asText();
            int kinds = (d.has("rows") ? 1 : 0) + (d.has("file") ? 1 : 0) + (d.has("provider") ? 1 : 0);
            if (kinds != 1) throw new IllegalArgumentException("--matrix: data needs exactly one of rows, file or provider");
            if (d.has("rows")) {
                m.dataSource = "inline rows";
                if (!d.get("rows").isArray()) throw new IllegalArgumentException("--matrix: data.rows must be an array of objects");
                for (JsonNode r : d.get("rows")) {
                    if (!r.isObject()) throw new IllegalArgumentException("--matrix: data.rows must be an array of objects");
                    Map<String, String> row = new LinkedHashMap<String, String>();
                    for (Iterator<Map.Entry<String, JsonNode>> it = r.fields(); it.hasNext();) {
                        Map.Entry<String, JsonNode> e = it.next();
                        row.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().isValueNode() ? e.getValue().asText() : e.getValue().toString());
                    }
                    m.data.add(row);
                }
            } else if (d.has("file")) {
                String path = d.get("file").asText("");
                m.dataSource = "data file " + new File(path).getName();
                File file = locate(path, dataDir, cwd);
                if (file == null) throw new IllegalArgumentException("--matrix: data file not found: " + path);
                List<String> cols = strings(d.get("columns"), "data.columns");
                String sep = d.hasNonNull("separator") ? d.get("separator").asText(",") : ",";
                if (sep.length() != 1) throw new IllegalArgumentException("--matrix: data.separator must be one character");
                boolean header = d.has("header") ? d.get("header").asBoolean(true) : cols.isEmpty();
                m.data.addAll(csv(file, cols, header, sep.charAt(0)));
            } else {
                String name = d.get("provider").asText("");
                m.dataSource = "data provider " + name;
                List<Map<String, String>> rows = providers == null ? null : providers.rows(name);
                if (rows == null) {
                    throw new IllegalArgumentException("--matrix: data provider '" + name + "' is not declared, or its rows are only known at run time "
                            + "(#sql / #mongo / custom providers); use an inline-value or csv-file provider, data.file or data.rows");
                }
                if (rows.size() >= com.gatf.docs.DataRows.MAX_ROWS) {
                    throw new IllegalArgumentException("--matrix: data provider '" + name + "' has " + com.gatf.docs.DataRows.MAX_ROWS
                            + " or more rows, more than a provider axis reads; use data.file for larger tables");
                }
                m.data.addAll(rows);
            }
            if (m.data.isEmpty()) throw new IllegalArgumentException("--matrix: " + m.dataSource + " has no rows");
        }
        m.idColumn = idCol == null || idCol.trim().isEmpty() ? null : idCol.trim();
        m.validate();
        return m;
    }

    private void validate() {
        if (profiles.isEmpty() && browsers.isEmpty() && data.isEmpty()) throw new IllegalArgumentException("--matrix: the matrix has no axis (profiles, browsers or data)");
        dupes(profiles, "profiles");
        dupes(browsers, "browsers");
        for (String p : profiles) com.gatf.executor.env.EnvProfiles.checkName(p, "--matrix profiles");
        for (String b : browsers) if (b.trim().isEmpty()) throw new IllegalArgumentException("--matrix: a browser name is blank");
        if (idColumn != null) {
            Set<String> seen = new LinkedHashSet<String>();
            for (int i = 0; i < data.size(); i++) {
                String v = data.get(i).get(idColumn);
                if (v == null || v.trim().isEmpty()) throw new IllegalArgumentException("--matrix: data row " + (i + 1) + " has no value in idColumn '" + idColumn + "'");
                if (!seen.add(v.trim().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("--matrix: idColumn '" + idColumn + "' repeats a value (data row " + (i + 1) + "); row ids must be unique, ignoring case");
                }
            }
        }
    }

    /** The rows, in expansion order. Throws IllegalArgumentException for a zip of unequal axes or too many rows. */
    public List<MatrixRow> expand() {
        List<String> ps = profiles.isEmpty() ? single() : profiles, bs = browsers.isEmpty() ? single() : browsers;
        int dn = data.isEmpty() ? 1 : data.size();
        List<MatrixRow> out = new ArrayList<MatrixRow>();
        if (ZIP.equals(mode)) {
            int n = 1;
            for (int len : new int[] { profiles.size(), browsers.size(), data.size() }) {
                if (len <= 1) continue;
                if (n > 1 && len != n) throw new IllegalArgumentException("--matrix: mode zip needs axes of the same length (or one value); got profiles "
                        + profiles.size() + ", browsers " + browsers.size() + ", data " + data.size());
                n = len;
            }
            check(n);
            for (int i = 0; i < n; i++) {
                out.add(row(out.size(), ps.get(ps.size() == 1 ? 0 : i), bs.get(bs.size() == 1 ? 0 : i), data.isEmpty() ? -1 : (data.size() == 1 ? 0 : i)));
            }
        } else {
            check((long) ps.size() * bs.size() * dn);
            for (String p : ps) for (String b : bs) for (int d = 0; d < dn; d++) out.add(row(out.size(), p, b, data.isEmpty() ? -1 : d));
        }
        Set<String> ids = new LinkedHashSet<String>();
        // ignoring case: the row folders must not clash on Windows / macOS file systems
        for (MatrixRow r : out) if (!ids.add(r.id.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("--matrix: two rows have the same id '" + r.id + "' (ignoring case)");
        return out;
    }

    /** The rows this shard runs: rows are dealt by their stable id ({@link ShardSplitter#assign}), order kept. */
    public static List<MatrixRow> shard(List<MatrixRow> rows, ShardSplitter shard) {
        if (shard == null) return rows;
        List<String> ids = new ArrayList<String>();
        for (MatrixRow r : rows) ids.add(r.id);
        Map<String, Integer> a = ShardSplitter.assign(ids, shard.total);
        List<MatrixRow> out = new ArrayList<MatrixRow>();
        for (MatrixRow r : rows) if (a.get(r.id) == shard.index) out.add(r);
        return out;
    }

    private MatrixRow row(int index, String p, String b, int d) {
        Map<String, String> values = d < 0 ? null : data.get(d);
        String key = d < 0 ? null : idColumn != null ? values.get(idColumn).trim() : String.valueOf(d + 1);
        return new MatrixRow(index, p, b, key, values, idColumn == null);
    }

    private void check(long n) {
        if (n > Math.min(maxRows, MAX_ROWS)) throw new IllegalArgumentException("--matrix: " + n + " rows exceed maxRows " + Math.min(maxRows, MAX_ROWS));
    }

    private static List<String> single() {
        List<String> l = new ArrayList<String>();
        l.add(null);
        return l;
    }

    private static String mode(String v) {
        String m = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        if (!m.equals(CARTESIAN) && !m.equals(ZIP)) throw new IllegalArgumentException("--matrix: mode must be cartesian or zip, got '" + v + "'");
        return m;
    }

    private static int maxRows(String v) {
        try {
            int n = Integer.parseInt(v.trim());
            if (n < 1 || n > MAX_ROWS) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--matrix: maxRows must be 1.." + MAX_ROWS);
        }
    }

    private static List<String> list(String v) {
        List<String> out = new ArrayList<String>();
        for (String x : v.split(",")) if (!x.trim().isEmpty()) out.add(x.trim());
        return out;
    }

    private static List<String> strings(JsonNode n, String what) {
        List<String> out = new ArrayList<String>();
        if (n == null || n.isNull()) return out;
        if (n.isTextual()) return list(n.asText());
        if (!n.isArray()) throw new IllegalArgumentException("--matrix: " + what + " must be an array of names");
        for (JsonNode x : n) {
            if (!x.isValueNode() || x.asText().trim().isEmpty()) throw new IllegalArgumentException("--matrix: " + what + " must be an array of non-blank names");
            out.add(x.asText().trim());
        }
        return out;
    }

    private static void dupes(List<String> l, String what) {
        Set<String> s = new LinkedHashSet<String>();
        for (String x : l) if (!s.add(x.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("--matrix: " + what + " lists '" + x + "' twice");
    }

    private static File locate(String path, File dataDir, File cwd) {
        if (path == null || path.trim().isEmpty()) return null;
        File f = new File(path.trim());
        if (f.isAbsolute()) return f.isFile() ? f : null;
        for (File base : new File[] { dataDir, cwd }) {
            if (base != null && new File(base, path.trim()).isFile()) return new File(base, path.trim());
        }
        return null;
    }

    /** CSV rows (quoted cells, doubled quotes); {@code cols} empty = the header row names the columns. */
    static List<Map<String, String>> csv(File f, List<String> cols, boolean header, char sep) {
        List<String> lines;
        try {
            lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalArgumentException("--matrix: data file " + f.getName() + " is not readable (" + e.getClass().getSimpleName() + ")");
        }
        List<String> names = new ArrayList<String>(cols);
        List<Map<String, String>> out = new ArrayList<Map<String, String>>();
        boolean first = true;
        for (String line : lines) {
            if (first && line.startsWith("﻿")) line = line.substring(1);
            if (line.trim().isEmpty()) continue;
            List<String> cells = cells(line, sep);
            if (first && header) {
                first = false;
                if (names.isEmpty()) for (String c : cells) names.add(c.trim());
                continue;
            }
            first = false;
            if (names.isEmpty()) throw new IllegalArgumentException("--matrix: data file " + f.getName() + " needs a header row or data.columns");
            Map<String, String> row = new LinkedHashMap<String, String>();
            for (int i = 0; i < names.size(); i++) row.put(names.get(i), i < cells.size() ? cells.get(i) : "");
            out.add(row);
            if (out.size() > MAX_ROWS) throw new IllegalArgumentException("--matrix: data file " + f.getName() + " has more than " + MAX_ROWS + " rows");
        }
        return out;
    }

    static List<String> cells(String line, char sep) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (c == '"') q = false;
                else cur.append(c);
            } else if (c == '"' && cur.length() == 0) {
                q = true;
            } else if (c == sep) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }
}
