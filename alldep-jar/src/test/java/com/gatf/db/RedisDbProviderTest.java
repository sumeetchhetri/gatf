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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ199 R2: the Redis provider against an in-memory Redis (no client library, no server). */
public class RedisDbProviderTest {

    static final String PASSWORD = "Redis-Leak-Canary-5521";

    static DbConfig cfg(String url, String... options) {
        DbConfig.Builder b = DbConfig.builder("cache").url(url).user("app").password(PASSWORD);
        for (int i = 0; i + 1 < options.length; i += 2) b.option(options[i], options[i + 1]);
        return b.build();
    }

    static RedisDbProvider open(MiniRedis r, String... options) {
        RedisDbProvider p = new RedisDbProvider(c -> r.client());
        p.open(cfg("redis://127.0.0.1:6379", options));
        return p;
    }

    static MiniRedis seeded() {
        MiniRedis r = new MiniRedis();
        r.exec(List.of("HSET", "user:1", "status", "ACTIVE", "name", "Ada"));
        r.exec(List.of("SET", "greeting", "hello"));
        r.exec(List.of("RPUSH", "queue", "a", "b", "c"));
        r.exec(List.of("SADD", "tags", "x", "z", "y"));
        r.exec(List.of("ZADD", "board", "10", "ann", "5", "bob", "7.5", "cy"));
        r.exec(List.of("EXPIRE", "greeting", "60"));
        return r;
    }

    @Test
    void readCommandsMapToRows() {
        RedisDbProvider p = open(seeded());
        DbResult r = p.query(DbQuery.of("HGET user:1 status").readOnly(true).build());
        assertThat(r.columns()).containsExactly("value");
        assertThat(r.rows()).containsExactly(Map.of("value", "ACTIVE"));
        assertThat(p.query(DbQuery.of("HGET user:1 missing").build()).size()).isZero();   // nil → no row
        assertThat(p.query(DbQuery.of("GET nokey").build()).size()).isZero();

        DbResult h = p.query(DbQuery.of("HGETALL user:1").build());
        assertThat(h.columns()).containsExactly("status", "name");
        assertThat(h.rows()).containsExactly(Map.of("status", "ACTIVE", "name", "Ada"));
        assertThat(p.query(DbQuery.of("HGETALL user:404").build()).size()).isZero();

        assertThat(p.query(DbQuery.of("LRANGE queue 0 -1").build()).rows()).extracting(m -> m.get("value")).containsExactly("a", "b", "c");
        // SMEMBERS comes back in no particular order; rows are sorted so assertions are stable
        assertThat(p.query(DbQuery.of("SMEMBERS tags").build()).rows()).extracting(m -> m.get("value")).containsExactly("x", "y", "z");
        DbResult z = p.query(DbQuery.of("ZRANGE board 0 -1 withscores").build());
        assertThat(z.columns()).containsExactly("value", "score");
        assertThat(z.rows()).containsExactly(Map.of("value", "bob", "score", "5"), Map.of("value", "cy", "score", "7.5"), Map.of("value", "ann", "score", "10"));
        assertThat(p.query(DbQuery.of("ZRANGE board 0 0").build()).rows()).containsExactly(Map.of("value", "bob"));

        assertThat(p.query(DbQuery.of("TTL greeting").build()).rows()).containsExactly(Map.of("value", 60L));
        assertThat(p.query(DbQuery.of("TTL nokey").build()).rows()).containsExactly(Map.of("value", -2L));
        assertThat(p.query(DbQuery.of("EXISTS user:1 greeting nokey").build()).rows()).containsExactly(Map.of("value", 2L));
        assertThat(p.query(DbQuery.of("EXISTS user:1").asText(true).build()).toVarsByPosition(List.of("e"))).containsExactly(Map.of("e", "1"));
        assertThat(p.query(DbQuery.of("LRANGE queue 0 -1").maxRows(2).build()).size()).isEqualTo(2);
    }

    @Test
    void bindsAreSeparateArguments() {
        MiniRedis r = seeded();
        RedisDbProvider p = open(r);
        DbResult res = p.query(DbQuery.of("HGET :key ?").named(Map.of("key", "user:1")).bind("status").build());
        assertThat(res.rows()).containsExactly(Map.of("value", "ACTIVE"));
        String evil = "status\r\nFLUSHALL";
        assertThat(p.query(DbQuery.of("HGET user:1 :f").named(Map.of("f", evil)).build()).size()).isZero();
        assertThat(r.received.get(r.received.size() - 1)).containsExactly("HGET", "user:1", evil);
        assertThat(r.received).noneMatch(c -> c.get(0).equals("FLUSHALL"));
    }

