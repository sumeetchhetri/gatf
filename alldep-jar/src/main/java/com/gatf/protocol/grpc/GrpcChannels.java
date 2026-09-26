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
package com.gatf.protocol.grpc;

import java.io.File;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.util.InsecureTrustManagerFactory;

/**
 * Δ165: shared, long-lived channels, one per distinct address + TLS setup (a channel multiplexes every call to that
 * server over HTTP/2, like the shared HttpClient of the HTTP path). Idle channels drop their connection after a minute;
 * at most {@value #MAX} are kept, and all are shut down when the JVM exits. Callers {@link #acquire} a channel and
 * {@link Lease#close} it when the call ends; an evicted channel is shut down only once no call holds it.
 */
public final class GrpcChannels {

    static final int MAX = 32;

    private static final Map<Key, Holder> CHANNELS = new LinkedHashMap<>(16, 0.75f, true);

    /** A channel and the number of calls using it. Guarded by {@code CHANNELS}. */
    private static final class Holder {
        final ManagedChannel channel;
        int users;
        boolean retired;
        Holder(ManagedChannel channel) { this.channel = channel; }
    }

    /** A channel in use; close it when the call (and any reflection on it) is over. Closing twice is harmless. */
    public static final class Lease implements AutoCloseable {
        private final Holder holder;
        private boolean closed;
        Lease(Holder holder) { this.holder = holder; }
        public ManagedChannel channel() { return holder.channel; }
        @Override public void close() {
            synchronized (CHANNELS) {
                if (closed) return;
                closed = true;
                holder.users--;
                if (holder.retired && holder.users == 0) holder.channel.shutdown();
            }
        }
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(GrpcChannels::shutdownAll, "gatf-grpc-channels"));
    }

    private GrpcChannels() {}

    /** TLS material, already resolved to files. */
    public static final class Tls {
        final File caCert, clientCert, clientKey;
        final boolean insecure;
        public Tls(File caCert, File clientCert, File clientKey, boolean insecure) {
            this.caCert = caCert; this.clientCert = clientCert; this.clientKey = clientKey; this.insecure = insecure;
        }
    }

    private static final class Key {
        final String address, authority, ca, cert, key;
        final boolean tls, insecure;
        final long caStamp, certStamp, keyStamp;
        Key(GrpcTarget t, String authority, Tls tls) {
            this.address = t.authority();
            this.authority = authority;
            this.tls = t.tls;
            this.insecure = tls != null && tls.insecure;
            this.ca = path(tls == null ? null : tls.caCert);
            this.cert = path(tls == null ? null : tls.clientCert);
            this.key = path(tls == null ? null : tls.clientKey);
            this.caStamp = stamp(tls == null ? null : tls.caCert);
            this.certStamp = stamp(tls == null ? null : tls.clientCert);
            this.keyStamp = stamp(tls == null ? null : tls.clientKey);
        }
        private static String path(File f) { return f == null ? null : f.getAbsolutePath(); }
        private static long stamp(File f) { return f == null ? 0 : f.lastModified(); }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return address.equals(k.address) && Objects.equals(authority, k.authority) && tls == k.tls && insecure == k.insecure
                    && Objects.equals(ca, k.ca) && Objects.equals(cert, k.cert) && Objects.equals(key, k.key)
                    && caStamp == k.caStamp && certStamp == k.certStamp && keyStamp == k.keyStamp;
        }
        @Override public int hashCode() { return Objects.hash(address, authority, tls, insecure, ca, cert, key); }
    }

    public static Lease acquire(GrpcTarget target, String authority, Tls tls) throws Exception {
        Key k = new Key(target, blankToNull(authority), tls);
        synchronized (CHANNELS) {
            Holder h = CHANNELS.get(k);
            if (h == null || h.channel.isShutdown()) {
                h = new Holder(build(target, k.authority, tls));
                CHANNELS.put(k, h);
                if (CHANNELS.size() > MAX) {
                    Iterator<Map.Entry<Key, Holder>> it = CHANNELS.entrySet().iterator();
                    Holder eldest = it.next().getValue();
                    it.remove();
                    eldest.retired = true;
                    if (eldest.users == 0) eldest.channel.shutdown();
                }
            }
            h.users++;
            return new Lease(h);
        }
    }

    static ManagedChannel build(GrpcTarget target, String authority, Tls tls) throws Exception {
        NettyChannelBuilder b = NettyChannelBuilder.forAddress(target.host, target.port)
                .idleTimeout(60, TimeUnit.SECONDS)
                .userAgent("gatf");
        if (authority != null) b.overrideAuthority(authority);
        if (target.tls) {
            SslContextBuilder ssl = GrpcSslContexts.forClient();
            if (tls != null && tls.insecure) ssl.trustManager(InsecureTrustManagerFactory.INSTANCE);
            else if (tls != null && tls.caCert != null) ssl.trustManager(tls.caCert);
            if (tls != null && tls.clientCert != null) ssl.keyManager(tls.clientCert, tls.clientKey);
            b.useTransportSecurity().sslContext(ssl.build());
        } else {
            b.usePlaintext();
        }
        return b.build();
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    static int size() {
        synchronized (CHANNELS) { return CHANNELS.size(); }
    }

    public static void shutdownAll() {
        synchronized (CHANNELS) {
            for (Holder h : CHANNELS.values()) h.channel.shutdownNow();
            CHANNELS.clear();
        }
    }
}
