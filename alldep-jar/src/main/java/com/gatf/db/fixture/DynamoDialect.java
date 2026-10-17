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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbValues;
import com.gatf.db.DynamoDbProvider;

/**
 * Δ213: fixtures over DynamoDB (AWS or DynamoDB Local), through {@code DynamoDbProvider}. A "row" is an item,
 * identified by the table's key attributes ({@code DescribeTable}).
 * <ul>
 * <li>seed: {@code BatchWriteItem} put requests, 25 per call; an unprocessed item fails the seed (nothing is
 *     silently dropped);</li>
 * <li>clean: {@code DeleteItem} by key; an update is a {@code PutItem} of the whole item;</li>
 * <li>values: text → {@code S}, numbers → {@code N}, booleans → {@code BOOL}, null → {@code NULL}, objects →
 *     {@code M}, arrays → {@code L}. Every {@code S}/{@code N} value is a {@code ":vN"} bind. Snapshots keep sets
 *     ({@code SS}, {@code NS}, {@code BS}) and binary ({@code B}) typed, so a restore writes them back as they were.</li>
 * </ul>
 * Snapshot rows have their nested maps in key order, as DynamoDB returns attributes in no fixed order.
 * Writes need {@code allowWrites=true} on the data source.
 */
final class DynamoDialect implements StoreDialect {

    /** Names are case-sensitive in this store. */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    private static final Pattern TABLE = Pattern.compile("[A-Za-z0-9_.\\-]{3,255}");
    private static final ObjectMapper JSON = new ObjectMapper();
    /** DynamoDB's BatchWriteItem limit. */
    static final int CHUNK = 25;

    static String table(String name) {
        if (name == null || !TABLE.matcher(name).matches()) {
            throw new DbException("Fixture table name '" + name + "' is not a DynamoDB table name");
        }
        return name;
    }

    private static DynamoDbProvider ddb(DbProvider p) {
        if (p instanceof DynamoDbProvider) return (DynamoDbProvider) p;
        throw new DbException("DynamoDB fixtures need the built-in dynamodb provider");
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        table(table);
        List<String> k = key == null || key.isEmpty() ? ddb(p).keyAttributes(table) : key;
        List<Map<String, Object>> items = ddb(p).scanTyped(table, MAX_SNAPSHOT_ROWS + 1);
        if (items.size() > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Table " + table + " has more than " + MAX_SNAPSHOT_ROWS + " items; snapshot test tables only");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        java.util.Set<String> cols = new java.util.LinkedHashSet<>(k);
        for (Map<String, Object> item : items) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : item.entrySet()) row.put(e.getKey(), canonical(e.getValue()));
            cols.addAll(row.keySet());
            rows.add(row);
        }
        return new TableSnapshot(table, new ArrayList<>(cols), k, rows).checkUniqueKey();
    }

    /** Nested maps in key order (lists keep theirs). */
    static Object canonical(Object v) {
        if (v instanceof Map) {
            Map<String, Object> out = new TreeMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) out.put(String.valueOf(e.getKey()), canonical(e.getValue()));
            return out;
        }
        if (v instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object x : (List<?>) v) out.add(canonical(x));
            return out;
        }
        return v;
    }

    /** A plain value as a typed attribute value; text and numbers become {@code ":vN"} binds in {@code binds}. */
    static JsonNode attribute(Object v, Map<String, Object> binds) {
        ObjectNode a = JSON.createObjectNode();
        if (v == null || v == DbValues.NULL) {
            a.put("NULL", true);
        } else if (v instanceof Boolean) {
            a.put("BOOL", (Boolean) v);
        } else if (v instanceof Number) {
            String b = "v" + binds.size();
            binds.put(b, v instanceof java.math.BigDecimal ? ((java.math.BigDecimal) v).toPlainString() : v.toString());
            a.put("N", ":" + b);
        } else if (v instanceof DynamoDbProvider.Typed) {   // a set or binary value from a snapshot keeps its type
            DynamoDbProvider.Typed t = (DynamoDbProvider.Typed) v;
            if (t.value instanceof List) {
                ArrayNode l = a.putArray(t.type);
                for (Object x : (List<?>) t.value) {
                    String b = "v" + binds.size();
                    binds.put(b, String.valueOf(x));
                    l.add(":" + b);
                }
            } else {
                String b = "v" + binds.size();
                binds.put(b, String.valueOf(t.value));
                a.put(t.type, ":" + b);
            }
        } else if (v instanceof Map) {
            ObjectNode m = a.putObject("M");
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) m.set(String.valueOf(e.getKey()), attribute(e.getValue(), binds));
        } else if (v instanceof List) {
            ArrayNode l = a.putArray("L");
            for (Object x : (List<?>) v) l.add(attribute(x, binds));
        } else {
            String b = "v" + binds.size();
            binds.put(b, DbValues.asString(v));
            a.put("S", ":" + b);
        }
        return a;
    }

    static ObjectNode item(String table, Map<String, Object> row, Map<String, Object> binds) {
        if (row.isEmpty()) throw new DbException("Fixture item for " + table + " has no attributes");
        ObjectNode item = JSON.createObjectNode();
        for (Map.Entry<String, Object> e : row.entrySet()) item.set(e.getKey(), attribute(e.getValue(), binds));
        return item;
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        table(table);
        for (int from = 0; from < rows.size(); from += CHUNK) {
            Map<String, Object> binds = new LinkedHashMap<>();
            ObjectNode req = JSON.createObjectNode();
            ArrayNode puts = req.putObject("RequestItems").putArray(table);
            for (Map<String, Object> row : rows.subList(from, Math.min(rows.size(), from + CHUNK))) {
                puts.addObject().putObject("PutRequest").set("Item", item(table, row, binds));
            }
            p.execute(DbQuery.of("BatchWriteItem " + req).named(binds).build());
        }
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        table(table);
        if (key.isEmpty()) throw new DbException("No key attributes to identify the item");
        Map<String, Object> binds = new LinkedHashMap<>();
        ObjectNode req = JSON.createObjectNode();
        ObjectNode k = req.putObject("Key");
        for (String c : key) {
            Object v = row.get(c);
            if (v == null) throw new DbException("Key attribute " + c + " of " + table + " is missing in an item");
            k.set(c, attribute(v, binds));
        }
        p.execute(DbQuery.of("DeleteItem " + req).target(table).named(binds).build());
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        table(table);
        Map<String, Object> binds = new LinkedHashMap<>();
        ObjectNode req = JSON.createObjectNode();
        req.set("Item", item(table, row, binds));
        p.execute(DbQuery.of("PutItem " + req).target(table).named(binds).build());
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        TableSnapshot s = snapshot(p, table, null);
        for (Map<String, Object> row : s.rows()) delete(p, table, s.key(), row);
    }

    @Override
    public void statement(DbProvider p, String sql) {
        throw new DbException("SQL fixture files need a jdbc, cassandra or clickhouse data source; use a .json or .csv fixture for DynamoDB");
    }
}
