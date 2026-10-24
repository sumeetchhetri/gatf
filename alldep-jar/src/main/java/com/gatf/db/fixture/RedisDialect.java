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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.DbValues;

/**
 * Δ213: fixtures over Redis and Valkey, through {@code RedisDbProvider}'s {@code query} (read commands) and
 * {@code execute} ({@link com.gatf.db.RedisCommand#WRITE write commands} only, on a data source with
 * {@code allowWrites=true}). Every key, field, member and value is a bound argument; nothing is spliced.
 *
 * <p>A fixture "table" is <b>one Redis key</b>, so a clean is always by an explicit key list: never {@code FLUSH*},
 * never {@code KEYS} or {@code SCAN}. Its "rows" depend on the key's type:
 * <ul>
 * <li>string: one row {@code {value}} (keyless);</li>
 * <li>hash: one row per field {@code {field, value}}, identified by {@code field};</li>
 * <li>list: one row per element {@code {index, value}} (keyless, so a reorder shows; a restore rewrites the list);</li>
 * <li>set: one row per member {@code {member}}, identified by {@code member};</li>
 * <li>zset: one row per member {@code {member, score}}, identified by {@code member}.</li>
 * </ul>
 * Snapshot rows also carry {@code type}. A fixture row may set {@code type} (required for a list, inferred otherwise:
 * {@code field} → hash, {@code member} + {@code score} → zset, {@code member} → set, {@code value} → string) and
 * {@code ttl} in seconds (applied with {@code EXPIRE}).
 *
 * <p>Δ219: a snapshot also records the key's TTL ({@code PTTL}) as an expiry time on GATF's clock
 * ({@link TableSnapshot#EXPIRES_AT}). A restore or teardown puts it back: {@code PEXPIRE} with the time left until
 * the recorded expiry, or {@code PERSIST} for a key that had none; a key whose recorded expiry has passed is deleted,
 * as Redis would have done. A diff compares TTLs only when the data source asks ({@code compareTtl}).
 */
final class RedisDialect implements StoreDialect {

    private final LongSupplier clock;

    RedisDialect() {
        this(System::currentTimeMillis);
    }

    /** For tests: a clock in epoch ms. */
    RedisDialect(LongSupplier clock) {
        this.clock = clock;
    }

    /** Names are case-sensitive in this store. */
    @Override
    public boolean namesIgnoreCase() {
        return false;
    }

    static final String TYPE = "type";
    static final String FIELD = "field";
    static final String VALUE = "value";
    static final String MEMBER = "member";
    static final String SCORE = "score";
    static final String INDEX = "index";
    static final String TTL = "ttl";

    private static final Set<String> COLUMNS = Set.of(TYPE, FIELD, VALUE, MEMBER, SCORE, INDEX, TTL);
    private static final Set<String> TYPES = Set.of("string", "hash", "list", "set", "zset");
    /** Arguments per write command: a large hash or list is written in several commands. */
    static final int CHUNK = 500;

    static String key(String k) {
        if (k == null || !k.matches(TableSpec.NAME) || k.length() > 512) {
            throw new DbException("Fixture Redis key '" + k + "' is not a plain key (letters, digits, _ $ . : - { })");
        }
        return k;
    }

    private static DbResult read(DbProvider p, String cmd, Object... args) {
        return p.query(DbQuery.of(cmd).bind(args).readOnly(true).build());
    }

    private static Object single(DbResult r) {
        return r.rows().isEmpty() ? null : r.rows().get(0).get(VALUE);
    }

    private static void write(DbProvider p, String cmd, List<Object> args) {
        StringBuilder text = new StringBuilder(cmd);
        for (int i = 0; i < args.size(); i++) text.append(" ?");
        p.execute(DbQuery.of(text.toString()).bind(args).build());
    }

