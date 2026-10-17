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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Δ200: ClickHouse over its native HTTP interface (port 8123), beside the JDBC route.
 *
 * <p>Reads run as {@code POST /?database=..&readonly=2&param_..} with the SQL as the body and {@code FORMAT JSON}
 * appended (unless the statement names a format); rows come from {@code data}, columns from {@code meta}. 64-bit
 * integers come back as numbers ({@code output_format_json_quote_64bit_integers=0}) unless a setting says otherwise.
 * Only a single read statement is accepted ({@link SqlKind#isReadOnlySafe}), and the server enforces it too with
 * {@code readonly=2} (turn that off with {@code readonlySetting=false} for a user whose profile is already
 * {@code readonly=1}; then no setting at all is sent by default, and quoted 64-bit integers are converted from the
 * column types). Literals take backslash escapes; markers inside them and inside comments are ignored.
 *
 * <p>Binds are ClickHouse <b>query parameters</b>, sent as {@code param_<name>} and never spliced:
 * <ul>
 * <li>native {@code {name:Type}} placeholders take named values;</li>
 * <li>{@code ?} (positional) and {@code :name} (named) become {@code {pN:Type}}, the type from the Java value
 *     ({@code Int64}, {@code Float64}, {@code Bool}, else {@code String}; null is {@code Nullable(String)}).</li>
 * </ul>
 * Settings: every option {@code setting.<name>=<value>} is sent as a URL setting on each request.
 * Auth: {@code X-ClickHouse-User} / {@code X-ClickHouse-Key} headers (never in the URL).
 * Writes ({@code allowWrites=true}): the count is {@code written_rows} from {@code X-ClickHouse-Summary}, or -1.
 */
public class ClickHouseDbProvider extends HttpDbProvider {

    private static final Pattern NATIVE = Pattern.compile("\\{\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*([^{}]+?)\\s*\\}");
    private static final Pattern FORMAT = Pattern.compile("(?is).*\\bFORMAT\\s+([A-Za-z0-9_]+)\\s*;?\\s*$");
    private static final Pattern WIDE_INT = Pattern.compile("(?:Nullable\\(|LowCardinality\\()*U?Int(?:64|128|256)\\)*");
    private static final Pattern SETTING_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final Map<String, String> settings = new LinkedHashMap<>();
    private String database;
    private boolean readonlySetting;

    public ClickHouseDbProvider() {
        this(null);
    }

    /** For tests: a fake transport. */
    public ClickHouseDbProvider(Transport transport) {
        super(transport);
    }

    @Override
    public String kind() {
        return "clickhouse";
    }

    @Override
    protected void configure(DbConfig cfg) {
        database = cfg.option("database", null);
        readonlySetting = boolOption(cfg, "readonlySetting", true);
        settings.clear();
        // a readonly=1 profile can't change any setting, so with readonlySetting=false nothing is added; 64-bit
        // integers then arrive quoted and are turned into numbers from the column types instead
        if (readonlySetting) settings.put("output_format_json_quote_64bit_integers", "0");
        for (Map.Entry<String, String> e : cfg.options().entrySet()) {
            if (e.getKey().startsWith("setting.")) {
                String name = e.getKey().substring("setting.".length());
                if (!SETTING_NAME.matcher(name).matches() || name.startsWith("param_") || name.equals("query")
                        || name.equals("readonly") || name.equals("database") || name.equals("user") || name.equals("password")) {
                    throw new DbException("ClickHouse data source " + cfg.name() + ": setting not allowed: " + name);
                }
                settings.put(name, e.getValue());
            }
        }
    }

    /** A statement with its {@code param_*} values. */
    static final class Bound {
        final String sql;
        final Map<String, String> params;

        Bound(String sql, Map<String, String> params) {
            this.sql = sql;
            this.params = params;
        }
    }

    /**
     * Rewrites {@code ?} and {@code :name} into {@code {pN:Type}} and collects values for those and for native
     * {@code {name:Type}} placeholders. Literals, quoted identifiers and comments are skipped, as are {@code ::} casts,
     * {@code :=} and a {@code :} glued to a word (the {@link SqlBinder} rules).
     */
    static Bound bind(String sql, List<Object> positional, Function<String, Optional<Object>> named, boolean strict) {
        StringBuilder out = new StringBuilder(sql.length() + 16);
        Map<String, String> params = new LinkedHashMap<>();
        int nextPos = 0;
        int slot = 0;
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = skip(sql, i);
            if (j != i) {
                out.append(sql, i, j);
                i = j;
                continue;
            }
            char c = sql.charAt(i);
            if (c == '{') {
                Matcher m = NATIVE.matcher(sql);
                m.region(i, n);
                if (m.lookingAt()) {
                    String name = m.group(1);
                    if (!params.containsKey("param_" + name)) {
                        Optional<Object> v = named == null ? Optional.empty() : named.apply(name);
                        if (v != null && v.isPresent()) {
                            params.put("param_" + name, text(v.get() == DbValues.NULL ? null : v.get()));
                        } else if (strict) {
                            throw new DbException("No value bound for {" + name + ":" + m.group(2) + "}");
                        }
                    }
                    out.append(sql, i, m.end());
                    i = m.end();
                    continue;
                }
            }
            if (c == '?' && positional != null) {
                if (nextPos >= positional.size()) {
                    throw new DbException("Statement has more ? markers than the " + positional.size() + " values bound");
                }
                Object v = positional.get(nextPos++);
                slot = add(out, params, slot, v == DbValues.NULL ? null : v);
                i++;
                continue;
            }
            if (c == ':' && i + 1 < n) {
                char d = sql.charAt(i + 1);
                char p = i > 0 ? sql.charAt(i - 1) : ' ';
                if (d == ':') { out.append("::"); i += 2; continue; }
                if (d == '=' || p == ':' || SqlLexer.isIdentPart(p) || !SqlLexer.isIdentStart(d)) {
                    out.append(c);
                    i++;
                    continue;
                }
                int k = i + 1;
                while (k < n && SqlLexer.isIdentPart(sql.charAt(k))) k++;
                String name = sql.substring(i + 1, k);
                Optional<Object> v = named == null ? Optional.empty() : named.apply(name);
                if (v == null || !v.isPresent()) {
                    if (strict) throw new DbException("No value bound for :" + name);
                    out.append(sql, i, k);
                } else {
                    slot = add(out, params, slot, v.get() == DbValues.NULL ? null : v.get());
                }
                i = k;
                continue;
            }
            out.append(c);
            i++;
        }
        if (positional != null && nextPos != positional.size()) {
            throw new DbException("Statement has " + nextPos + " ? markers but " + positional.size() + " values were bound");
        }
        return new Bound(out.toString(), params);
    }

    /**
     * If a ClickHouse string literal, quoted name or comment starts at {@code i}, the index past it; else {@code i}.
     * ClickHouse strings take backslash escapes as well as doubled quotes ({@code 'a\\'b'}, {@code 'a''b'}).
     */
    static int skip(String s, int i) {
        int n = s.length();
        char c = s.charAt(i);
        char d = i + 1 < n ? s.charAt(i + 1) : 0;
        if (c == '-' && d == '-') {
            int e = s.indexOf('\n', i);
            return e < 0 ? n : e;
        }
        if (c == '/' && d == '*') {
            int e = s.indexOf("*/", i + 2);
            return e < 0 ? n : e + 2;
        }
        if (c == '\'' || c == '"' || c == '`') {
            int j = i + 1;
            while (j < n) {
                char x = s.charAt(j);
                if (x == '\\') { j += 2; continue; }
                if (x == c) {
                    if (j + 1 < n && s.charAt(j + 1) == c) { j += 2; continue; }
                    return j + 1;
                }
                j++;
            }
            return n;
        }
        return i;
    }

    /**
     * The statement with every literal emptied ({@code ''}), every quoted name replaced by {@code q} and every
     * comment by a space, so the shared {@link SqlKind} checks (which don't know backslash escapes) see only code.
     */
    static String codeOnly(String sql) {
        StringBuilder b = new StringBuilder(sql.length());
        int n = sql.length();
        int i = 0;
        while (i < n) {
            int j = skip(sql, i);
            if (j == i) {
                b.append(sql.charAt(i++));
                continue;
            }
            char c = sql.charAt(i);
            b.append(c == '\'' ? "''" : c == '"' || c == '`' ? "q" : " ");
            i = j;
        }
        return b.toString();
    }

    private static int add(StringBuilder out, Map<String, String> params, int slot, Object v) {
        int s = slot + 1;
        String name = "gatf_p" + s;
        out.append('{').append(name).append(':').append(type(v)).append('}');
        params.put("param_" + name, text(v));
        return s;
    }

    static String type(Object v) {
        if (v == null) return "Nullable(String)";
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte || v instanceof BigInteger) return "Int64";
        if (v instanceof Double || v instanceof Float || v instanceof BigDecimal) return "Float64";
        if (v instanceof Boolean) return "Bool";
        return "String";
    }

    /** A parameter value in ClickHouse's escaped text form; null is {@code \N}. */
    static String text(Object v) {
        if (v == null) return "\\N";
        String s = v instanceof BigDecimal ? ((BigDecimal) v).toPlainString() : DbValues.asString(v);
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\': b.append("\\\\"); break;
                case '\t': b.append("\\t"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\0': b.append("\\0"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private String url(Map<String, String> params, boolean readOnly) {
        StringBuilder u = new StringBuilder("/?");
        Map<String, String> all = new LinkedHashMap<>();
        if (database != null) all.put("database", database);
        all.putAll(settings);
        if (readOnly && readonlySetting) all.put("readonly", "2");
        all.putAll(params);
        boolean first = true;
        for (Map.Entry<String, String> e : all.entrySet()) {
            if (!first) u.append('&');
            first = false;
            u.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return u.toString();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "text/plain; charset=UTF-8");
        if (user != null) h.put("X-ClickHouse-User", user);
        if (password != null) h.put("X-ClickHouse-Key", password);
        return h;
    }

    private static String stripSemicolon(String sql) {
        String s = sql.trim();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).trim();
        return s;
    }

    @Override
    public DbResult query(DbQuery q) {
        checkOpen();
        String text = stripSemicolon(q.text());
        if (!SqlKind.isReadOnlySafe(codeOnly(text))) {
            throw new DbException("Only a single read statement (SELECT, WITH, SHOW, DESCRIBE, EXPLAIN) runs as a ClickHouse query: " + q);
        }
        long t0 = System.nanoTime();
        Bound b = bind(text, q.positional(), q.named(), q.strict());
        Matcher fm = FORMAT.matcher(codeOnly(b.sql));
        boolean named = fm.matches();
        boolean json = !named || fm.group(1).equalsIgnoreCase("JSON");
        String body = named ? b.sql : b.sql + "\nFORMAT JSON";
        Response r = expectOk(send("POST", uri(url(b.params, true)), headers(), body.getBytes(StandardCharsets.UTF_8),
                timeout(q), "Query"), "Query");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!json) {
            // a user-chosen format: one row per line, column "line"
            for (String line : r.text().split("\\r?\\n")) {
                if (line.isEmpty()) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("line", line);
                rows.add(row);
                if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
            }
            return result(rows, t0);
        }
        JsonNode res = json(r, "Query");
        List<String> cols = new ArrayList<>();
        Map<String, Boolean> wide = new LinkedHashMap<>();
        for (JsonNode m : res.path("meta")) {
            cols.add(m.path("name").asText());
            wide.put(m.path("name").asText(), WIDE_INT.matcher(m.path("type").asText("")).matches());
        }
        for (JsonNode d : res.path("data")) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String c : cols) {
                JsonNode v = d.get(c);
                row.put(c, wide.get(c) && v != null && v.isTextual() ? DynamoDbProvider.number(v.asText()) : toJava(v));
            }
            rows.add(row);
            if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public long execute(DbQuery q) {
        return execute(q, Map.of());
    }

    /**
     * Δ213: a write with extra per-request settings (fixtures send {@code mutations_sync} so an {@code ALTER TABLE
     * ... DELETE} has finished when the call returns). Setting names follow the {@code setting.} option rules.
     */
    public long execute(DbQuery q, Map<String, String> extraSettings) {
        checkWritable(q);
        String text = stripSemicolon(q.text());
        if (SqlKind.isMultiStatement(codeOnly(text))) throw new DbException("One statement per ClickHouse write: " + q);
        Bound b = bind(text, q.positional(), q.named(), q.strict());
        Map<String, String> params = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : extraSettings.entrySet()) params.put(checkSetting(e.getKey()), e.getValue());
        params.putAll(b.params);
        Response r = expectOk(send("POST", uri(url(params, false)), headers(), b.sql.getBytes(StandardCharsets.UTF_8),
                timeout(q), "Write"), "Write");
        return writtenRows(r);
    }

    /** One table name, optionally {@code database.}-qualified, plain identifiers only. */
    private static final Pattern TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    private String checkSetting(String name) {
        if (!SETTING_NAME.matcher(name).matches() || name.startsWith("param_") || name.equals("query")
                || name.equals("readonly") || name.equals("database") || name.equals("user") || name.equals("password")) {
            throw new DbException("ClickHouse data source " + config.name() + ": setting not allowed: " + name);
        }
        return name;
    }

    /**
     * Δ213: fixture seed: {@code INSERT INTO <table> FORMAT JSONEachRow}. The statement goes in the {@code query} URL
     * parameter and the rows, serialised by Jackson, are the request body: they are data that ClickHouse parses as
     * JSON, never SQL text. Needs {@code allowWrites=true}. Returns {@code written_rows}, or -1.
     */
    public long insertJsonEachRow(String table, List<Map<String, Object>> rows) {
        String stmt = "INSERT INTO " + table + " FORMAT JSONEachRow";
        checkWritable(DbQuery.of(stmt).build());
        if (table == null || !TABLE.matcher(table).matches()) {
            throw new DbException("ClickHouse table name '" + table + "' is not a plain identifier");
        }
        if (rows.isEmpty()) return 0;
        StringBuilder body = new StringBuilder();
        try {
            for (Map<String, Object> row : rows) {
                Map<String, Object> clean = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : row.entrySet()) clean.put(e.getKey(), e.getValue() == DbValues.NULL ? null : e.getValue());
                body.append(JSON.writeValueAsString(clean)).append('\n');
            }
        } catch (java.io.IOException e) {
            throw new DbException("Fixture rows for " + table + " can't be written as JSON");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("query", stmt);
        Response r = expectOk(send("POST", uri(url(params, false)), headers(), body.toString().getBytes(StandardCharsets.UTF_8),
                timeout(DbQuery.of(stmt).build()), "Insert"), "Insert");
        return writtenRows(r);
    }

    private static long writtenRows(Response r) {
        String summary = r.header("X-ClickHouse-Summary");
        if (summary != null) {
            try {
                JsonNode s = JSON.readTree(summary);
                if (s.has("written_rows")) return Long.parseLong(s.path("written_rows").asText("-1").toLowerCase(Locale.ROOT));
            } catch (Exception ignore) {
                // unknown summary shape
            }
        }
        return -1;
    }
}
