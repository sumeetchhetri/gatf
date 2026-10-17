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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbProviders;
import com.gatf.db.DbQuery;
import com.gatf.db.MiniRedis;
import com.gatf.db.RedisCommand;
import com.gatf.db.RedisDbProvider;

/** Δ213 R2: Redis/Valkey fixtures (seed, snapshot, diff, restore, teardown) against the in-memory MiniRedis. */
class RedisFixturesTest {

    static final String FIXTURE = "{\"user:1\": [{\"field\": \"name\", \"value\": \"Ada\"}, {\"field\": \"note\", \"value\": \"a b\\\" FLUSHALL\"}],"
            + " \"visits\": [{\"value\": 41, \"ttl\": 60}],"
            + " \"queue:jobs\": [{\"type\": \"list\", \"value\": \"b\", \"index\": 1}, {\"type\": \"list\", \"value\": \"a\", \"index\": 0}],"
            + " \"tags\": [{\"member\": \"x\"}, {\"member\": \"y\"}],"
            + " \"board\": [{\"member\": \"ada\", \"score\": 10}, {\"member\": \"bob\", \"score\": 2.5}]}";

    static RedisDbProvider open(MiniRedis mini, String kind, boolean allowWrites) {
        RedisDbProvider p = new RedisDbProvider(kind, cfg -> mini.client());
        p.open(DbConfig.builder("kv").url("localhost").option("allowWrites", String.valueOf(allowWrites)).build());
        return p;
    }