    /** The key's type as Redis reports it: string, hash, list, set, zset, none (or stream, which is refused). */
    static String type(DbProvider p, String key) {
        Object t = single(read(p, "TYPE ?", key));
        return t == null ? "none" : DbValues.asString(t).toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public TableSnapshot snapshot(DbProvider p, String table, List<String> key) {
        key(table);
        String type = type(p, table);
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> cols = new ArrayList<>(List.of(TYPE));
        List<String> k = new ArrayList<>();
        switch (type) {
        case "none":
            break;
        case "string": {
            cols.add(VALUE);
            rows.add(row(type, VALUE, single(read(p, "GET ?", table))));
            break;
        }
        case "hash": {
            cap(p, "HLEN ?", table);
            cols.add(FIELD);
            cols.add(VALUE);
            k.add(FIELD);
            DbResult r = read(p, "HGETALL ?", table);
            Map<String, Object> h = new TreeMap<>(r.rows().isEmpty() ? Map.of() : r.rows().get(0));
            for (Map.Entry<String, Object> e : h.entrySet()) {
                Map<String, Object> row = row(type, FIELD, e.getKey());
                row.put(VALUE, e.getValue());
                rows.add(row);
            }
            break;
        }
        case "list": {
            cap(p, "LLEN ?", table);
            cols.add(INDEX);
            cols.add(VALUE);
            int i = 0;
            for (Map<String, Object> r : read(p, "LRANGE ? 0 -1", table).rows()) {
                Map<String, Object> row = row(type, INDEX, (long) i++);
                row.put(VALUE, r.get(VALUE));
                rows.add(row);
            }
            break;
        }
        case "set": {
            cap(p, "SCARD ?", table);
            cols.add(MEMBER);
            k.add(MEMBER);
            for (Map<String, Object> r : read(p, "SMEMBERS ?", table).rows()) rows.add(row(type, MEMBER, r.get(VALUE)));
            break;
        }
        case "zset": {
            cap(p, "ZCARD ?", table);
            cols.add(MEMBER);
            cols.add(SCORE);
            k.add(MEMBER);
            for (Map<String, Object> r : read(p, "ZRANGE ? 0 -1 WITHSCORES", table).rows()) {
                Map<String, Object> row = row(type, MEMBER, r.get(VALUE));
                row.put(SCORE, DbValues.asString(r.get(SCORE)));
                rows.add(row);
            }
            break;
        }
        default:
            throw new DbException("Redis key " + table + " is a " + type + "; fixtures cover string, hash, list, set and zset keys");
        }
        if (key != null && !key.isEmpty() && !key.equals(k)) {
            if (!key.equals(List.of(FIELD)) && !key.equals(List.of(MEMBER))) {
                throw new DbException("Redis key " + table + ": rows are identified by " + (k.isEmpty() ? "their whole value" : k)
                        + "; leave the key out of the table spec");
            }
            // The key was a hash/set/zset when this was first snapshotted and is now gone or another type (the app ran
            // DEL, removed the last element, or a fixture SET overwrote it). Compare by the earlier key: each row now
            // gets a stand-in identity that matches nothing earlier, so a diff shows the old rows deleted and these
            // inserted, and a restore rewrites the key (see prepareRestore).
            String kc = key.get(0);
            if (!cols.contains(kc)) cols.add(kc);
            for (Map<String, Object> row : rows) {
                if (row.containsKey(kc)) continue;
                Object id = row.containsKey(INDEX) ? row.get(INDEX) : row.containsKey(MEMBER) ? row.get(MEMBER) : row.get(FIELD);
                row.put(kc, "<" + type + (id == null ? "" : ":" + DbValues.asString(id)) + ">");
            }
            k = new ArrayList<>(key);
        }
        TableSnapshot snap = new TableSnapshot(table, cols, k, rows).checkUniqueKey();
        if (type.equals("none")) return snap;
        long pttl = pttl(p, table);
        if (pttl == -2) return new TableSnapshot(table, List.of(TYPE), List.of(), List.of());   // expired between the reads: gone
        return snap.withMeta(TableSnapshot.PTTL, pttl).withMeta(TableSnapshot.EXPIRES_AT, pttl < 0 ? -1L : clock.getAsLong() + pttl);
    }

    /** {@code PTTL}: ms left, -1 for no TTL, -2 for no key. */
    private static long pttl(DbProvider p, String key) {
        Object v = single(read(p, "PTTL ?", key));
        return v == null ? -2 : Long.parseLong(DbValues.asString(v).trim());
    }

    /**
     * Δ219: puts back the TTL {@code target} recorded: {@code PERSIST} when it had none, {@code PEXPIRE} with the
     * time left until the recorded expiry, or {@code DEL} when that time has passed (returns false: the key is
     * expected gone). A key {@code target} had absent is left alone.
     */
    @Override
    public boolean restoreMeta(DbProvider p, TableSnapshot target) {
        String table = key(target.table());
        Object at = target.meta(TableSnapshot.EXPIRES_AT);
        if (!(at instanceof Long)) return true;
        long expiresAt = (Long) at;
        long now = pttl(p, table);
        if (now == -2) return true;   // nothing to put a TTL on (the row restore left it absent; the check will say)
        if (expiresAt < 0) {
            if (now >= 0) write(p, "PERSIST", List.of(table));
            return true;
        }
        long left = expiresAt - clock.getAsLong();
        if (left <= 0) {
            write(p, "DEL", List.of(table));
            return false;
        }
        if (now < 0 || Math.abs(now - left) > DbDiff.TTL_TOLERANCE_MS / 2) write(p, "PEXPIRE", List.of(table, left));
        return true;
    }

    private static Map<String, Object> row(String type, String col, Object v) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(TYPE, type);
        row.put(col, v);
        return row;
    }

