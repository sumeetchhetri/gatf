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

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Δ200: the argument list of {@code com.gatf.executor.dataprovider.StoreTestDataSource}, a data source for any
 * {@link DbProvider} kind:
 * <pre>
 * args[0]  kind       elasticsearch | opensearch | clickhouse | dynamodb | neo4j | (any registered kind)
 * args[1]  url        the store's base URL
 * args[2]  user       optional ("" for none)
 * args[3]  password   optional ("" for none); a ${secret:...} reference is resolved before it gets here
 * args[4+] key=value  options: database, region, apiKey, sessionToken, allowWrites, queryTimeoutSec,
 *                     connectTimeoutSec, setting.&lt;name&gt; (ClickHouse), driverClass (jdbc), ...
 * </pre>
 * Pure, so it is unit-tested without a run context.
 */
public final class StoreArgs {

    private static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_.\\-]*");

    private StoreArgs() {
    }

    public static String kind(String[] args) {
        if (args == null || args.length < 2 || args[0] == null || args[0].trim().isEmpty()) {
            throw new DbException("A store data source needs at least 2 arguments: kind and url");
        }
        return args[0].trim().toLowerCase(Locale.ROOT);
    }

    public static DbConfig config(String name, String[] args, int poolSize, long maxWaitMs, ClassLoader cl) {
        kind(args);
        if (args[1] == null || args[1].trim().isEmpty()) throw new DbException("Data source " + name + ": url cannot be empty");
        DbConfig.Builder b = DbConfig.builder(name).url(args[1].trim()).poolSize(poolSize).maxWaitMs(maxWaitMs).classLoader(cl);
        if (args.length > 2 && args[2] != null && !args[2].trim().isEmpty()) b.user(args[2].trim());
        if (args.length > 3 && args[3] != null && !args[3].isEmpty()) b.password(args[3]);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 4; i < args.length; i++) {
            String a = args[i];
            if (a == null || a.trim().isEmpty()) continue;
            int eq = a.indexOf('=');
            String k = eq < 0 ? a.trim() : a.substring(0, eq).trim();
            if (eq < 0 || !KEY.matcher(k).matches()) {
                throw new DbException("Data source " + name + ": argument " + (i + 1) + " must be key=value (got "
                        + (eq < 0 ? "no '='" : "key '" + DbMask.mask(k) + "'") + ")");
            }
            if (!seen.add(k)) throw new DbException("Data source " + name + ": option " + k + " is set twice");
            String v = a.substring(eq + 1).trim();
            if (HttpDbProvider.SECRET_OPTIONS.contains(k)) {
                DbMask.register(v);
                com.gatf.secret.Redactor.register(v);
            }
            switch (k) {
                case "queryTimeoutSec": b.queryTimeoutSec(number(name, k, v)); break;
                case "driverClass": b.driverClass(v); break;
                default: b.option(k, v);
            }
        }
        return b.build();
    }

    private static int number(String name, String k, String v) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new DbException("Data source " + name + ": option " + k + " must be a number");
        }
    }

    /** One masked line for the start-up log: kind, URL, user, option keys (secret values never shown). */
    public static String describe(String kind, DbConfig cfg) {
        StringBuilder s = new StringBuilder(kind).append(' ').append(cfg.name()).append(' ').append(HttpDbProvider.safeUrl(cfg.url()));
        if (cfg.user() != null) s.append(" user=").append(cfg.user());
        if (cfg.password() != null && !cfg.password().isEmpty()) s.append(" password=").append(DbMask.MASK);
        for (Map.Entry<String, String> e : cfg.options().entrySet()) {
            boolean secret = HttpDbProvider.SECRET_OPTIONS.contains(e.getKey());
            s.append(' ').append(e.getKey()).append('=').append(secret ? DbMask.MASK : DbMask.mask(e.getValue()));
        }
        return s.toString();
    }
}
