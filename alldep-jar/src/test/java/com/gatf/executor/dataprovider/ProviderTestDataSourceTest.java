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
package com.gatf.executor.dataprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.db.CassandraDbProvider;
import com.gatf.db.CassandraDbProviderTest;
import com.gatf.db.DbConfig;
import com.gatf.db.MiniRedis;
import com.gatf.db.RedisDbProvider;

/**
 * Δ199: the key=value Cassandra and Redis data sources: args, secret refs, providers (the loop form) by name and by
 * position, hooks, and the leak test (no password in logs or reports).
 */
class ProviderTestDataSourceTest {

    static final String PASSWORD = "Ds-Leak-Canary-6630";

    static <T extends ProviderTestDataSource> T ds(T ds, String... args) {
        ds.setDataSourceName("store");
        ds.setArgs(args);
        return ds;
    }

    static MiniRedis seeded() {
        MiniRedis r = new MiniRedis();
        r.exec(List.of("HSET", "user:1", "status", "ACTIVE", "name", "Ada"));
        r.exec(List.of("RPUSH", "queue", "a", "b"));
        return r;
    }

    static RedisTestDataSource redis(MiniRedis r, String... args) {
        RedisTestDataSource ds = ds(new RedisTestDataSource(), args);
        ds.setProviderFactory(cfg -> new RedisDbProvider(c -> r.client()));
        return ds;
    }

    static GatfTestDataProvider provider(String query, String vars, String props) {
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setQueryStr(query);
        p.setProviderProperties(vars);
        p.setSourceProperties(props);
        return p;
    }

    @Test
    void argsAreKeyValueAndTyposFail() {
        CassandraTestDataSource c = ds(new CassandraTestDataSource(), "contactPoints=h1,h2:9043", "datacenter = dc1", "keyspace=shop",
                "user=app", "password=" + PASSWORD, "queryTimeoutSec=9", "consistency=QUORUM");
        DbConfig cfg = c.config(c.parseArgs(c.getArgs()));
        assertThat(cfg.url()).isEqualTo("h1,h2:9043");
        assertThat(cfg.option("datacenter", null)).isEqualTo("dc1");
        assertThat(cfg.option("consistency", null)).isEqualTo("QUORUM");
        assertThat(cfg.options()).doesNotContainKeys("user", "password", "contactPoints");
        assertThat(cfg.queryTimeoutSec()).isEqualTo(9);
        assertThat(cfg.password()).isEqualTo(PASSWORD);
        assertThat(cfg.toString()).doesNotContain(PASSWORD);
        assertThat(cfg.classLoader()).isNull();   // no run context: the context class loader

        assertThatThrownBy(() -> c.parseArgs(new String[] {"contactPoints=h", "keyspce=shop"}))
                .isInstanceOf(AssertionError.class).hasMessageContaining("Unknown argument 'keyspce'").hasMessageContaining("keyspace");
        assertThatThrownBy(() -> c.parseArgs(new String[] {"contactPoints=h", "just-a-value"})).hasMessageContaining("Argument 2").hasMessageContaining("key=value");
        assertThatThrownBy(() -> c.parseArgs(new String[] {"contactPoints=h", "user=a", "user=b"})).hasMessageContaining("twice");
        assertThatThrownBy(() -> c.parseArgs(new String[] {"datacenter=dc1"})).hasMessageContaining("contactPoints=... is required");
        assertThatThrownBy(() -> c.parseArgs(new String[0])).hasMessageContaining("No arguments");
        assertThatThrownBy(() -> c.parseArgs(null)).hasMessageContaining("No arguments");
        assertThatThrownBy(() -> c.config(c.parseArgs(new String[] {"contactPoints=h", "queryTimeoutSec=soon"}))).hasMessageContaining("queryTimeoutSec");
        RedisTestDataSource r = ds(new RedisTestDataSource(), "nodes=h", "mode=cluster", "allowWrites=true");
        assertThat(r.config(r.parseArgs(r.getArgs())).option("mode", null)).isEqualTo("cluster");
        assertThatThrownBy(() -> r.parseArgs(new String[] {"nodes=h", "datacenter=x"})).hasMessageContaining("Unknown argument 'datacenter'");
    }

    @Test
    void secretRefsResolveInArgs(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("cass.pw");
        Files.write(f, (PASSWORD + "\n").getBytes(StandardCharsets.UTF_8));
        CassandraTestDataSource c = ds(new CassandraTestDataSource(), "contactPoints=h", "datacenter=dc1",
                "password=${secret:file:" + f.toAbsolutePath() + "}");
        DbConfig cfg = c.config(c.parseArgs(c.getArgs()));
        assertThat(cfg.password()).isEqualTo(PASSWORD);
        assertThat(com.gatf.secret.Redactor.mask("x " + PASSWORD)).doesNotContain(PASSWORD);
    }