    private static void cap(DbProvider p, String cmd, String key) {
        Object n = single(read(p, cmd, key));
        if (n != null && Long.parseLong(DbValues.asString(n)) > MAX_SNAPSHOT_ROWS) {
            throw new DbException("Redis key " + key + " has more than " + MAX_SNAPSHOT_ROWS + " elements; snapshot test keys only");
        }
    }

    /** The row's type: its {@code type} column, else inferred from its columns. */
    static String rowType(String key, Map<String, Object> row) {
        for (String c : row.keySet()) {
            if (!COLUMNS.contains(c)) {
                throw new DbException("Fixture row for Redis key " + key + " has an unknown column '" + c + "'; use " + COLUMNS);
            }
        }
        Object t = row.get(TYPE);
        String type;
        if (t != null) {
            type = DbValues.asString(t).trim().toLowerCase(java.util.Locale.ROOT);
            if (!TYPES.contains(type)) throw new DbException("Fixture row for Redis key " + key + ": type must be one of " + TYPES);
        } else if (row.containsKey(FIELD)) {
            type = "hash";
        } else if (row.containsKey(MEMBER)) {
            type = row.containsKey(SCORE) ? "zset" : "set";
        } else {
            type = "string";
        }
        for (String c : List.of(FIELD, VALUE, MEMBER, SCORE)) {
            Object v = row.get(c);
            if (v instanceof Map || v instanceof List || v != null && v.getClass().isArray() && !(v instanceof byte[])) {
                throw new DbException("Fixture row for Redis key " + key + ": '" + c + "' must be text or a number, not an object or array");
            }
        }
        switch (type) {
        case "hash": need(key, row, FIELD, VALUE); break;
        case "zset": need(key, row, MEMBER, SCORE); break;
        case "set": need(key, row, MEMBER); break;
        default: need(key, row, VALUE);
        }
        return type;
    }

    private static void need(String key, Map<String, Object> row, String... cols) {
        for (String c : cols) {
            if (row.get(c) == null) throw new DbException("Fixture row for Redis key " + key + " needs a non-null '" + c + "'");
        }
    }