    @Test
    void onlyReadCommandsQueryAndWritesNeedAllowWrites() {
        MiniRedis r = seeded();
        RedisDbProvider p = open(r);
        for (String w : new String[] {"SET greeting x", "DEL user:1", "FLUSHALL", "CONFIG SET dir /tmp", "EVAL \"return 1\" 0", "KEYS *"}) {
            assertThatThrownBy(() -> p.query(DbQuery.of(w).build())).as(w).isInstanceOf(DbException.class).hasMessageContaining("read commands only");
        }
        assertThatThrownBy(() -> p.execute(DbQuery.of("SET greeting x").build()))
                .isInstanceOf(DbException.class).hasMessageContaining("allowWrites=true");
        assertThat(p.execute(DbQuery.of("GET greeting").build())).isEqualTo(-1);   // a read in a hook is fine
        assertThat(p.execute(DbQuery.of("EXISTS greeting").build())).isEqualTo(1);

        RedisDbProvider w = open(r, "allowWrites", "true");
        assertThat(w.settings().allowWrites).isTrue();
        assertThat(w.execute(DbQuery.of("SET greeting bye").build())).isEqualTo(-1);
        assertThat(w.execute(DbQuery.of("DEL greeting queue").build())).isEqualTo(2);
        assertThatThrownBy(() -> w.execute(DbQuery.of("FLUSHALL").build())).isInstanceOf(DbException.class).hasMessageContaining("not allowed");
        assertThatThrownBy(() -> w.execute(DbQuery.of("SET a b").readOnly(true).build())).isInstanceOf(DbException.class).hasMessageContaining("Read-only");
        assertThat(r.received).noneMatch(c -> c.get(0).equals("FLUSHALL") || c.get(0).equals("CONFIG"));
    }

    @Test
    void serverErrorsFailWithoutThePassword() {
        MiniRedis r = seeded();
        int[] closed = {0};
        RedisDbProvider p = new RedisDbProvider(c -> new RedisClient() {
            @Override public Object call(String command, List<String> args) {
                throw new IllegalStateException("WRONGPASS user=app pass=" + PASSWORD);
            }
            @Override public void close() {
                closed[0]++;
            }
        });
        // open checks the connection (PING), fails masked and closes the client
        Throwable e = CassandraDbProviderTest.catchIt(() -> p.open(cfg("127.0.0.1")));
        assertThat(e).isInstanceOf(DbException.class).hasMessageContaining("WRONGPASS").hasMessageNotContaining(PASSWORD);
        assertThat(closed[0]).isEqualTo(1);
        assertThat(p.describe()).contains("password=****").doesNotContain(PASSWORD);
        RedisDbProvider later = new RedisDbProvider(c -> new RedisClient() {
            @Override public Object call(String command, List<String> args) {
                if (command.equals("PING")) return "PONG";
                throw new IllegalStateException("ERR for GET session:Bound-Secret-Token-9");
            }
            @Override public void close() {
            }
        });
        later.open(cfg("127.0.0.1"));
        e = CassandraDbProviderTest.catchIt(() -> later.query(DbQuery.of("GET :k").named(Map.of("k", "x")).build()));
        assertThat(e.getMessage()).contains("Redis command GET [1 args] failed on cache");
        RedisDbProvider linkage = new RedisDbProvider(c -> { throw new NoClassDefFoundError("org/apache/commons/pool2/PooledObject"); });
        assertThatThrownBy(() -> linkage.open(cfg("127.0.0.1"))).isInstanceOf(DbException.class).hasMessageContaining("NoClassDefFoundError");
        RedisDbProvider wrongType = open(r);
        assertThatThrownBy(() -> wrongType.query(DbQuery.of("HGET greeting x").build())).hasMessageContaining("WRONGTYPE");
        RedisDbProvider broken = new RedisDbProvider(c -> { throw new IllegalStateException("connect refused " + PASSWORD); });
        assertThatThrownBy(() -> broken.open(cfg("127.0.0.1"))).isInstanceOf(DbException.class)
                .hasMessageContaining("Connection to Redis cache").hasMessageNotContaining(PASSWORD);
    }