    @Test
    void redisProvidersMapByNameOrPosition() {
        RedisTestDataSource ds = redis(seeded(), "nodes=127.0.0.1", "password=" + PASSWORD);
        ds.init();
        assertThat(ds.getDbProvider()).isInstanceOf(RedisDbProvider.class);
        // every variable is a column (hash field): by name, whatever the field order
        assertThat(ds.provide(provider("HGETALL user:1", "name,status", null), null))
                .containsExactly(Map.of("name", "Ada", "status", "ACTIVE"));
        // sourceProperties name the fields explicitly
        assertThat(ds.provide(provider("HGETALL user:1", "who", "name"), null)).containsExactly(Map.of("who", "Ada"));
        // otherwise by position: one row per list element
        assertThat(ds.provide(provider("LRANGE queue 0 -1", "item", null), null)).containsExactly(Map.of("item", "a"), Map.of("item", "b"));
        assertThat(ds.provide("HGET :key status", "s", null, n -> Optional.of("user:1"))).containsExactly(Map.of("s", "ACTIVE"));
        assertThat(ds.provide(provider("HGETALL user:404", "a,b", null), null)).isEmpty();
        // providers are reads: a write command is refused even with allowWrites
        assertThatThrownBy(() -> ds.provide(provider("DEL user:1", "x", null), null)).hasMessageContaining("read commands only");
        assertThatThrownBy(() -> ds.provide(provider("HGETALL user:1", "a,b", "name"), null)).hasMessageContaining("sizes don't match");
        assertThatThrownBy(() -> ds.provide(provider(" ", "a", null), null)).hasMessageContaining("queryString cannot be empty");
        assertThatThrownBy(() -> ds.provide(provider("GET a", " , ", null), null)).hasMessageContaining("variable name");
        assertThatThrownBy(() -> ds.provide(null, null)).hasMessageContaining("queryString cannot be empty");
        ds.destroy();
        ds.destroy();
        assertThat(ds.getDbProvider()).isNull();
        assertThatThrownBy(() -> ds.provide(provider("GET a", "a", null), null)).hasMessageContaining("not initialised");
    }

    @Test
    void hooksWriteOnlyWithAllowWrites() {
        MiniRedis r = seeded();
        RedisTestDataSource ro = redis(r, "nodes=127.0.0.1");
        ro.init();
        assertThatThrownBy(() -> ro.execute("SET k v")).hasMessageContaining("allowWrites=true");
        RedisTestDataSource rw = redis(r, "nodes=127.0.0.1", "allowWrites=true");
        rw.init();
        assertThat(rw.execute("SET k :v", n -> Optional.of("bound value"))).isTrue();
        assertThat(r.exec(List.of("GET", "k"))).isEqualTo("bound value".getBytes(StandardCharsets.UTF_8));
        assertThat(rw.execute("DEL k")).isTrue();
        assertThatThrownBy(() -> rw.execute(" ")).hasMessageContaining("queryString cannot be empty");
        assertThatThrownBy(() -> rw.execute(null)).hasMessageContaining("queryString cannot be empty");
    }

    @Test
    void cassandraProvidersAndHooks() {
        CassandraDbProviderTest.FakeCql fake = new CassandraDbProviderTest.FakeCql();
        fake.columns = List.of("id", "status");
        fake.rows = List.of(List.of(1, "NEW"), List.of(2, "PAID"));
        fake.types = List.of("text");
        CassandraTestDataSource ds = ds(new CassandraTestDataSource(), "contactPoints=10.0.0.1", "datacenter=dc1", "user=app", "password=" + PASSWORD);
        ds.setProviderFactory(cfg -> new CassandraDbProvider(c -> fake));
        ds.init();
        // variables that aren't column names map by position, as the SQL data source does
        assertThat(ds.provide(provider("select id, status from orders where customer = :c", "orderId,orderStatus", null), null, n -> Optional.of("acme")))
                .containsExactly(Map.of("orderId", "1", "orderStatus", "NEW"), Map.of("orderId", "2", "orderStatus", "PAID"));
        assertThat(fake.requests.get(0).cql).isEqualTo("select id, status from orders where customer = ?");
        assertThat(fake.requests.get(0).values).containsExactly("acme");
        assertThat(fake.requests.get(0).consistency).isEqualTo("LOCAL_ONE");
        assertThat(ds.provide(provider("select id, status from orders", "status", null), null)).containsExactly(Map.of("status", "NEW"), Map.of("status", "PAID"));
        assertThat(ds.execute("insert into orders (id) values (3)")).isTrue();
        assertThat(fake.requests.get(2).consistency).isEqualTo("LOCAL_QUORUM");
        assertThatThrownBy(() -> ds.provide(provider("delete from orders where id = 1", "x", null), null)).hasMessageContaining("single SELECT");
    }