    /**
     * A key that is now another type than in {@code target} (or that {@code target} had absent) is deleted first, so
     * the element-wise restore never writes a hash/set/zset command to a key of another type.
     */
    @Override
    public void prepareRestore(DbProvider p, TableSnapshot target) {
        String table = key(target.table());
        String now = type(p, table);
        if (now.equals("none")) return;
        String was = target.rows().isEmpty() ? "none" : DbValues.asString(target.rows().get(0).get(TYPE));
        if (!now.equals(was)) write(p, "DEL", List.of(table));
    }

    @Override
    public void insert(DbProvider p, String table, Map<String, Object> row) {
        insertAll(p, table, List.of(row));
    }

    @Override
    public void insertAll(DbProvider p, String table, List<Map<String, Object>> rows) {
        key(table);
        if (rows.isEmpty()) return;
        String type = null;
        for (Map<String, Object> r : rows) {
            String t = rowType(table, r);
            if (type != null && !type.equals(t)) throw new DbException("Fixture rows for Redis key " + table + " mix " + type + " and " + t);
            type = t;
        }
        List<Map<String, Object>> ordered = new ArrayList<>(rows);
        if (type.equals("list") && rows.stream().allMatch(r -> r.get(INDEX) != null)) {
            ordered.sort(Comparator.comparingLong(r -> Long.parseLong(DbValues.asString(r.get(INDEX)))));
        }
        switch (type) {
        case "string":
            if (rows.size() != 1) throw new DbException("Redis key " + table + " is a string: one row only");
            write(p, "SET", List.of(table, rows.get(0).get(VALUE)));
            break;
        case "hash":
            chunks(p, "HSET", table, ordered, FIELD, VALUE);
            break;
        case "list":
            chunks(p, "RPUSH", table, ordered, VALUE);
            break;
        case "set":
            chunks(p, "SADD", table, ordered, MEMBER);
            break;
        default:
            chunks(p, "ZADD", table, ordered, SCORE, MEMBER);
        }
        Object ttl = null;
        for (Map<String, Object> r : rows) if (r.get(TTL) != null) ttl = r.get(TTL);
        if (ttl != null) {
            long s;
            try {
                s = Long.parseLong(DbValues.asString(ttl).trim());
            } catch (NumberFormatException e) {
                throw new DbException("Fixture ttl for Redis key " + table + " must be whole seconds");
            }
            if (s <= 0) throw new DbException("Fixture ttl for Redis key " + table + " must be > 0 seconds");
            write(p, "EXPIRE", List.of(table, s));
        }
    }

    private static void chunks(DbProvider p, String cmd, String key, List<Map<String, Object>> rows, String... cols) {
        for (int from = 0; from < rows.size(); from += CHUNK) {
            List<Object> args = new ArrayList<>();
            args.add(key);
            for (Map<String, Object> r : rows.subList(from, Math.min(rows.size(), from + CHUNK))) {
                for (String c : cols) args.add(r.get(c));
            }
            write(p, cmd, args);
        }
    }

    @Override
    public void delete(DbProvider p, String table, List<String> key, Map<String, Object> row) {
        key(table);
        String type = rowType(table, row);
        switch (type) {
        case "hash": write(p, "HDEL", List.of(table, row.get(FIELD))); break;
        case "set": write(p, "SREM", List.of(table, row.get(MEMBER))); break;
        case "zset": write(p, "ZREM", List.of(table, row.get(MEMBER))); break;
        default: write(p, "DEL", List.of(table));   // string and list are keyless: never deleted row by row
        }
    }

    @Override
    public void update(DbProvider p, String table, List<String> key, List<String> columns, Map<String, Object> row) {
        insert(p, table, row);   // HSET / ZADD overwrite the field or score
    }

    @Override
    public void deleteAll(DbProvider p, String table) {
        write(p, "DEL", List.of(key(table)));
    }

    @Override
    public void statement(DbProvider p, String sql) {
        throw new DbException("SQL fixture files need a jdbc, cassandra or clickhouse data source; use a .json or .csv fixture for Redis/Valkey");
    }
}
