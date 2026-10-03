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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ199 R2: the reflective Jedis adapter with the <b>real</b> Jedis 5 client (a test-scope dependency) talking RESP2
 * to {@link MiniRedis} on a loopback port: ACL AUTH, SELECT, every read shape, an error reply, close.
 */
class JedisRedisClientTest {

    @Test
    void realJedisAgainstALoopbackServer() throws Exception {
        try (MiniRedis r = RedisDbProviderTest.seeded()) {
            r.user = "app";
            r.password = RedisDbProviderTest.PASSWORD;
            int port = r.serve();
            r.received.clear();
            RedisDbProvider p = new RedisDbProvider();   // the default factory: JedisRedisClient.open
            p.open(RedisDbProviderTest.cfg("redis://127.0.0.1:" + port + "/2", "allowWrites", "true"));
            assertThat(p.query(DbQuery.of("HGET user:1 status").build()).rows()).containsExactly(Map.of("value", "ACTIVE"));
            assertThat(r.received).anyMatch(c -> c.equals(List.of("AUTH", "app", RedisDbProviderTest.PASSWORD)));
            assertThat(r.received).anyMatch(c -> c.equals(List.of("SELECT", "2")));
            assertThat(p.query(DbQuery.of("HGETALL user:1").build()).rows()).containsExactly(Map.of("status", "ACTIVE", "name", "Ada"));
            assertThat(p.query(DbQuery.of("SMEMBERS tags").build()).rows()).extracting(m -> m.get("value")).containsExactly("x", "y", "z");
            assertThat(p.query(DbQuery.of("ZRANGE board 0 -1 WITHSCORES").build()).rows().get(0)).isEqualTo(Map.of("value", "bob", "score", "5"));
            assertThat(p.query(DbQuery.of("TTL greeting").build()).rows()).containsExactly(Map.of("value", 60L));
            assertThat(p.query(DbQuery.of("GET nokey").build()).size()).isZero();
            assertThat(p.execute(DbQuery.of("SET k :v").named(Map.of("v", "a value with spaces")).build())).isEqualTo(-1);
            assertThat(p.query(DbQuery.of("GET k").build()).rows()).containsExactly(Map.of("value", "a value with spaces"));
            assertThat(p.execute(DbQuery.of("DEL k").build())).isEqualTo(1);
            Throwable e = CassandraDbProviderTest.catchIt(() -> p.query(DbQuery.of("HGET greeting x").build()));
            assertThat(e).isInstanceOf(DbException.class).hasMessageContaining("WRONGTYPE");
            p.close();
            p.close();
        }
    }

    @Test
    void wrongPasswordFailsMasked() throws Exception {
        try (MiniRedis r = new MiniRedis()) {
            r.user = "app";
            r.password = "the-right-one";
            int port = r.serve();
            RedisDbProvider p = new RedisDbProvider();
            // Jedis pools lazily; open pings, so a wrong password fails the data source at start-up
            Throwable e = CassandraDbProviderTest.catchIt(() -> p.open(RedisDbProviderTest.cfg("127.0.0.1:" + port)));
            assertThat(e).isInstanceOf(DbException.class).hasMessageContaining("WRONGPASS")
                    .hasMessageNotContaining(RedisDbProviderTest.PASSWORD);
            p.close();
        }
    }