    @Test
    void defaultProviderComesFromTheSpiAndTalksToARealServer() throws Exception {
        try (MiniRedis r = seeded()) {
            int port = r.serve();
            RedisTestDataSource ds = ds(new RedisTestDataSource(), "nodes=redis://127.0.0.1:" + port);
            ds.init();   // DbProviders.create("redis") → Jedis from the class path
            assertThat(ds.provide(provider("HGET user:1 status", "s", null), null)).containsExactly(Map.of("s", "ACTIVE"));
            ds.destroy();
        }
    }

    @Test
    void driverPathAddsJarsForLauncherRuns(@TempDir Path dir) throws Exception {
        Path jedisJar = Path.of(Class.forName("redis.clients.jedis.UnifiedJedis").getProtectionDomain().getCodeSource().getLocation().toURI());
        RedisTestDataSource ds = ds(new RedisTestDataSource(), "nodes=h", "driverPath=" + jedisJar);
        DbConfig cfg = ds.config(ds.parseArgs(ds.getArgs()));
        assertThat(cfg.options()).doesNotContainKey("driverPath");
        assertThat(cfg.classLoader()).isInstanceOf(java.net.URLClassLoader.class);
        assertThat(((java.net.URLClassLoader) cfg.classLoader()).getName()).isEqualTo("gatf-redis-driver");
        assertThat(((java.net.URLClassLoader) cfg.classLoader()).getURLs()).containsExactly(jedisJar.toUri().toURL());
        ds.destroy();   // closes the driver loader
        Files.copy(jedisJar, dir.resolve("jedis.jar"));
        Files.write(dir.resolve("notes.txt"), new byte[0]);
        RedisTestDataSource folder = ds(new RedisTestDataSource(), "nodes=h", "driverPath=" + dir);
        assertThat(((java.net.URLClassLoader) folder.config(folder.parseArgs(folder.getArgs())).classLoader()).getURLs()).hasSize(1);
        Path empty = Files.createDirectory(dir.resolve("empty"));
        RedisTestDataSource none = ds(new RedisTestDataSource(), "nodes=h", "driverPath=" + empty);
        assertThatThrownBy(() -> none.config(none.parseArgs(none.getArgs()))).hasMessageContaining("has no jar");
        RedisTestDataSource missing = ds(new RedisTestDataSource(), "nodes=h", "driverPath=" + dir.resolve("nope.jar"));
        assertThatThrownBy(() -> missing.config(missing.parseArgs(missing.getArgs()))).hasMessageContaining("has no jar");
    }

    @Test
    void noPasswordInLogsOrReports() throws Exception {
        String report = "";
        String logs;
        try (SQLDatabaseTestDataSourceTest.LogCapture cap = new SQLDatabaseTestDataSourceTest.LogCapture();
                MiniRedis r = seeded()) {
            r.user = "app";
            r.password = "not-" + PASSWORD;   // wrong on purpose: the server's error echoes what it got
            int port = r.serve();
            RedisTestDataSource ds = ds(new RedisTestDataSource(), "nodes=127.0.0.1:" + port, "user=app", "password=" + PASSWORD,
                    "allowWrites=true");
            try {
                ds.init();   // the connection check (PING) fails on the wrong password
            } catch (AssertionError e) {
                report += ExceptionUtils.getStackTrace(e);
            }
            r.password = PASSWORD;
            r.exec(List.of("SET", PASSWORD, "v"));
            ds.init();
            try {
                ds.provide(provider("HGET :k f", "g", null), null, n -> Optional.of(PASSWORD));   // WRONGTYPE, key bound
            } catch (AssertionError e) {
                report += ExceptionUtils.getStackTrace(e);
            }
            ds.destroy();
            CassandraTestDataSource c = ds(new CassandraTestDataSource(), "contactPoints=10.0.0.1", "datacenter=dc1", "user=app",
                    "password=" + PASSWORD);
            c.setProviderFactory(cfg -> new CassandraDbProvider(x -> { throw new IllegalStateException("auth failed for app:" + PASSWORD); }));
            try {
                c.init();
            } catch (AssertionError e) {
                report += ExceptionUtils.getStackTrace(e);
            }
            logs = cap.out.toString();
        }
        assertThat(report).contains("WRONGPASS").contains("WRONGTYPE").contains("Connection to Cassandra store").doesNotContain(PASSWORD);
        assertThat(logs).contains("RedisTestDataSource configuration").contains("password=****").doesNotContain(PASSWORD);
    }
}
