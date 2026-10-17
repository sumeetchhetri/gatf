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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Δ199: the Redis provider (kind {@code redis}): standalone, sentinel or cluster, TLS, ACL user. One client per
 * data source, opened once (it pools connections itself).
 *
 * <p>Configuration ({@link DbConfig}): {@code url} is the node list ({@code host[:port][,host[:port]]}, port 6379 by
 * default; a {@code redis://} prefix, or {@code rediss://} for TLS); {@code user} (ACL user) / {@code password};
 * options {@code mode} ({@code standalone} default, {@code sentinel}, {@code cluster}), {@code master} (sentinel),
 * {@code db} (standalone/sentinel), {@code sentinelUser} / {@code sentinelPassword} / {@code sentinelTls} (default:
 * as {@code tls}), {@code timeoutMs} (default 2000),
 * {@code allowWrites} (default false) and the TLS options of {@link StoreTls}.
 *
 * <p>{@link #query} runs one {@link RedisCommand#READ read command} and maps the reply to rows:
 * <ul>
 * <li>a single value ({@code GET}, {@code HGET}, {@code TTL}, {@code EXISTS}, ...) → one row {@code value}; nil → no row;</li>
 * <li>{@code HGETALL} → one row whose columns are the hash fields (no row for a missing key);</li>
 * <li>{@code SMEMBERS} → one row per member, sorted; other lists ({@code LRANGE}, {@code ZRANGE}, {@code MGET},
 *     ...) → one row per element in reply order; with {@code WITHSCORES} → columns {@code value}, {@code score}.</li>
 * </ul>
 * {@link #execute} (hooks, fixtures) runs a read or a {@link RedisCommand#WRITE write command}, and writes only on a
 * data source with {@code allowWrites=true}; it returns an integer reply, else -1.
 *
 * <p>Δ213: the same provider serves kind {@code valkey} (Valkey speaks the Redis protocol; Jedis is the client), with
 * the same READ/WRITE allowlists; a {@code valkey://} / {@code valkeys://} prefix works like {@code redis://} /
 * {@code rediss://}.
 */
public class RedisDbProvider implements DbProvider {

    static final int DEFAULT_PORT = 6379;

    /** Parsed connection settings; pure, so they can be checked without a server. */
    public static final class Settings {
        public final String mode;
        public final List<String[]> nodes;
        public final String master;
        public final int db;
        public final boolean tls;
        public final int timeoutMs;
        public final boolean allowWrites;
        public final boolean sentinelTls;

        Settings(String mode, List<String[]> nodes, String master, int db, boolean tls, int timeoutMs, boolean allowWrites, boolean sentinelTls) {
            this.mode = mode;
            this.nodes = nodes;
            this.master = master;
            this.db = db;
            this.tls = tls;
            this.timeoutMs = timeoutMs;
            this.allowWrites = allowWrites;
            this.sentinelTls = sentinelTls;
        }
    }

    private final Function<DbConfig, RedisClient> clientFactory;
    private final String kind;
    private DbConfig config;
    private Settings settings;
    private volatile RedisClient client;

    public RedisDbProvider() {
        this(JedisRedisClient::open);
    }

    /** For tests: a factory from config to client (a fake). */
    public RedisDbProvider(Function<DbConfig, RedisClient> clientFactory) {
        this("redis", clientFactory);
    }

    /** Δ213: the provider under another kind name ({@code valkey}). */
    public RedisDbProvider(String kind) {
        this(kind, JedisRedisClient::open);
    }

    /** Δ213: a kind name ({@code redis} or {@code valkey}) and a client factory. */
    public RedisDbProvider(String kind, Function<DbConfig, RedisClient> clientFactory) {
        if (!"redis".equals(kind) && !"valkey".equals(kind)) throw new DbException("RedisDbProvider serves redis and valkey, not " + kind);
        this.kind = kind;
        this.clientFactory = clientFactory;
    }

    @Override
    public String kind() {
        return kind;
    }

    public static Settings settings(DbConfig cfg) {
        String url = cfg.url().trim();
        boolean tls = StoreTls.enabled(cfg);
        if (url.regionMatches(true, 0, "rediss://", 0, 9)) {
            tls = true;
            url = url.substring(9);
        } else if (url.regionMatches(true, 0, "redis://", 0, 8)) {
            url = url.substring(8);
        } else if (url.regionMatches(true, 0, "valkeys://", 0, 10)) {   // Δ213
            tls = true;
            url = url.substring(10);
        } else if (url.regionMatches(true, 0, "valkey://", 0, 9)) {   // Δ213
            url = url.substring(9);
        }
        if (url.contains("@")) {
            throw new DbException("Data source " + cfg.name() + ": put the Redis user and password in user=/password=, not in the url");
        }
        int slash = url.indexOf('/');
        String db = cfg.option("db", null);
        if (slash >= 0) {
            String path = url.substring(slash + 1).trim();
            if (!path.isEmpty() && db == null) db = path;
            url = url.substring(0, slash);
        }
        String mode = cfg.option("mode", "standalone").trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("standalone") && !mode.equals("sentinel") && !mode.equals("cluster")) {
            throw new DbException("Data source " + cfg.name() + ": mode must be standalone, sentinel or cluster, not '" + mode + "'");
        }
        List<String[]> nodes = new ArrayList<>();
        for (String part : url.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            String host = p;
            String port = String.valueOf(mode.equals("sentinel") ? 26379 : DEFAULT_PORT);
            if (p.startsWith("[")) {
                int end = p.indexOf(']');
                if (end < 0) throw new DbException("Bad Redis node " + p);
                host = p.substring(1, end);
                if (p.length() > end + 1) {
                    if (p.charAt(end + 1) != ':') throw new DbException("Bad Redis node " + p);
                    port = p.substring(end + 2);
                }
            } else if (p.indexOf(':') >= 0 && p.indexOf(':') == p.lastIndexOf(':')) {
                host = p.substring(0, p.indexOf(':'));
                port = p.substring(p.indexOf(':') + 1);
            }
            CassandraDbProvider.positiveInt(port, "Redis port");
            if (host.isEmpty()) throw new DbException("Bad Redis node " + p);
            nodes.add(new String[] {host, port});
        }
        if (nodes.isEmpty()) throw new DbException("Data source " + cfg.name() + ": no Redis node in the url");
        String master = cfg.option("master", null);
        if (mode.equals("sentinel") && master == null) throw new DbException("Data source " + cfg.name() + ": sentinel mode needs master=<name>");
        if (mode.equals("standalone") && nodes.size() > 1) {
            throw new DbException("Data source " + cfg.name() + ": several nodes need mode=cluster or mode=sentinel");
        }
        int dbIndex = db == null ? 0 : CassandraDbProvider.positiveInt(db, "db");
        if (mode.equals("cluster") && dbIndex != 0) throw new DbException("Data source " + cfg.name() + ": Redis Cluster has only db 0");
        int timeout = CassandraDbProvider.positiveInt(cfg.option("timeoutMs",
                String.valueOf(cfg.queryTimeoutSec() > 0 ? cfg.queryTimeoutSec() * 1000 : 2000)), "timeoutMs");
        DbMask.register(cfg.option("sentinelPassword", null));
        String sentinelTls = cfg.option("sentinelTls", null);
        return new Settings(mode, nodes, master, dbIndex, tls, timeout,
                Boolean.parseBoolean(cfg.option("allowWrites", "false").trim()),
                sentinelTls == null ? tls : Boolean.parseBoolean(sentinelTls.trim()));
    }

    @Override
    public void open(DbConfig cfg) {
        this.config = cfg;
        this.settings = settings(cfg);
        RedisClient c = null;
        try {
            c = clientFactory.apply(cfg);
            c.call("PING", java.util.Collections.emptyList());   // the pooled client connects lazily: check now
            client = c;
        } catch (DbException | RuntimeException | LinkageError e) {
            if (c != null) {
                try {
                    c.close();
                } catch (RuntimeException ignore) {
                    // best effort
                }
            }
            if (e instanceof DbException) throw (DbException) e;
            throw new DbException("Connection to " + (kind.equals("valkey") ? "Valkey " : "Redis ") + cfg.name() + " (" + cfg.maskedUrl() + ") failed", e);
        }
    }

    private RedisClient client() {
        RedisClient c = client;
        if (c == null) throw new DbException("Data source is not open");
        return c;
    }

    @Override
    public DbResult query(DbQuery q) {
        RedisCommand c = RedisCommand.parse(q.text(), q.positional(), q.named(), q.strict());
        if (!c.isRead()) {
            throw new DbException("Redis queries run read commands only (" + new java.util.TreeSet<>(RedisCommand.READ)
                    + "); refused " + c.name);
        }
        long t0 = System.nanoTime();
        Object reply = send(client(), c);
        return toResult(c, reply, q.maxRows(), q.asText(), (System.nanoTime() - t0) / 1_000_000);
    }

    @Override
    public long execute(DbQuery q) {
        RedisClient cl = client();
        if (q.readOnly()) throw new DbException("Read-only data source access: refused a command on " + config.name());
        RedisCommand c = RedisCommand.parse(q.text(), q.positional(), q.named(), q.strict());
        if (!c.isRead() && !c.isWrite()) {
            throw new DbException("Redis command " + c.name + " is not allowed; fixtures may run " + new java.util.TreeSet<>(RedisCommand.WRITE));
        }
        if (c.isWrite() && !settings.allowWrites) {
            throw new DbException("Data source " + config.name() + " is read-only: set allowWrites=true to let fixtures and hooks run " + c.name);
        }
        Object reply = send(cl, c);
        return reply instanceof Long ? (Long) reply : -1;
    }

    private Object send(RedisClient cl, RedisCommand c) {
        try {
            return cl.call(c.name, c.args);
        } catch (DbException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DbException("Redis command " + c + " failed on " + config.name(), e);
        }
    }

    /** The reply of {@code c} as rows; see the class comment. */
    public static DbResult toResult(RedisCommand c, Object reply, int maxRows, boolean asText, long ms) {
        Object r = decode(reply);
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> cols = new ArrayList<>();
        if (c.name.equals("HGETALL")) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (r instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) r).entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
            } else if (r instanceof List) {
                List<?> l = (List<?>) r;
                for (int i = 0; i + 1 < l.size(); i += 2) row.put(String.valueOf(l.get(i)), l.get(i + 1));
            }
            if (!row.isEmpty()) {
                cols.addAll(row.keySet());
                rows.add(text(row, asText));
            }
        } else if (r instanceof List) {
            List<?> l = (List<?>) r;
            boolean scores = c.name.startsWith("Z") && c.args.stream().anyMatch(a -> a.equalsIgnoreCase("WITHSCORES"));
            cols.add("value");
            if (scores) {
                cols.add("score");
                for (int i = 0; i < l.size(); i++) {
                    Object e = l.get(i);
                    Map<String, Object> row = new LinkedHashMap<>();
                    if (e instanceof List && ((List<?>) e).size() == 2) {   // RESP3: [member, score] pairs
                        row.put("value", ((List<?>) e).get(0));
                        row.put("score", ((List<?>) e).get(1));
                    } else {
                        row.put("value", e);
                        row.put("score", i + 1 < l.size() ? l.get(++i) : null);
                    }
                    rows.add(text(row, asText));
                }
            } else {
                List<Object> vals = new ArrayList<>(l);
                if (c.name.equals("SMEMBERS")) vals.sort((a, b) -> String.valueOf(a).compareTo(String.valueOf(b)));
                for (Object v : vals) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("value", v);
                    rows.add(text(row, asText));
                }
            }
        } else {
            cols.add("value");
            if (r != null) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("value", r);
                rows.add(text(row, asText));
            }
        }
        if (maxRows > 0 && rows.size() > maxRows) rows = new ArrayList<>(rows.subList(0, maxRows));
        return new DbResult(cols, rows, ms);
    }

    private static Map<String, Object> text(Map<String, Object> row, boolean asText) {
        if (!asText) return row;
        for (Map.Entry<String, Object> e : row.entrySet()) e.setValue(DbValues.asString(e.getValue()));
        return row;
    }

    /** Bulk replies as UTF-8 text, recursively. */
    static Object decode(Object o) {
        if (o instanceof byte[]) return new String((byte[]) o, StandardCharsets.UTF_8);
        if (o instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object x : (List<?>) o) out.add(decode(x));
            return out;
        }
        if (o instanceof Map) {
            Map<Object, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) out.put(decode(e.getKey()), decode(e.getValue()));
            return out;
        }
        return o;
    }

    public Settings settings() {
        return settings;
    }

    @Override
    public String describe() {
        return config == null ? kind + " (not open)" : kind + " " + config;
    }

    @Override
    public void close() {
        RedisClient c = client;
        client = null;
        if (c != null) {
            try {
                c.close();
            } catch (RuntimeException ignore) {
                // already closed
            }
        }
    }
}
