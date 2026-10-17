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
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ200: DynamoDB over its JSON API ({@code X-Amz-Target: DynamoDB_20120810.<Operation>}), signed with
 * {@link SigV4}; no AWS SDK. Works against AWS and DynamoDB Local.
 *
 * <p>Config: the URL is the endpoint ({@code https://dynamodb.eu-west-1.amazonaws.com},
 * {@code http://localhost:8000}); {@code region} (option, or taken from an AWS endpoint host); user = access key id,
 * password = secret access key, option {@code sessionToken}. With no user (the password is then ignored),
 * {@code AWS_ACCESS_KEY_ID} /
 * {@code AWS_SECRET_ACCESS_KEY} / {@code AWS_SESSION_TOKEN} from the environment are used.
 *
 * <p>Reads ({@link DbQuery#target()} is the table, unless the JSON names {@code TableName}):
 * <ul>
 * <li>{@code GetItem {"Key": {"pk": {"S": ":id"}}}}, {@code Query {"KeyConditionExpression": "pk = :pk"}},
 *     {@code Scan {...}}, {@code BatchGetItem {...}}; a bare JSON object is {@code Query} when it has a
 *     {@code KeyConditionExpression}, else {@code GetItem} when it has a {@code Key}.</li>
 * <li>PartiQL {@code SELECT ...} ({@code ExecuteStatement}); {@code ?} and {@code :name} bind as typed
 *     {@code Parameters}.</li>
 * </ul>
 * Binds: a string value that is exactly {@code ":name"} takes the named value as text ({@code {"N": ":qty"}} works);
 * a {@code :name} used in {@code KeyConditionExpression} / {@code FilterExpression} with no entry in
 * {@code ExpressionAttributeValues} gets one from the named value ({@code S}, {@code N}, {@code BOOL} or {@code NULL}).
 * Pages ({@code LastEvaluatedKey}, {@code NextToken}) are followed up to {@code maxRows}; a request with its own
 * {@code Limit} reads that one page only. Items come back as plain
 * values: {@code S} text, {@code N} a number, {@code M}/{@code L} maps and lists, sets as lists, {@code B} base64.
 *
 * <p>Writes ({@code allowWrites=true}): {@code PutItem}, {@code UpdateItem}, {@code DeleteItem},
 * {@code BatchWriteItem}, {@code TransactWriteItems}, {@code CreateTable}, {@code DeleteTable}, and PartiQL
 * {@code INSERT/UPDATE/DELETE}. Unprocessed batch items fail the write instead of being dropped.
 */
public class DynamoDbProvider extends HttpDbProvider {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final Set<String> READS = Set.of("GetItem", "Query", "Scan", "BatchGetItem");
    private static final Set<String> WRITES = Set.of("PutItem", "UpdateItem", "DeleteItem", "BatchWriteItem",
            "TransactWriteItems", "CreateTable", "DeleteTable");
    private static final Pattern OP = Pattern.compile("(?s)\\s*([A-Za-z]+)\\s*(\\{.*)");
    private static final Pattern PLACEHOLDER = Pattern.compile(":([A-Za-z0-9_]+)");
    private static final Pattern AWS_HOST = Pattern.compile("dynamodb(?:-fips)?\\.([a-z0-9-]+)\\.amazonaws\\.com(?:\\.cn)?");
    private static final int MAX_PAGES = 1000;

    private final Clock clock;
    private final Map<String, String> env;
    private String region;
    private String accessKey;
    private String secretKey;
    private String sessionToken;

    public DynamoDbProvider() {
        this(null, Clock.systemUTC(), System.getenv());
    }

    /** For tests: a fake transport, a fixed clock and a fake environment. */
    public DynamoDbProvider(Transport transport, Clock clock, Map<String, String> env) {
        super(transport);
        this.clock = clock;
        this.env = env;
    }

    @Override
    public String kind() {
        return "dynamodb";
    }

    @Override
    protected void configure(DbConfig cfg) {
        region = cfg.option("region", null);
        if (region == null) {
            Matcher m = AWS_HOST.matcher(base.getHost());
            if (m.matches()) region = m.group(1);
        }
        if (region == null) {
            throw new DbException("DynamoDB data source " + cfg.name() + ": set the option region (e.g. us-east-1)");
        }
        accessKey = user;
        secretKey = password;
        sessionToken = blankToNull(cfg.option("sessionToken", null));
        if (accessKey == null) {
            accessKey = blankToNull(env.get("AWS_ACCESS_KEY_ID"));
            secretKey = blankToNull(env.get("AWS_SECRET_ACCESS_KEY"));
            if (sessionToken == null) sessionToken = blankToNull(env.get("AWS_SESSION_TOKEN"));
        }
        if (accessKey == null || secretKey == null) {
            throw new DbException("DynamoDB data source " + cfg.name()
                    + ": no credentials (set user/password, or AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY)");
        }
        DbMask.register(secretKey);
        DbMask.register(sessionToken);
        com.gatf.secret.Redactor.register(secretKey);
        com.gatf.secret.Redactor.register(sessionToken);
    }

    /** Calls one DynamoDB operation and returns its JSON reply, or throws the store's error type and message. */
    JsonNode call(String op, JsonNode body, DbQuery q) {
        byte[] bytes = bytes(body);
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/x-amz-json-1.0");
        h.put("X-Amz-Target", "DynamoDB_20120810." + op);
        java.net.URI u = uri("/");
        Map<String, String> signed = SigV4.sign("POST", u, h, bytes, accessKey, secretKey, sessionToken, region, "dynamodb",
                Instant.now(clock));
        h.putAll(signed);
        Response r = send("POST", u, h, bytes, timeout(q), op);
        if (!r.ok()) {
            String type = "";
            String msg = "";
            try {
                JsonNode e = JSON.readTree(r.body);
                type = e.path("__type").asText("");
                msg = e.has("message") ? e.path("message").asText("") : e.path("Message").asText("");
            } catch (Exception ignore) {
                // not JSON
            }
            int hash = type.lastIndexOf('#');
            if (hash >= 0) type = type.substring(hash + 1);
            throw new DbException("DynamoDB " + op + " on " + config.name() + " failed: HTTP " + r.status
                    + (type.isEmpty() ? " " + errorBody(r) : " " + type + ": " + DbMask.mask(msg)));
        }
        return json(r, op);
    }

    @Override
    public DbResult query(DbQuery q) {
        checkOpen();
        long t0 = System.nanoTime();
        String text = q.text().trim();
        if (!text.startsWith("{") && !OP.matcher(text).matches()) return partiql(q, text, true, t0);
        String[] opBody = split(text);
        String op = opBody[0];
        if (!READS.contains(op)) {
            throw new DbException("DynamoDB read operations are " + READS + " (or a PartiQL SELECT); got " + op);
        }
        ObjectNode req = request(opBody[1], q);
        List<Map<String, Object>> rows = new ArrayList<>();
        if (op.equals("GetItem")) {
            JsonNode res = call(op, req, q);
            if (res.has("Item")) rows.add(item(res.get("Item")));
            return result(rows, t0);
        }
        if (op.equals("BatchGetItem")) {
            JsonNode res = call(op, req, q);
            Iterator<Map.Entry<String, JsonNode>> it = res.path("Responses").fields();
            while (it.hasNext()) {
                for (JsonNode i : it.next().getValue()) {
                    rows.add(item(i));
                    if (q.maxRows() > 0 && rows.size() >= q.maxRows()) return result(rows, t0);
                }
            }
            if (res.path("UnprocessedKeys").size() > 0) {
                throw new DbException("DynamoDB BatchGetItem on " + config.name() + " left unprocessed keys; retry or split the batch");
            }
            return result(rows, t0);
        }
        // Query / Scan: follow LastEvaluatedKey; a Limit in the request means "this one page", as in DynamoDB
        boolean onePage = req.has("Limit");
        for (int page = 0; ; page++) {
            if (page >= MAX_PAGES) {
                throw new DbException("DynamoDB " + op + " on " + config.name() + " returned more than " + MAX_PAGES
                        + " pages; set a row limit");
            }
            if (q.maxRows() > 0 && !req.has("Limit")) req.put("Limit", q.maxRows() - rows.size());
            JsonNode res = call(op, req, q);
            for (JsonNode i : res.path("Items")) {
                rows.add(item(i));
                if (q.maxRows() > 0 && rows.size() >= q.maxRows()) return result(rows, t0);
            }
            JsonNode last = res.get("LastEvaluatedKey");
            if (last == null || last.size() == 0 || onePage) break;
            req.set("ExclusiveStartKey", last);
            if (q.maxRows() > 0) req.put("Limit", q.maxRows() - rows.size());
        }
        return result(rows, t0);
    }

    /** {@code [operation, json]}; a bare object is Query or GetItem by its keys. */
    private static String[] split(String text) {
        if (text.startsWith("{")) {
            JsonNode n = parse(text, "The DynamoDB request");
            if (n.has("KeyConditionExpression")) return new String[] {"Query", text};
            if (n.has("Key")) return new String[] {"GetItem", text};
            throw new DbException("A bare DynamoDB request needs KeyConditionExpression (Query) or Key (GetItem); "
                    + "otherwise prefix the operation: Scan {...}");
        }
        Matcher m = OP.matcher(text);
        if (!m.matches()) throw new DbException("A DynamoDB request is '<Operation> {json}' or a PartiQL statement");
        return new String[] {m.group(1), m.group(2)};
    }

    /** Parses, binds, fills TableName from the target and missing expression values from the named binds. */
    private ObjectNode request(String json, DbQuery q) {
        JsonBinds.refusePositional(q, "DynamoDB");
        JsonNode n = JsonBinds.bind(parse(json, "The DynamoDB request"), q, true);
        if (!n.isObject()) throw new DbException("The DynamoDB request must be a JSON object");
        ObjectNode req = (ObjectNode) n;
        String target = q.target() == null ? null : q.target().trim();
        if (target != null && !target.isEmpty()) {
            if (req.has("TableName") && !req.path("TableName").asText().equals(target)) {
                throw new DbException("The DynamoDB request names table " + req.path("TableName").asText()
                        + " but the query target is " + target);
            }
            if (!req.has("RequestItems") && !req.has("TransactItems")) req.put("TableName", target);
        }
        fillExpressionValues(req, q);
        return req;
    }

    private static void fillExpressionValues(ObjectNode req, DbQuery q) {
        Set<String> used = new LinkedHashSet<>();
        for (String f : new String[] {"KeyConditionExpression", "FilterExpression", "ConditionExpression", "UpdateExpression"}) {
            Matcher m = PLACEHOLDER.matcher(req.path(f).asText(""));
            while (m.find()) used.add(m.group(1));
        }
        if (used.isEmpty()) return;
        ObjectNode eav = req.has("ExpressionAttributeValues") && req.get("ExpressionAttributeValues").isObject()
                ? (ObjectNode) req.get("ExpressionAttributeValues") : null;
        for (String name : used) {
            if (eav != null && eav.has(":" + name)) continue;
            Optional<Object> v = q.named().apply(name);
            if (v != null && v.isPresent()) {
                if (eav == null) eav = req.putObject("ExpressionAttributeValues");
                eav.set(":" + name, attribute(v.get() == DbValues.NULL ? null : v.get()));
            } else if (q.strict()) {
                throw new DbException("No value bound for :" + name);
            }
        }
    }

    /** A Java value as a DynamoDB attribute value. */
    static JsonNode attribute(Object v) {
        ObjectNode a = F.objectNode();
        if (v == null) a.put("NULL", true);
        else if (v instanceof Boolean) a.put("BOOL", (Boolean) v);
        else if (v instanceof Number) a.put("N", v instanceof BigDecimal ? ((BigDecimal) v).toPlainString() : v.toString());
        else a.put("S", DbValues.asString(v));
        return a;
    }

    /** A DynamoDB item (attribute name → typed value) as a plain row. */
    static Map<String, Object> item(JsonNode item) {
        return item(item, false);
    }

    /** {@code typed}: sets and binary stay {@link Typed} (Δ213 fixtures) instead of lists and base64 text. */
    static Map<String, Object> item(JsonNode item, boolean typed) {
        Map<String, Object> row = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = item.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            row.put(e.getKey(), plain(e.getValue(), typed));
        }
        return row;
    }

    /** One typed attribute value as a plain Java value. */
    static Object plain(JsonNode av) {
        return plain(av, false);
    }

    static Object plain(JsonNode av, boolean typed) {
        if (av == null || !av.isObject() || av.size() != 1) return toJava(av);
        Map.Entry<String, JsonNode> e = av.fields().next();
        JsonNode v = e.getValue();
        if (typed) {
            switch (e.getKey()) {
                case "B": return new Typed("B", v.asText());
                case "SS": case "NS": case "BS": {
                    List<String> l = new ArrayList<>();
                    for (JsonNode x : v) l.add(x.asText());
                    if (e.getKey().equals("NS")) l.sort((a, b) -> new BigDecimal(a).compareTo(new BigDecimal(b)));
                    else l.sort(null);
                    return new Typed(e.getKey(), l);
                }
                default: break;
            }
        }
        switch (e.getKey()) {
            case "S": return v.asText();
            case "N": return number(v.asText());
            case "B": return v.asText();
            case "BOOL": return v.asBoolean();
            case "NULL": return null;
            case "M": return item(v, typed);
            case "L": {
                List<Object> l = new ArrayList<>();
                for (JsonNode x : v) l.add(plain(x, typed));
                return l;
            }
            case "SS": case "BS": {
                List<Object> l = new ArrayList<>();
                for (JsonNode x : v) l.add(x.asText());
                return l;
            }
            case "NS": {
                List<Object> l = new ArrayList<>();
                for (JsonNode x : v) l.add(number(x.asText()));
                return l;
            }
            default: return toJava(av);
        }
    }

    static Object number(String s) {
        try {
            if (s.matches("-?\\d+")) {
                BigInteger b = new BigInteger(s);
                return b.bitLength() < 64 ? (Object) b.longValue() : b;
            }
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return s;
        }
    }

    private DbResult partiql(DbQuery q, String text, boolean read, long t0) {
        SqlKind kind = SqlKind.of(text);
        if (read && !(kind == SqlKind.QUERY && SqlKind.isReadOnlySafe(text))) {
            throw new DbException("Only a PartiQL SELECT (or a read operation such as Query {...}) runs as a DynamoDB query: " + q);
        }
        if (!read && kind != SqlKind.DML) {
            throw new DbException("A DynamoDB PartiQL write is INSERT, UPDATE or DELETE: " + q);
        }
        SqlBinder.Bound bound = SqlBinder.bind(text, q.positional(), q.named(), q.strict());
        ObjectNode req = F.objectNode();
        req.put("Statement", bound.sql);
        if (!bound.values.isEmpty()) {
            ArrayNode p = req.putArray("Parameters");
            for (Object v : bound.values) p.add(attribute(v));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int page = 0; ; page++) {
            if (page >= MAX_PAGES) {
                throw new DbException("DynamoDB ExecuteStatement on " + config.name() + " returned more than " + MAX_PAGES
                        + " pages; set a row limit");
            }
            if (read && q.maxRows() > 0) req.put("Limit", q.maxRows() - rows.size());
            JsonNode res = call("ExecuteStatement", req, q);
            for (JsonNode i : res.path("Items")) {
                rows.add(item(i));
                if (q.maxRows() > 0 && rows.size() >= q.maxRows()) return result(rows, t0);
            }
            String next = res.path("NextToken").asText("");
            if (next.isEmpty() || !read) break;
            req.put("NextToken", next);
        }
        return result(rows, t0);
    }

    @Override
    public long execute(DbQuery q) {
        checkWritable(q);
        String text = q.text().trim();
        if (!OP.matcher(text).matches()) {
            partiql(q, text, false, System.nanoTime());
            return -1;
        }
        String[] opBody = split(text);
        String op = opBody[0];
        if (!WRITES.contains(op)) throw new DbException("DynamoDB write operations are " + WRITES + "; got " + op);
        ObjectNode req = request(opBody[1], q);
        JsonNode res = call(op, req, q);
        switch (op) {
            case "PutItem": case "UpdateItem": case "DeleteItem": return 1;
            case "BatchWriteItem": {
                long n = 0;
                Iterator<Map.Entry<String, JsonNode>> it = req.path("RequestItems").fields();
                while (it.hasNext()) n += it.next().getValue().size();
                long left = 0;
                Iterator<Map.Entry<String, JsonNode>> un = res.path("UnprocessedItems").fields();
                while (un.hasNext()) left += un.next().getValue().size();
                if (left > 0) {
                    throw new DbException("DynamoDB BatchWriteItem on " + config.name() + ": " + left + " of " + n
                            + " items were not processed (throttled); nothing was retried");
                }
                return n;
            }
            case "TransactWriteItems": return req.path("TransactItems").size();
            default: return -1;
        }
    }

    /**
     * Δ213: the table's key attribute names, partition key first ({@code DescribeTable}, a read). Fixtures identify
     * items by them.
     */
    public List<String> keyAttributes(String table) {
        checkOpen();
        ObjectNode req = F.objectNode();
        req.put("TableName", table);
        JsonNode res = call("DescribeTable", req, DbQuery.of("DescribeTable").build());
        List<String> out = new ArrayList<>();
        for (String type : new String[] {"HASH", "RANGE"}) {
            for (JsonNode k : res.path("Table").path("KeySchema")) {
                if (type.equals(k.path("KeyType").asText())) out.add(k.path("AttributeName").asText());
            }
        }
        if (out.isEmpty()) throw new DbException("DynamoDB DescribeTable on " + config.name() + " returned no key schema for " + table);
        return out;
    }

    /**
     * Δ213: a set ({@code SS}, {@code NS}, {@code BS}, elements sorted) or binary ({@code B}, base64) attribute with
     * its type, so a fixture restore writes it back with the type it had.
     */
    public static final class Typed {
        public final String type;
        /** base64 text for {@code B}; a sorted list of element texts for a set */
        public final Object value;

        Typed(String type, Object value) {
            this.type = type;
            this.value = value;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Typed && ((Typed) o).type.equals(type) && ((Typed) o).value.equals(value);
        }

        @Override
        public int hashCode() {
            return type.hashCode() * 31 + value.hashCode();
        }

        /** The DynamoDB JSON form, e.g. {@code {"SS":["a","b"]}}. */
        @Override
        public String toString() {
            ObjectNode n = F.objectNode();
            if (value instanceof List) {
                ArrayNode a = n.putArray(type);
                for (Object x : (List<?>) value) a.add(String.valueOf(x));
            } else {
                n.put(type, String.valueOf(value));
            }
            return n.toString();
        }
    }

    /**
     * Δ213: every item of {@code table} ({@code Scan}, all pages, at most {@code maxRows}), with sets and binary kept
     * {@link Typed}. A read.
     */
    public List<Map<String, Object>> scanTyped(String table, int maxRows) {
        checkOpen();
        ObjectNode req = F.objectNode();
        req.put("TableName", table);
        DbQuery q = DbQuery.of("Scan").target(table).readOnly(true).build();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int page = 0; ; page++) {
            if (page >= MAX_PAGES) {
                throw new DbException("DynamoDB Scan on " + config.name() + " returned more than " + MAX_PAGES + " pages");
            }
            JsonNode res = call("Scan", req, q);
            for (JsonNode i : res.path("Items")) {
                rows.add(item(i, true));
                if (rows.size() >= maxRows) return rows;
            }
            JsonNode last = res.get("LastEvaluatedKey");
            if (last == null || last.size() == 0) return rows;
            req.set("ExclusiveStartKey", last);
        }
    }

    @Override
    public String describe() {
        return super.describe() + (region != null ? " region=" + region.toLowerCase(Locale.ROOT) : "");
    }
}
