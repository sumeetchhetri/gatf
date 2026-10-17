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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ200: Elasticsearch ({@code elasticsearch}) and OpenSearch ({@code opensearch}) over their REST API.
 *
 * <p>Queries ({@link DbQuery#target()} is the index, a comma list or a pattern):
 * <ul>
 * <li><b>query DSL</b>, text starting with <code>{</code>: {@code POST /<index>/_search}. One row per hit:
 *     {@code _id}, {@code _index}, {@code _score}, then the {@code _source} fields (dotted paths reach nested ones).
 *     The store returns {@code size} hits (its default is 10; {@code maxRows} sets it when the query doesn't), and
 *     {@code track_total_hits: true} is added unless the query sets it, so {@code _total} is exact.
 *     With {@code "size": 0} the result is one row instead: {@code _total} (the hit count) and one column per
 *     aggregation (its {@code value}, or the whole aggregation when it has none, e.g. buckets).</li>
 * <li><b>count</b>, text {@code count} or {@code count {"query": ...}}: {@code POST /<index>/_count}; one row,
 *     column {@code count}.</li>
 * <li><b>SQL</b>, anything else ({@code SELECT ...}): Elasticsearch {@code POST /_sql?format=json}, following the
 *     cursor up to {@code maxRows}; OpenSearch {@code POST /_plugins/_sql?format=jdbc} (first page only). Only a
 *     single read statement is accepted ({@link SqlKind#isReadOnlySafe}). {@code ?} and {@code :name} bind as
 *     Elasticsearch SQL {@code params}; OpenSearch SQL has no parameters, so a bound SQL query is refused there
 *     rather than spliced.</li>
 * </ul>
 * Named binds in the DSL are whole string values ({@link JsonBinds}).
 *
 * <p>Writes ({@code allowWrites=true}): {@code <METHOD> /<path>} on the first line, an optional JSON body (or NDJSON
 * for {@code _bulk}) after it, e.g. {@code PUT /orders/_doc/1?refresh=true {"status":"NEW"}}. The path must start
 * with one explicit index name, or {@code _bulk} / {@code _index_template} / {@code _component_template}: no
 * wildcard, list, {@code _all} or cluster setting, so a fixture typo can't wipe every index. The count is the
 * number of documents created, updated or deleted, or -1 when the API doesn't say.
 *
 * <p>Auth: the option {@code apiKey} ({@code Authorization: ApiKey ...}), else basic auth from user/password.
 */
public class ElasticDbProvider extends HttpDbProvider {

    /** An index expression: names, patterns, comma lists, cross-cluster {@code remote:index}. */
    private static final Pattern INDEX = Pattern.compile("[A-Za-z0-9*][A-Za-z0-9_.*,:+\\-]*|_all");
    /** A write path: segments of safe characters, an optional simple query string. */
    private static final Pattern WRITE_PATH = Pattern.compile("/[A-Za-z0-9_.*,:+\\-/]*(\\?[A-Za-z0-9_=&.,:\\-]*)?");
    private static final Pattern WRITE_LINE = Pattern.compile("(?s)\\s*(PUT|POST|DELETE)\\s+(\\S+)\\s*(.*)");
    private static final int MAX_SQL_PAGES = 1000;
    /** Cluster-level endpoints a fixture may write to; every other {@code /_...} path (settings, _all) is refused. */
    private static final java.util.Set<String> WRITE_ENDPOINTS = java.util.Set.of("_bulk", "_index_template", "_component_template");

    private final boolean openSearch;

    public ElasticDbProvider() {
        this(false, null);
    }

    public ElasticDbProvider(boolean openSearch) {
        this(openSearch, null);
    }

    /** For tests: a fake transport. */
    public ElasticDbProvider(boolean openSearch, Transport transport) {
        super(transport);
        this.openSearch = openSearch;
    }

    @Override
    public String kind() {
        return openSearch ? "opensearch" : "elasticsearch";
    }

    @Override
    protected void configure(DbConfig cfg) {
        // nothing beyond the base: apiKey is a SECRET_OPTION and already registered
    }

    private Map<String, String> headers(String contentType) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json");
        if (contentType != null) h.put("Content-Type", contentType);
        String apiKey = config.option("apiKey", null);
        String auth = apiKey != null ? "ApiKey " + apiKey : basicAuth();
        if (auth != null) h.put("Authorization", auth);
        return h;
    }

    static String index(DbQuery q) {
        String t = q.target() == null ? "" : q.target().trim();
        if (t.isEmpty()) throw new DbException("Search queries need an index (the query target)");
        if (!INDEX.matcher(t).matches() || t.contains("..")) {
            throw new DbException("Invalid index name: " + DbMask.mask(t));
        }
        return t;
    }

    @Override
    public DbResult query(DbQuery q) {
        checkOpen();
        String text = q.text().trim();
        long t0 = System.nanoTime();
        String lower = text.toLowerCase(Locale.ROOT);
        if (text.startsWith("{")) return search(q, text, t0);
        if (lower.equals("count") || lower.startsWith("count ") || lower.startsWith("count{") || lower.startsWith("count\n")) {
            return count(q, text.substring(5).trim(), t0);
        }
        return sql(q, text, t0);
    }

    private DbResult search(DbQuery q, String text, long t0) {
        JsonBinds.refusePositional(q, kind());
        JsonNode body = JsonBinds.bind(parse(text, "The search query"), q, false);
        if (!body.isObject()) throw new DbException("The search query must be a JSON object");
        ObjectNode b = (ObjectNode) body;
        boolean aggsOnly = b.has("size") && b.get("size").asInt(-1) == 0;
        if (q.maxRows() > 0 && !b.has("size")) b.put("size", q.maxRows());
        // an exact hit count: without it, 7.x+ stops counting at 10000 ("relation": "gte")
        if (!b.has("track_total_hits")) b.put("track_total_hits", true);
        Response r = expectOk(send("POST", uri("/" + index(q) + "/_search"), headers("application/json"), bytes(b),
                timeout(q), "Search"), "Search");
        JsonNode res = json(r, "Search");
        List<Map<String, Object>> rows = new ArrayList<>();
        if (aggsOnly) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_total", toJava(total(res)));
            Iterator<Map.Entry<String, JsonNode>> it = res.path("aggregations").fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode v = e.getValue().has("value") ? e.getValue().get("value") : e.getValue();
                row.put(e.getKey(), toJava(v));
            }
            rows.add(row);
            return result(rows, t0);
        }
        for (JsonNode hit : res.path("hits").path("hits")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", toJava(hit.get("_id")));
            row.put("_index", toJava(hit.get("_index")));
            row.put("_score", toJava(hit.get("_score")));
            Object src = toJava(hit.get("_source"));
            if (src instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) src).entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
            }
            rows.add(row);
            if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
        }
        return result(rows, t0);
    }

    /** {@code hits.total.value} (7.x+) or {@code hits.total} (6.x). */
    private static JsonNode total(JsonNode res) {
        JsonNode t = res.path("hits").path("total");
        return t.isObject() ? t.path("value") : t;
    }

    private DbResult count(DbQuery q, String rest, long t0) {
        JsonBinds.refusePositional(q, kind());
        byte[] body = new byte[0];
        if (!rest.isEmpty()) {
            JsonNode b = JsonBinds.bind(parse(rest, "The count query"), q, false);
            if (!b.isObject()) throw new DbException("The count query must be a JSON object");
            body = bytes(b);
        }
        Response r = expectOk(send("POST", uri("/" + index(q) + "/_count"), headers(body.length > 0 ? "application/json" : null),
                body, timeout(q), "Count"), "Count");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("count", toJava(json(r, "Count").path("count")));
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row);
        return result(rows, t0);
    }

    private DbResult sql(DbQuery q, String text, long t0) {
        if (!SqlKind.isReadOnlySafe(text)) {
            throw new DbException("Only a single read statement (SELECT, SHOW, DESCRIBE) runs as a search SQL query: " + q);
        }
        SqlBinder.Bound bound = SqlBinder.bind(text, q.positional(), q.named(), q.strict());
        if (openSearch) return openSearchSql(q, text, bound, t0);
        ObjectNode body = JSON.createObjectNode();
        body.put("query", bound.sql);
        if (!bound.values.isEmpty()) {
            ArrayNode params = body.putArray("params");
            for (Object v : bound.values) params.add(JsonBinds.value(v));
        }
        if (q.maxRows() > 0) body.put("fetch_size", Math.min(q.maxRows(), 10_000));
        List<String> cols = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        JsonNode page = json(expectOk(send("POST", uri("/_sql?format=json"), headers("application/json"), bytes(body),
                timeout(q), "SQL query"), "SQL query"), "SQL query");
        for (JsonNode c : page.path("columns")) cols.add(c.path("name").asText());
        int pages = 0;
        while (true) {
            for (JsonNode r : page.path("rows")) {
                rows.add(row(cols, r));
                if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
            }
            String cursor = page.path("cursor").asText("");
            boolean full = q.maxRows() > 0 && rows.size() >= q.maxRows();
            if (cursor.isEmpty()) break;
            if (full) {
                closeCursor(cursor, q);
                break;
            }
            if (++pages >= MAX_SQL_PAGES) {
                closeCursor(cursor, q);
                throw new DbException("SQL query on " + config.name() + " returned more than " + MAX_SQL_PAGES
                        + " pages; set a row limit");
            }
            ObjectNode next = JSON.createObjectNode();
            next.put("cursor", cursor);
            page = json(expectOk(send("POST", uri("/_sql?format=json"), headers("application/json"), bytes(next),
                    timeout(q), "SQL query"), "SQL query"), "SQL query");
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    private void closeCursor(String cursor, DbQuery q) {
        ObjectNode c = JSON.createObjectNode();
        c.put("cursor", cursor);
        try {
            send("POST", uri("/_sql/close"), headers("application/json"), bytes(c), timeout(q), "SQL cursor close");
        } catch (DbException ignore) {
            // the cursor expires on its own
        }
    }

    private DbResult openSearchSql(DbQuery q, String text, SqlBinder.Bound bound, long t0) {
        if (!bound.values.isEmpty()) {
            throw new DbException("OpenSearch SQL has no bind parameters; use the query DSL with \":name\" values "
                    + "(a bound value is never spliced into SQL text)");
        }
        ObjectNode body = JSON.createObjectNode();
        body.put("query", text);
        JsonNode res = json(expectOk(send("POST", uri("/_plugins/_sql?format=jdbc"), headers("application/json"), bytes(body),
                timeout(q), "SQL query"), "SQL query"), "SQL query");
        if (res.has("error") && !res.path("status").asText("200").startsWith("2")) {
            throw new DbException("SQL query on " + config.name() + " failed: " + DbMask.mask(res.path("error").toString()));
        }
        List<String> cols = new ArrayList<>();
        for (JsonNode c : res.path("schema")) cols.add(c.has("alias") ? c.path("alias").asText() : c.path("name").asText());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode r : res.path("datarows")) {
            rows.add(row(cols, r));
            if (q.maxRows() > 0 && rows.size() >= q.maxRows()) break;
        }
        return new DbResult(cols, rows, (System.nanoTime() - t0) / 1_000_000);
    }

    private static Map<String, Object> row(List<String> cols, JsonNode values) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < cols.size(); i++) row.put(cols.get(i), toJava(values.get(i)));
        return row;
    }

    /** One explicit index name: no wildcard, list, {@code _all} or leading {@code _ - +}. */
    private static final Pattern ONE_INDEX = Pattern.compile("[a-z0-9][a-z0-9_.+\\-]*");

    /**
     * Δ213: {@code POST /<index>/_refresh}, so documents written by the application (or a fixture) are visible to the
     * next search. It changes no document, so it needs no {@code allowWrites}; {@code index} must be one explicit name.
     */
    public void refresh(String index) {
        checkOpen();
        if (index == null || !ONE_INDEX.matcher(index).matches() || index.contains("..")) {
            throw new DbException("Refresh needs one explicit index name: " + DbMask.mask(String.valueOf(index)));
        }
        expectOk(send("POST", uri("/" + index + "/_refresh"), headers(null), new byte[0], timeout(DbQuery.of("refresh").build()), "Refresh"), "Refresh");
    }

    @Override
    public long execute(DbQuery q) {
        checkWritable(q);
        JsonBinds.refusePositional(q, kind());
        java.util.regex.Matcher m = WRITE_LINE.matcher(q.text());
        if (!m.matches()) {
            throw new DbException("A search store write is '<PUT|POST|DELETE> /<path> [json body]': " + q);
        }
        String method = m.group(1);
        String path = m.group(2);
        String rest = m.group(3).trim();
        if (!WRITE_PATH.matcher(path).matches() || path.contains("..") || path.contains("//")) {
            throw new DbException("Invalid write path: " + DbMask.mask(path));
        }
        String first = path.substring(1).split("[/?]", 2)[0];
        if (first.startsWith("_") ? !WRITE_ENDPOINTS.contains(first)
                : first.isEmpty() || first.contains("*") || first.contains(",")) {
            throw new DbException("Refused: a write needs one explicit index name (no wildcard, list or _all) or one of "
                    + WRITE_ENDPOINTS + ": " + DbMask.mask(path));
        }
        boolean bulk = path.matches("(?:/[^/?]+)?/_bulk(?:\\?.*)?");
        byte[] body = new byte[0];
        String type = null;
        if (!rest.isEmpty()) {
            if (bulk) {
                StringBuilder nd = new StringBuilder();
                for (String line : rest.split("\\r?\\n")) {
                    if (line.trim().isEmpty()) continue;
                    nd.append(new String(bytes(JsonBinds.bind(parse(line, "A bulk line"), q, false)), StandardCharsets.UTF_8)).append('\n');
                }
                body = nd.toString().getBytes(StandardCharsets.UTF_8);
                type = "application/x-ndjson";
            } else {
                body = bytes(JsonBinds.bind(parse(rest, "The request body"), q, false));
                type = "application/json";
            }
        }
        Response r = expectOk(send(method, uri(path), headers(type), body, timeout(q), "Write"), "Write");
        JsonNode res = json(r, "Write");
        if (bulk) {
            if (res.path("errors").asBoolean(false)) {
                for (JsonNode item : res.path("items")) {
                    JsonNode op = item.elements().hasNext() ? item.elements().next() : null;
                    if (op != null && op.has("error")) {
                        throw new DbException("Bulk write on " + config.name() + " failed: " + DbMask.mask(op.path("error").toString()));
                    }
                }
                throw new DbException("Bulk write on " + config.name() + " reported errors");
            }
            return res.path("items").size();
        }
        if (res.has("deleted") || res.has("updated") || res.has("created")) {
            return res.path("deleted").asLong(0) + res.path("updated").asLong(0) + res.path("created").asLong(0);
        }
        String result = res.path("result").asText("");
        if (result.equals("created") || result.equals("updated") || result.equals("deleted")) return 1;
        if (result.equals("noop") || result.equals("not_found")) return 0;
        return -1;
    }
}