    @Test
    void valkeySeedSnapshotDiffRestoreTeardown() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "valkey", true);
            assertThat(p.kind()).isEqualTo("valkey");
            mini.exec(List.of("HSET", "user:1", "name", "old"));
            mini.exec(List.of("SET", "keep", "1"));
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            String s = f.seed(st, FixtureLoader.parse("kv.json", FIXTURE, null), List.of());
            assertThat(s).contains("9 row(s)").contains("[user:1, visits, queue:jobs, tags, board]");
            assertThat(mini.exec(List.of("HGET", "user:1", "note"))).isEqualTo("a b\" FLUSHALL".getBytes());
            assertThat(mini.exec(List.of("TTL", "visits"))).isEqualTo(60L);
            assertThat(new String((byte[]) ((List<?>) mini.exec(List.of("LRANGE", "queue:jobs", "0", "-1"))).get(0))).isEqualTo("a");

            Map<String, TableSnapshot> snap = f.snapshot(TableSpec.parseList("user:1,queue:jobs,board,visits"));
            assertThat(snap.get("user:1").key()).containsExactly("field");
            assertThat(snap.get("queue:jobs").key()).isEmpty();
            assertThat(snap.get("board").rows()).extracting(r -> r.get("member")).containsExactly("bob", "ada");
            mini.exec(List.of("HSET", "user:1", "name", "Ann", "mail", "m"));
            mini.exec(List.of("ZADD", "board", "3", "cy"));
            mini.exec(List.of("DEL", "visits"));
            List<DbDiff.TableDiff> d = f.diff(snap);
            assertThat(DiffExpect.parse("updated user:1 1, inserted user:1 1, inserted board 1, deleted visits 1").check(d)).isEmpty();

            assertThat(f.restore(st, List.of())).contains("to the seeded state");
            assertThat(DiffExpect.parse("none").check(f.diff(snap))).isEmpty();
            f.teardown(st);
            assertThat(mini.exec(List.of("HGETALL", "user:1"))).asList().hasSize(2);   // name -> old
            assertThat(mini.exec(List.of("EXISTS", "visits", "queue:jobs", "tags", "board"))).isEqualTo(0L);
            assertThat(mini.exec(List.of("GET", "keep"))).isEqualTo("1".getBytes());

            Set<String> allowed = new java.util.HashSet<>(RedisCommand.READ);
            allowed.addAll(RedisCommand.WRITE);
            allowed.add("PING");
            List<String> sent = new ArrayList<>();
            for (List<String> c : mini.received) sent.add(c.get(0).toUpperCase());
            assertThat(sent).isSubsetOf(allowed).doesNotContain("FLUSHALL", "FLUSHDB", "KEYS", "SCAN");
        }
    }

    @Test
    void writesNeedBothGatesAndBadRowsFailClearly() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider ro = open(mini, "redis", false);
            Fixture fx = FixtureLoader.parse("kv.json", FIXTURE, null);
            assertThatThrownBy(() -> new DbFixtures(ro, "kv", false, null, false).seed(new DbFixtures.State(), fx, List.of()))
                    .isInstanceOf(DbException.class).hasMessageContaining("allowWrites: true");
            assertThatThrownBy(() -> new DbFixtures(ro, "kv", true, null, false).seed(new DbFixtures.State(), fx, List.of()))
                    .isInstanceOf(DbException.class).hasMessageContaining("allowWrites=true");
            assertThat(mini.received).noneMatch(c -> RedisCommand.WRITE.contains(c.get(0).toUpperCase()));

            RedisDbProvider p = open(mini, "redis", true);
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.json", "{\"k\": [{\"feild\": \"x\", \"value\": 1}]}", null), List.of()))
                    .hasMessageContaining("unknown column 'feild'");
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.json", "{\"k\": [{\"field\": \"x\", \"value\": 1}, {\"member\": \"m\"}]}", null), List.of()))
                    .hasMessageContaining("mix hash and set");
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.json", "{\"k\": [{\"value\": 1}, {\"value\": 2}]}", null), List.of()))
                    .hasMessageContaining("one row only");
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.json", "{\"k\": [{\"field\": \"x\", \"value\": null}]}", null), List.of()))
                    .hasMessageContaining("non-null 'value'");
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.json", "{\"k\": [{\"value\": 1, \"ttl\": \"soon\"}]}", null), List.of()))
                    .hasMessageContaining("whole seconds");
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(), FixtureLoader.parse("a.sql", "insert into t values (1)", null), List.of()))
                    .hasMessageContaining("use a .json or .csv fixture for Redis/Valkey");
            assertThatThrownBy(() -> f.snapshot(TableSpec.parseList("user:1(name)"))).hasMessageContaining("leave the key out");
            assertThatThrownBy(() -> RedisDialect.key("a b")).hasMessageContaining("not a plain key");
        }
    }

    @Test
    void valkeyIsABuiltInKindOnTheRedisProvider() {
        assertThat(DbProviders.kinds(null)).contains("valkey", "redis");
        assertThat(DbProviders.create("valkey")).isInstanceOf(RedisDbProvider.class);
        assertThat(DbProviders.create("valkey").kind()).isEqualTo("valkey");
        RedisDbProvider.Settings s = RedisDbProvider.settings(DbConfig.builder("v").url("valkeys://cache:6380/2").build());
        assertThat(s.tls).isTrue();
        assertThat(s.nodes.get(0)).containsExactly("cache", "6380");
        assertThat(s.db).isEqualTo(2);
        assertThat(RedisDbProvider.settings(DbConfig.builder("v").url("valkey://cache").build()).tls).isFalse();
        assertThatThrownBy(() -> new RedisDbProvider("memcached")).hasMessageContaining("redis and valkey");
        assertThat(new RedisDbProvider("valkey").describe()).isEqualTo("valkey (not open)");
        assertThat(StoreDialect.of(new RedisDbProvider("valkey"))).isInstanceOf(RedisDialect.class);
        // the query side keeps Δ199's allowlist
        assertThatThrownBy(() -> new RedisDbProvider("valkey", cfg -> null).query(DbQuery.of("KEYS *").build())).isInstanceOf(DbException.class);
    }

    // ---------------------------------------------------------------- Δ213 review: keys that vanish or change type

    @Test
    void teardownPutsBackAHashTheAppDeleted() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "redis", true);
            mini.exec(List.of("HSET", "sess:1", "user", "old"));
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            f.seed(st, FixtureLoader.parse("kv.json", "{\"sess:1\": [{\"field\": \"user\", \"value\": \"ada\"}]}", null), List.of());
            mini.exec(List.of("DEL", "sess:1"));
            assertThat(f.diff(Map.of("sess:1", st.seeded.get("sess:1"))).get(0).deleted).hasSize(1);
            f.teardown(st);
            assertThat(mini.exec(List.of("HGET", "sess:1", "user"))).isEqualTo("old".getBytes());
        }
    }

    @Test
    void teardownPutsBackASetTheAppEmptied() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "redis", true);
            mini.exec(List.of("SADD", "tags", "x"));
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            f.seed(st, FixtureLoader.parse("kv.json", "{\"tags\": [{\"member\": \"y\"}]}", null), List.of());
            mini.exec(List.of("SREM", "tags", "x", "y"));
            f.teardown(st);
            assertThat(mini.exec(List.of("SCARD", "tags"))).isEqualTo(1L);
        }
    }

    @Test
    void teardownPutsBackAHashAFixtureOverwroteWithAString() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "redis", true);
            mini.exec(List.of("HSET", "cfg", "a", "1"));
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            f.seed(st, FixtureLoader.parse("kv.json", "{\"cfg\": [{\"value\": \"flat\"}]}", null), List.of());
            assertThat(mini.exec(List.of("GET", "cfg"))).isEqualTo("flat".getBytes());
            f.teardown(st);
            assertThat(mini.exec(List.of("TYPE", "cfg"))).isEqualTo("hash");
            assertThat(mini.exec(List.of("HGET", "cfg", "a"))).isEqualTo("1".getBytes());
        }
    }

    @Test
    void keysThatDifferOnlyByCaseAreTwoTables() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "redis", true);
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            DbFixtures.State st = new DbFixtures.State();
            f.seed(st, FixtureLoader.parse("kv.json", "{\"User\": [{\"value\": \"a\"}], \"user\": [{\"value\": \"b\"}]}", null), List.of());
            assertThat(f.teardown(st)).contains("[User, user]");
            assertThat(mini.exec(List.of("EXISTS", "User", "user"))).isEqualTo(0L);
        }
    }

    @Test
    void objectValuesAreRefused() throws Exception {
        try (MiniRedis mini = new MiniRedis()) {
            RedisDbProvider p = open(mini, "redis", true);
            DbFixtures f = new DbFixtures(p, "kv", true, null, false);
            assertThatThrownBy(() -> f.seed(new DbFixtures.State(),
                    FixtureLoader.parse("kv.json", "{\"k\": [{\"value\": {\"a\": 1}}]}", null), List.of()))
                    .hasMessageContaining("not an object or array");
        }
    }
}
