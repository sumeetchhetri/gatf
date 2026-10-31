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
package com.gatf.db.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.gatf.db.CassandraDbProvider;
import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.db.RedisDbProvider;

/**
 * Δ199: the Cassandra and Redis providers against real servers, through the real java-driver 4 and Jedis 5 (both on
 * the test class path, as a project would put them). Opt-in, CI only: {@code mvn -B -Pdb-it -pl alldep-jar -am verify}.
 * Skipped when Docker isn't available. Plain {@code GenericContainer}s, so no extra Testcontainers module (the
 * Cassandra module drags in the 3.x driver).
 */
@Testcontainers(disabledWithoutDocker = true)
class StoreContainersIT {

    static final String REDIS_PASSWORD = "it-redis-pw-4242";

    @Container
    static final GenericContainer<?> CASSANDRA = new GenericContainer<>("cassandra:4.1")
            .withExposedPorts(9042)
            .withEnv("MAX_HEAP_SIZE", "512M").withEnv("HEAP_NEWSIZE", "128M")
            .waitingFor(Wait.forLogMessage(".*Starting listening for CQL clients.*\\n", 1).withStartupTimeout(Duration.ofMinutes(4)));

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379)
            .withCommand("redis-server", "--user", "default", "off", "--user", "app", "on", ">" + REDIS_PASSWORD, "~*", "&*", "+@all"); // one token per ACL word (Redis 7 quotes each argument; Δ213)

    @Test
    void cassandra() {
        CassandraDbProvider p = new CassandraDbProvider();
        p.open(DbConfig.builder("cass").url(CASSANDRA.getHost() + ":" + CASSANDRA.getMappedPort(9042))
                .option("datacenter", "datacenter1").option("pageSize", "2").build());
        p.execute(DbQuery.of("create keyspace if not exists shop with replication = {'class': 'SimpleStrategy', 'replication_factor': 1}").build());
        p.execute(DbQuery.of("create table if not exists shop.orders (id int primary key, customer text, status text, tags set<text>)").build());
        for (int i = 1; i <= 5; i++) {
            p.execute(DbQuery.of("insert into shop.orders (id, customer, status, tags) values (:id, :c, 'NEW', :t)")
                    .named(Map.of("id", String.valueOf(i), "c", i == 1 ? "acme" : "zeta", "t", "[\"a\"]")).build());
        }
        // a bound injection string is data
        assertThat(p.query(DbQuery.of("select id from shop.orders where customer = :c allow filtering")
                .named(Map.of("c", "acme' OR customer = 'zeta")).build()).size()).isZero();
        DbResult r = p.query(DbQuery.of("select id, status, tags from shop.orders where id = :id").named(Map.of("id", "1")).readOnly(true).build());
        assertThat(r.rows()).containsExactly(Map.of("id", 1, "status", "NEW", "tags", List.of("a")));
        // five rows over pages of two
        assertThat(p.query(DbQuery.of("/*+ consistency=ONE */ select id from shop.orders").build()).size()).isEqualTo(5);
        assertThat(p.query(DbQuery.of("select id from shop.orders").maxRows(3).build()).size()).isEqualTo(3);
        assertThat(p.execute(DbQuery.of("insert into shop.orders (id) values (1) if not exists").build())).isZero();
        assertThatThrownBy(() -> p.query(DbQuery.of("select nope from shop.orders").build())).isInstanceOf(DbException.class);
        assertThatThrownBy(() -> p.query(DbQuery.of("delete from shop.orders where id = 1").build())).isInstanceOf(DbException.class);
        p.close();
    }

    @Test
    void redis() {
        RedisDbProvider p = new RedisDbProvider();
        p.open(DbConfig.builder("cache").url(REDIS.getHost() + ":" + REDIS.getMappedPort(6379)).user("app").password(REDIS_PASSWORD)
                .option("allowWrites", "true").build());
        p.execute(DbQuery.of("HSET user:1 status ACTIVE name :n").named(Map.of("n", "Ada Lovelace")).build());
        p.execute(DbQuery.of("SADD tags b a").build());
        p.execute(DbQuery.of("ZADD board 2 bob 1 ann").build());
        assertThat(p.query(DbQuery.of("HGET user:1 status").build()).rows()).containsExactly(Map.of("value", "ACTIVE"));
        assertThat(p.query(DbQuery.of("HGETALL user:1").build()).rows()).containsExactly(Map.of("status", "ACTIVE", "name", "Ada Lovelace"));
        assertThat(p.query(DbQuery.of("SMEMBERS tags").build()).rows()).extracting(m -> m.get("value")).containsExactly("a", "b");
        assertThat(p.query(DbQuery.of("ZRANGE board 0 -1 WITHSCORES").build()).rows())
                .containsExactly(Map.of("value", "ann", "score", "1"), Map.of("value", "bob", "score", "2"));
        assertThat(p.query(DbQuery.of("TTL user:1").build()).rows()).containsExactly(Map.of("value", -1L));
        assertThat(p.query(DbQuery.of("EXISTS user:1").build()).rows()).containsExactly(Map.of("value", 1L));
        assertThatThrownBy(() -> p.query(DbQuery.of("DEL user:1").build())).isInstanceOf(DbException.class);
        assertThat(p.execute(DbQuery.of("DEL user:1 tags board").build())).isEqualTo(3);
        p.close();

        RedisDbProvider wrong = new RedisDbProvider();
        // Δ219: open() connects (and fails) on a wrong password, so the refusal may come from open or from the query
        assertThatThrownBy(() -> {
            wrong.open(DbConfig.builder("cache2").url(REDIS.getHost() + ":" + REDIS.getMappedPort(6379)).user("app").password("not-" + REDIS_PASSWORD).build());
            wrong.query(DbQuery.of("GET a").build());
        }).isInstanceOf(DbException.class).hasMessageContaining("WRONGPASS").hasMessageNotContaining(REDIS_PASSWORD);
        wrong.close();
    }
}