    @Test
    void settingsParse() {
        RedisDbProvider.Settings s = RedisDbProvider.settings(cfg("rediss://cache.local/3"));
        assertThat(s.mode).isEqualTo("standalone");
        assertThat(s.tls).isTrue();
        assertThat(s.db).isEqualTo(3);
        assertThat(s.nodes.get(0)).containsExactly("cache.local", "6379");
        assertThat(s.timeoutMs).isEqualTo(2000);
        assertThat(s.allowWrites).isFalse();
        s = RedisDbProvider.settings(cfg("redis://cache.local:6380/3", "db", "5", "timeoutMs", "500"));
        assertThat(s.db).isEqualTo(5);
        assertThat(s.tls).isFalse();
        assertThat(s.timeoutMs).isEqualTo(500);
        s = RedisDbProvider.settings(cfg("s1,s2:26380,[::1]", "mode", "SENTINEL", "master", "mymaster", "sentinelPassword", "sent-pw-1"));
        assertThat(s.mode).isEqualTo("sentinel");
        assertThat(s.master).isEqualTo("mymaster");
        assertThat(s.nodes).extracting(n -> n[0] + ":" + n[1]).containsExactly("s1:26379", "s2:26380", "::1:26379");
        assertThat(DbMask.mask("x sent-pw-1 y")).isEqualTo("x **** y");
        s = RedisDbProvider.settings(cfg("n1:7000,n2:7001", "mode", "cluster", "tls", "true"));
        assertThat(s.mode).isEqualTo("cluster");
        assertThat(s.tls).isTrue();
        assertThat(RedisDbProvider.settings(DbConfig.builder("q").url("h").queryTimeoutSec(3).build()).timeoutMs).isEqualTo(3000);
        assertThat(RedisDbProvider.settings(cfg("[::1]:7000")).nodes.get(0)).containsExactly("::1", "7000");

        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("redis://app:secret@h"))).hasMessageContaining("not in the url");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("h", "mode", "ring"))).hasMessageContaining("standalone, sentinel or cluster");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("h", "mode", "sentinel"))).hasMessageContaining("master=");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("a,b"))).hasMessageContaining("mode=cluster");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("a,b", "mode", "cluster", "db", "2"))).hasMessageContaining("only db 0");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg(" , "))).hasMessageContaining("no Redis node");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("h:x"))).hasMessageContaining("port");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("[::1"))).hasMessageContaining("Bad Redis node");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("[::1]x6379"))).hasMessageContaining("Bad Redis node");
        assertThat(RedisDbProvider.settings(cfg("rediss://s1", "mode", "sentinel", "master", "m")).sentinelTls).isTrue();
        assertThat(RedisDbProvider.settings(cfg("rediss://s1", "mode", "sentinel", "master", "m", "sentinelTls", "false")).sentinelTls).isFalse();
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg(":6379"))).hasMessageContaining("Bad Redis node");
        assertThatThrownBy(() -> RedisDbProvider.settings(cfg("h", "db", "x"))).hasMessageContaining("db");
    }

    @Test
    void replyShapes() {
        RedisCommand hgetall = RedisCommand.parse("HGETALL k", null, null, true);
        Map<Object, Object> resp3 = new LinkedHashMap<>();
        resp3.put("a".getBytes(StandardCharsets.UTF_8), "1".getBytes(StandardCharsets.UTF_8));
        assertThat(RedisDbProvider.toResult(hgetall, resp3, 0, false, 0).rows()).containsExactly(Map.of("a", "1"));
        RedisCommand z = RedisCommand.parse("ZRANGE k 0 -1 WITHSCORES", null, null, true);
        assertThat(RedisDbProvider.toResult(z, List.of(List.of("m", 2.0)), 0, true, 0).rows()).containsExactly(Map.of("value", "m", "score", "2.0"));
        assertThat(RedisDbProvider.toResult(z, List.of("odd"), 0, false, 0).rows().get(0)).containsEntry("score", null);
        RedisCommand mget = RedisCommand.parse("MGET a b", null, null, true);
        assertThat(RedisDbProvider.toResult(mget, Arrays.asList("1".getBytes(StandardCharsets.UTF_8), null), 0, true, 0).rows())
                .extracting(m -> m.get("value")).containsExactly("1", null);
        assertThat(RedisDbProvider.toResult(RedisCommand.parse("GET a", null, null, true), "OK", 0, false, 0).rows()).containsExactly(Map.of("value", "OK"));
    }

    @Test
    void lifecycle() {
        MiniRedis r = seeded();
        int[] closes = {0};
        RedisDbProvider p = new RedisDbProvider(c -> new RedisClient() {
            @Override public Object call(String command, List<String> args) { return r.client().call(command, args); }
            @Override public void close() { closes[0]++; if (closes[0] > 0) throw new IllegalStateException("closed twice?"); }
        });
        assertThat(p.describe()).contains("not open");
        assertThat(p.kind()).isEqualTo("redis");
        assertThatThrownBy(() -> p.execute(DbQuery.of("SET a b").build())).isInstanceOf(DbException.class).hasMessageContaining("not open");
        p.open(cfg("h"));
        p.close();
        p.close();
        assertThat(closes[0]).isEqualTo(1);
        assertThatThrownBy(() -> p.query(DbQuery.of("GET a").build())).hasMessageContaining("not open");
    }
}
