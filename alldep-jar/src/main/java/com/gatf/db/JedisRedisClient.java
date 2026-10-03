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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocketFactory;

/**
 * Δ199: {@link RedisClient} over Jedis 5 ({@code redis.clients:jedis}) found on the project class path, by
 * reflection: {@code JedisPooled} (standalone), {@code JedisSentineled} (sentinel) or {@code JedisCluster} (cluster),
 * all {@code UnifiedJedis}. Commands go through {@code UnifiedJedis.sendCommand(sampleKey, command, args...)}, so
 * cluster mode routes by the first argument (the key).
 */
final class JedisRedisClient implements RedisClient {

    static final String ARTIFACT = "redis.clients:jedis (5.x)";
    private static final String PKG = "redis.clients.jedis.";

    private final Object jedis;
    private final Class<?> unified;
    private final Class<?> protocolCommand;
    private final Class<?> command;

    private JedisRedisClient(ClassLoader cl, Object jedis) {
        this.jedis = jedis;
        this.unified = Reflect.type(cl, PKG + "UnifiedJedis", ARTIFACT);
        this.protocolCommand = Reflect.type(cl, PKG + "commands.ProtocolCommand", ARTIFACT);
        this.command = Reflect.type(cl, PKG + "Protocol$Command", ARTIFACT);
    }

    static RedisClient open(DbConfig cfg) {
        RedisDbProvider.Settings s = RedisDbProvider.settings(cfg);
        ClassLoader cl = cfg.classLoader() != null ? cfg.classLoader() : Thread.currentThread().getContextClassLoader();
        Class<?> hostAndPort = Reflect.type(cl, PKG + "HostAndPort", ARTIFACT);
        Class<?> clientConfig = Reflect.type(cl, PKG + "JedisClientConfig", ARTIFACT);
        Object nodeCfg = clientConfig(cl, cfg, s, cfg.user(), cfg.password(), s.mode.equals("cluster") ? -1 : s.db, s.tls);
        Set<Object> nodes = new LinkedHashSet<>();
        for (String[] hp : s.nodes) {
            nodes.add(Reflect.construct(hostAndPort, new Class<?>[] {String.class, int.class}, hp[0], Integer.parseInt(hp[1])));
        }
        Object j;
        switch (s.mode) {
            case "cluster":
                j = Reflect.construct(Reflect.type(cl, PKG + "JedisCluster", ARTIFACT), new Class<?>[] {Set.class, clientConfig}, nodes, nodeCfg);
                break;
            case "sentinel":
                Object sentinelCfg = clientConfig(cl, cfg, s, cfg.option("sentinelUser", null), cfg.option("sentinelPassword", null), -1, s.sentinelTls);
                j = Reflect.construct(Reflect.type(cl, PKG + "JedisSentineled", ARTIFACT),
                        new Class<?>[] {String.class, clientConfig, Set.class, clientConfig}, s.master, nodeCfg, nodes, sentinelCfg);
                break;
            default:
                j = Reflect.construct(Reflect.type(cl, PKG + "JedisPooled", ARTIFACT),
                        new Class<?>[] {hostAndPort, clientConfig}, nodes.iterator().next(), nodeCfg);
        }
        return new JedisRedisClient(cl, j);
    }

    /** A {@code DefaultJedisClientConfig} with credentials, db ({@code -1}: leave unset), timeouts and TLS (host name checked). */
    static Object clientConfig(ClassLoader cl, DbConfig cfg, RedisDbProvider.Settings s, String user, String password, int db, boolean tls) {
        Class<?> builderType = Reflect.type(cl, PKG + "DefaultJedisClientConfig$Builder", ARTIFACT);
        Object b = Reflect.call(Reflect.type(cl, PKG + "DefaultJedisClientConfig", ARTIFACT), null, "builder");
        b = Reflect.call(builderType, b, "connectionTimeoutMillis", new Class<?>[] {int.class}, s.timeoutMs);
        b = Reflect.call(builderType, b, "socketTimeoutMillis", new Class<?>[] {int.class}, s.timeoutMs);
        b = Reflect.call(builderType, b, "clientName", new Class<?>[] {String.class}, "gatf");
        if (user != null && !user.isEmpty()) b = Reflect.call(builderType, b, "user", new Class<?>[] {String.class}, user);
        if (password != null && !password.isEmpty()) b = Reflect.call(builderType, b, "password", new Class<?>[] {String.class}, password);
        if (db > 0) b = Reflect.call(builderType, b, "database", new Class<?>[] {int.class}, db);
        if (tls) {
            b = Reflect.call(builderType, b, "ssl", new Class<?>[] {boolean.class}, true);
            b = Reflect.call(builderType, b, "sslSocketFactory", new Class<?>[] {SSLSocketFactory.class},
                    StoreTls.context(cfg).getSocketFactory());
            if (StoreTls.hostnameValidation(cfg)) {
                // Jedis checks the certificate's host name only when asked to
                SSLParameters params = new SSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                b = Reflect.call(builderType, b, "sslParameters", new Class<?>[] {SSLParameters.class}, params);
            }
        }
        return Reflect.call(builderType, b, "build");
    }

    @Override
    public Object call(String name, List<String> args) {
        Object cmd = Reflect.enumValue(command, name, "Redis command");
        String[] a = args.toArray(new String[0]);
        if (a.length == 0) {
            return Reflect.call(unified, jedis, "sendCommand", new Class<?>[] {protocolCommand, String[].class}, cmd, a);
        }
        return Reflect.call(unified, jedis, "sendCommand", new Class<?>[] {String.class, protocolCommand, String[].class}, a[0], cmd, a);
    }

    @Override
    public void close() {
        Reflect.call(unified, jedis, "close");
    }
}
