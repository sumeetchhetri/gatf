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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Δ184: one data source's connection settings, immutable. {@link #toString()} is masked; the password is only
 * reachable through {@link #password()} and is registered with {@link DbMask} on {@link Builder#build()}.
 *
 * <p>Store-specific settings go in {@link #options()} (Mongo: {@code database}); Tier 5 providers add theirs there
 * (Cassandra: {@code datacenter}, {@code keyspace}, {@code consistency}; Redis: {@code db}), so this class doesn't grow.
 */
public final class DbConfig {

    private final String name;
    private final String url;
    private final String driverClass;
    private final String user;
    private final String password;
    private final int poolSize;
    private final long maxWaitMs;
    private final int queryTimeoutSec;
    private final int validationTimeoutSec;
    private final Map<String, String> options;
    private final ClassLoader classLoader;

    private DbConfig(Builder b) {
        this.name = b.name;
        this.url = b.url;
        this.driverClass = b.driverClass;
        this.user = b.user;
        this.password = b.password;
        this.poolSize = Math.max(1, b.poolSize);
        this.maxWaitMs = Math.max(0, b.maxWaitMs);
        this.queryTimeoutSec = Math.max(0, b.queryTimeoutSec);
        this.validationTimeoutSec = Math.max(0, b.validationTimeoutSec);
        this.options = Collections.unmodifiableMap(new LinkedHashMap<>(b.options));
        this.classLoader = b.classLoader;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    /** Data-source name from the config ({@code dataSourceName}). */
    public String name() { return name; }

    /** Connection URL/address; may contain credentials, so log {@link #maskedUrl()} instead. */
    public String url() { return url; }

    public String maskedUrl() { return DbMask.mask(url); }

    /** JDBC driver class, or null when the provider doesn't need one. */
    public String driverClass() { return driverClass; }

    public String user() { return user; }

    /** The password. Never log it; it is already registered with {@link DbMask}. */
    public String password() { return password; }

    /** Connections kept open (JDBC) or the client's max pool size (Mongo). At least 1. */
    public int poolSize() { return poolSize; }

    /** How long a checkout waits for a free pooled connection before opening a temporary one (0 = don't wait). */
    public long maxWaitMs() { return maxWaitMs; }

    /** Default per-statement timeout in seconds; 0 leaves the driver's default (none). */
    public int queryTimeoutSec() { return queryTimeoutSec; }

    /** Timeout for {@code Connection.isValid} on checkout; 0 skips validation. */
    public int validationTimeoutSec() { return validationTimeoutSec; }

    public Map<String, String> options() { return options; }

    public String option(String key, String dflt) {
        String v = options.get(key);
        return v == null || v.isEmpty() ? dflt : v;
    }

    /** Class loader for drivers (the project's), or null for the context loader. */
    public ClassLoader classLoader() { return classLoader; }

    @Override
    public String toString() {
        return "DbConfig[" + name + " " + maskedUrl() + (user != null ? " user=" + user : "")
                + (password != null && !password.isEmpty() ? " password=" + DbMask.MASK : "")
                + " pool=" + poolSize + " maxWaitMs=" + maxWaitMs + " queryTimeoutSec=" + queryTimeoutSec + "]";
    }

    public static final class Builder {
        private final String name;
        private String url;
        private String driverClass;
        private String user;
        private String password;
        private int poolSize = 1;
        private long maxWaitMs = 1000;
        private int queryTimeoutSec = 0;
        private int validationTimeoutSec = 2;
        private final Map<String, String> options = new LinkedHashMap<>();
        private ClassLoader classLoader;

        private Builder(String name) {
            this.name = name;
        }

        public Builder url(String v) { this.url = v; return this; }
        public Builder driverClass(String v) { this.driverClass = v; return this; }
        public Builder user(String v) { this.user = v; return this; }
        public Builder password(String v) { this.password = v; return this; }
        public Builder poolSize(int v) { this.poolSize = v; return this; }
        public Builder maxWaitMs(long v) { this.maxWaitMs = v; return this; }
        public Builder queryTimeoutSec(int v) { this.queryTimeoutSec = v; return this; }
        public Builder validationTimeoutSec(int v) { this.validationTimeoutSec = v; return this; }
        public Builder option(String k, String v) { if (k != null && v != null) options.put(k, v); return this; }
        public Builder classLoader(ClassLoader v) { this.classLoader = v; return this; }

        public DbConfig build() {
            if (url == null || url.trim().isEmpty()) {
                throw new DbException("Data source " + name + ": url cannot be empty");
            }
            DbMask.register(password);
            return new DbConfig(this);
        }
    }
}
