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

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Locale;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Δ199: TLS for the Cassandra and Redis providers, from data-source options:
 * {@code tls=true}; {@code truststore} / {@code truststorePassword} / {@code truststoreType} for a private CA;
 * {@code keystore} / {@code keystorePassword} / {@code keystoreType} for client certificates (mTLS). Without a
 * trust store the JVM's default trust applies. The server certificate must match the host name unless
 * {@code hostnameValidation=false} (an IP-only test cluster, say). Store passwords are registered with {@link DbMask}.
 */
final class StoreTls {

    private StoreTls() {
    }

    /** Hostname validation of the server certificate: on unless {@code hostnameValidation=false}. */
    static boolean hostnameValidation(DbConfig cfg) {
        return !"false".equalsIgnoreCase(cfg.option("hostnameValidation", "true").trim());
    }

    static boolean enabled(DbConfig cfg) {
        return Boolean.parseBoolean(cfg.option("tls", "false").trim());
    }

    /** The SSL context for {@code cfg}; only call it when {@link #enabled} is true. */
    static SSLContext context(DbConfig cfg) {
        String ts = cfg.option("truststore", null);
        String ks = cfg.option("keystore", null);
        try {
            if (ts == null && ks == null) return SSLContext.getDefault();
            TrustManagerFactory tmf = null;
            if (ts != null) {
                KeyStore store = load(ts, cfg.option("truststorePassword", null), cfg.option("truststoreType", null));
                tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(store);
            }
            KeyManagerFactory kmf = null;
            if (ks != null) {
                String pw = cfg.option("keystorePassword", null);
                KeyStore store = load(ks, pw, cfg.option("keystoreType", null));
                kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(store, pw == null ? new char[0] : pw.toCharArray());
            }
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf == null ? null : kmf.getKeyManagers(), tmf == null ? null : tmf.getTrustManagers(), null);
            return ctx;
        } catch (DbException e) {
            throw e;
        } catch (Exception e) {
            throw new DbException("TLS setup for data source " + cfg.name() + " failed", e);
        }
    }

    private static KeyStore load(String file, String password, String type) throws Exception {
        DbMask.register(password);
        Path p = Path.of(file);
        if (!Files.isReadable(p)) throw new DbException("TLS store " + p + " is not readable");
        String t = type != null ? type : file.toLowerCase(Locale.ROOT).endsWith(".jks") ? "JKS" : "PKCS12";
        KeyStore store = KeyStore.getInstance(t);
        try (InputStream in = Files.newInputStream(p)) {
            store.load(in, password == null ? null : password.toCharArray());
        }
        return store;
    }
}
