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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.db.DbException;
import com.gatf.db.SqlScript;

/**
 * Δ201: reads fixture files. The format follows the extension:
 * <ul>
 * <li>{@code .sql}: statements separated by top-level {@code ;} (JDBC data sources only);</li>
 * <li>{@code .json}: {@code {"orders": [{"id": 1, ...}, ...], "payments": [...]}} (tables/collections in order), or a
 *     bare array of rows for the table named after the file ({@code orders.json});</li>
 * <li>{@code .csv}: a header row, then one row per line, for the table named after the file (or the {@code table}
 *     argument). RFC 4180 quoting; an empty <i>unquoted</i> field is NULL, a quoted {@code ""} is an empty string.</li>
 * </ul>
 * Values are data, never SQL: they are bound when the rows are written.
 */
public final class FixtureLoader {

    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /** Fixture files larger than this are refused (they belong in a migration, not a test fixture). */
    public static final int MAX_CHARS = 16 * 1024 * 1024;

    private FixtureLoader() {
    }

    /**
     * @param fileName name or path of the file (the extension picks the format, the base name is the default table)
     * @param content  the file's text
     * @param table    table/collection for a bare JSON array or a CSV file; null = the file's base name
     */
    public static Fixture parse(String fileName, String content, String table) {
        if (fileName == null || content == null) throw new DbException("fixture file name and content are required");
        if (content.length() > MAX_CHARS) throw new DbException("fixture " + fileName + " is larger than " + MAX_CHARS + " characters");
        if (!content.isEmpty() && content.charAt(0) == '﻿') content = content.substring(1);
        String lower = fileName.toLowerCase(Locale.ROOT);
        String dflt = table != null && !table.trim().isEmpty() ? table.trim() : baseName(fileName);
        if (lower.endsWith(".sql")) return sql(fileName, content);
        if (lower.endsWith(".json")) return json(fileName, content, dflt);
        if (lower.endsWith(".csv")) return csv(fileName, content, dflt);
        throw new DbException("fixture " + fileName + ": use a .sql, .json or .csv file");
    }

    static String baseName(String fileName) {
        String f = fileName.replace('\\', '/');
        f = f.substring(f.lastIndexOf('/') + 1);
        int dot = f.lastIndexOf('.');
        return dot > 0 ? f.substring(0, dot) : f;
    }

    private static Fixture sql(String fileName, String content) {
        List<Fixture.Op> ops = new ArrayList<>();
        for (String stmt : SqlScript.split(content)) {
            ops.add(Fixture.Op.sql(stmt, SqlScript.writeTarget(stmt)));
        }
        if (ops.isEmpty()) throw new DbException("fixture " + fileName + " has no statements");
        return new Fixture(fileName, ops);
    }

    private static Fixture json(String fileName, String content, String dflt) {
        JsonNode root;
        try {
            root = JSON.readTree(content);
        } catch (Exception e) {
            throw new DbException("fixture " + fileName + " is not valid JSON: " + e.getMessage());
        }
        List<Fixture.Op> ops = new ArrayList<>();
        if (root == null || root.isMissingNode()) throw new DbException("fixture " + fileName + " is empty");
        if (root.isArray()) {
            rows(fileName, dflt, root, ops);
        } else if (root.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = root.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode v = e.getValue();
                if (v.isObject()) {
                    ops.add(Fixture.Op.row(e.getKey(), toMap(v)));
                } else if (v.isArray()) {
                    rows(fileName, e.getKey(), v, ops);
                } else {
                    throw new DbException("fixture " + fileName + ": \"" + e.getKey() + "\" must be an array of rows");
                }
            }
        } else {
            throw new DbException("fixture " + fileName + ": expected an object of tables or an array of rows");
        }
        return new Fixture(fileName, ops);
    }

    private static void rows(String fileName, String table, JsonNode arr, List<Fixture.Op> ops) {
        int i = 0;
        for (JsonNode row : arr) {
            if (!row.isObject()) {
                throw new DbException("fixture " + fileName + ": row " + i + " of " + table + " is not an object");
            }
            ops.add(Fixture.Op.row(table, toMap(row)));
            i++;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(JsonNode obj) {
        return JSON.convertValue(obj, LinkedHashMap.class);
    }

    private static Fixture csv(String fileName, String content, String table) {
        List<List<String>> records = parseCsv(content);
        if (records.isEmpty()) throw new DbException("fixture " + fileName + " has no header row");
        List<String> header = records.get(0);
        for (String h : header) {
            if (h == null || h.trim().isEmpty()) throw new DbException("fixture " + fileName + ": empty column name in the header");
        }
        List<Fixture.Op> ops = new ArrayList<>();
        for (int r = 1; r < records.size(); r++) {
            List<String> rec = records.get(r);
            if (rec.size() == 1 && rec.get(0) == null) continue;   // blank line
            if (rec.size() != header.size()) {
                throw new DbException("fixture " + fileName + ": line " + (r + 1) + " has " + rec.size()
                        + " fields, the header has " + header.size());
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (int c = 0; c < header.size(); c++) row.put(header.get(c).trim(), rec.get(c));
            ops.add(Fixture.Op.row(table, row));
        }
        return new Fixture(fileName, ops);
    }

    /** RFC 4180 records; an unquoted empty field is null, a quoted one is "". CRLF and LF both end a record. */
    static List<List<String>> parseCsv(String s) {
        List<List<String>> out = new ArrayList<>();
        List<String> rec = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean quoted = false;
        boolean wasQuoted = false;
        int n = s.length();
        int i = 0;
        boolean any = false;
        while (i < n) {
            char c = s.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < n && s.charAt(i + 1) == '"') { f.append('"'); i += 2; continue; }
                    quoted = false;
                    i++;
                    continue;
                }
                f.append(c);
                i++;
                continue;
            }
            if (c == '"' && f.length() == 0 && !wasQuoted) { quoted = true; wasQuoted = true; any = true; i++; continue; }
            if (c == ',') {
                rec.add(field(f, wasQuoted));
                f.setLength(0);
                wasQuoted = false;
                any = true;
                i++;
                continue;
            }
            if (c == '\r' || c == '\n') {
                rec.add(field(f, wasQuoted));
                out.add(rec);
                rec = new ArrayList<>();
                f.setLength(0);
                wasQuoted = false;
                any = false;
                if (c == '\r' && i + 1 < n && s.charAt(i + 1) == '\n') i++;
                i++;
                continue;
            }
            f.append(c);
            any = true;
            i++;
        }
        if (quoted) throw new DbException("CSV fixture has an unterminated quoted field");
        if (any || f.length() > 0 || !rec.isEmpty()) {
            rec.add(field(f, wasQuoted));
            out.add(rec);
        }
        return out;
    }

    private static String field(StringBuilder f, boolean wasQuoted) {
        if (!wasQuoted && f.length() == 0) return null;
        return f.toString();
    }
}