    @Test
    void clientConfigsForEveryMode() {
        ClassLoader cl = getClass().getClassLoader();
        DbConfig tls = RedisDbProviderTest.cfg("rediss://h", "db", "1");
        Object c = JedisRedisClient.clientConfig(cl, tls, RedisDbProvider.settings(tls), "u", "p", 1, true);
        assertThat(c.getClass().getName()).isEqualTo("redis.clients.jedis.DefaultJedisClientConfig");
        assertThat(c.toString()).doesNotContain(RedisDbProviderTest.PASSWORD);
        // cluster: the client discovers the slots on construction, so an unreachable seed fails at open
        DbConfig cluster = RedisDbProviderTest.cfg("127.0.0.1:1", "mode", "cluster", "timeoutMs", "200");
        assertThatThrownBy(() -> new RedisDbProvider().open(cluster)).isInstanceOf(DbException.class)
                .hasMessageContaining("Connection to Redis cache").hasMessageNotContaining(RedisDbProviderTest.PASSWORD);
        DbConfig sentinel = RedisDbProviderTest.cfg("127.0.0.1:1", "mode", "sentinel", "master", "m", "timeoutMs", "200",
                "sentinelUser", "s", "sentinelPassword", "sentinel-pw-77");
        Throwable e = CassandraDbProviderTest.catchIt(() -> new RedisDbProvider().open(sentinel));
        assertThat(e).isInstanceOf(DbException.class).hasMessageNotContaining("sentinel-pw-77").hasMessageNotContaining(RedisDbProviderTest.PASSWORD);
    }

    /** A TLS front for MiniRedis whose certificate names another host. */
    static int tlsProxy(Path store, int backend) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(store)) {
            ks.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        ServerSocket ss = ctx.getServerSocketFactory().createServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket c = ss.accept();
                    Socket b = new Socket(InetAddress.getLoopbackAddress(), backend);
                    pipe(c.getInputStream(), b.getOutputStream());
                    pipe(b.getInputStream(), c.getOutputStream());
                } catch (IOException e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    static void pipe(InputStream in, OutputStream out) {
        Thread t = new Thread(() -> {
            try {
                in.transferTo(out);
            } catch (IOException e) {
                // closed
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @Test
    void tlsChecksTheServerHostName(@TempDir Path dir) throws Exception {
        Path store = dir.resolve("evil.p12");
        Process k = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair",
                "-alias", "srv", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=evil.example.org", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start();
        k.getInputStream().readAllBytes();
        assertThat(k.waitFor()).isZero();
        try (MiniRedis r = new MiniRedis()) {
            r.exec(List.of("SET", "k", "v"));
            int port = tlsProxy(store, r.serve());
            DbConfig.Builder b = DbConfig.builder("tls").url("rediss://127.0.0.1:" + port).option("truststore", store.toString())
                    .option("truststorePassword", "changeit").option("timeoutMs", "2000");
            // trusted CA, wrong host name: refused
            assertThatThrownBy(() -> new RedisDbProvider().open(b.build())).isInstanceOf(DbException.class).hasMessageContaining("Connection to Redis tls");
            // explicitly switched off (an IP-only test cluster): accepted
            RedisDbProvider p = new RedisDbProvider();
            p.open(DbConfig.builder("tls").url("rediss://127.0.0.1:" + port).option("truststore", store.toString())
                    .option("truststorePassword", "changeit").option("hostnameValidation", "false").build());
            assertThat(p.query(DbQuery.of("GET k").build()).rows()).containsExactly(Map.of("value", "v"));
            p.close();
        }
    }

    @Test
    void unknownCommandAndMissingDriver() throws Exception {
        try (MiniRedis r = new MiniRedis()) {
            int port = r.serve();
            RedisClient c = JedisRedisClient.open(DbConfig.builder("x").url("127.0.0.1:" + port).build());
            assertThatThrownBy(() -> c.call("NOTACOMMAND", List.of())).isInstanceOf(DbException.class).hasMessageContaining("NOTACOMMAND");
            assertThat(c.call("PING", List.of())).isEqualTo("PONG".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            c.close();
        }
        try (URLClassLoader empty = new URLClassLoader(new URL[0], null)) {
            DbConfig cfg = DbConfig.builder("c").url("127.0.0.1").classLoader(empty).build();
            assertThatThrownBy(() -> new RedisDbProvider().open(cfg)).isInstanceOf(DbException.class)
                    .hasMessageContaining("redis.clients.jedis").hasMessageContaining("project class path");
        }
    }
}
