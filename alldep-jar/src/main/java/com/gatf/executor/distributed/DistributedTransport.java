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
package com.gatf.executor.distributed;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocketFactory;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

/**
 * Optional, default-disabled hardening for the distributed coordinator&lt;-&gt;node socket. All three
 * knobs are system properties and are OFF unless set, so existing setups are byte-for-byte unchanged:
 *
 * <pre>
 *   -Dgatf.dist.tls=true         wrap the socket in TLS. Uses the standard javax.net.ssl.* keystore
 *                                (node/server side) and truststore (coordinator/client side); point
 *                                them at your keys with -Djavax.net.ssl.keyStore / .trustStore etc.
 *   -Dgatf.dist.secret=<secret>  require a shared-secret handshake before the protocol runs. The
 *                                coordinator sends it on connect; the node verifies it (constant-time)
 *                                and drops the connection on mismatch.
 *   -Dgatf.dist.bind=<address>   bind the node's listener to one address (e.g. 127.0.0.1 or a specific
 *                                NIC). Default: all interfaces (the pre-existing behaviour).
 * </pre>
 *
 * Set the SAME flags on the coordinator and on every node — the secret handshake and TLS must match on
 * both ends or the connection is refused. Note: a secret without TLS is sent in the clear, so enable
 * both together for real protection.
 *
 * Δ196 adds file-based variants, so a secret never has to be on a command line (elastic workers get them as mounted
 * files): {@code -Dgatf.dist.secretFile=<path>} (first line of the file; {@code gatf.dist.secret} wins when both are
 * set) and, for the node's TLS listener, {@code -Dgatf.dist.keyStore=<path>}, {@code -Dgatf.dist.keyStoreType}
 * (default PKCS12) and {@code -Dgatf.dist.keyStorePasswordFile=<path>} instead of the javax.net.ssl keystore properties.
 */
public class DistributedTransport {

    /**
     * Wire protocol version; bump when the coordinator<->node framing/payload changes incompatibly.
     * 2 (H8, Δ162): a Selenium result carries trace references and is followed by the trace frames
     * ({@link DistributedTraces}). A node accepts {@link #MIN_PROTOCOL_VERSION}..{@link #PROTOCOL_VERSION} and answers
     * in the version it was spoken to; a coordinator whose v2 handshake is refused (a v1 node drops it) retries once
     * with v1, without traces.
     */
    public static final int PROTOCOL_VERSION = 2;

    /** Oldest version a node still serves. */
    public static final int MIN_PROTOCOL_VERSION = 1;

    public static boolean tls() {
        return Boolean.getBoolean("gatf.dist.tls");
    }

    /** Δ196: a coordinator-side secret for the current elastic run(s) when none is configured; see {@link #setRunSecret}. */
    private static volatile String runSecret;

    public static String secret() {
        String c = configuredSecret();
        return c != null ? c : runSecret;
    }

    /** Δ196: the secret set by {@code gatf.dist.secret} or {@code gatf.dist.secretFile} (null when neither is set). */
    public static String configuredSecret() {
        String s = System.getProperty("gatf.dist.secret");
        if (s != null && !s.isEmpty()) {
            return s;
        }
        return firstLine(System.getProperty("gatf.dist.secretFile"));
    }

    /**
     * Δ196: the coordinator's secret for elastic workers it starts itself when no secret is configured (null clears it).
     * Never overrides a configured secret.
     */
    public static void setRunSecret(String s) {
        runSecret = (s != null && !s.isEmpty()) ? s : null;
    }

    /**
     * Δ196: {@code gatf.dist.secretFile} is set but gives no secret (missing, unreadable or empty) and no
     * {@code gatf.dist.secret} overrides it. A node then fails closed: it refuses to listen and refuses every handshake.
     */
    static boolean secretFileBroken() {
        String p = System.getProperty("gatf.dist.secretFile");
        String s = System.getProperty("gatf.dist.secret");
        return p != null && !p.isEmpty() && (s == null || s.isEmpty()) && firstLine(p) == null;
    }

    /** First line of a file (trailing CR/LF stripped), or null when the path is unset, unreadable or the line is empty. */
    static String firstLine(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        try (java.io.BufferedReader r = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of(path), StandardCharsets.UTF_8)) {
            String l = r.readLine();
            return (l != null && !l.isEmpty()) ? l : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String bindAddr() {
        String s = System.getProperty("gatf.dist.bind");
        return (s != null && !s.isEmpty()) ? s : null;
    }

    /** Node side: build the (optionally TLS, optionally bound) listener socket. */
    public static ServerSocket serverSocket(int port) throws IOException {
        if (secretFileBroken()) {   // Δ196: never listen unauthenticated because the secret file is missing
            throw new IOException("gatf.dist.secretFile is set but missing, unreadable or empty: refusing to listen without the shared secret");
        }
        String bind = bindAddr();
        InetAddress addr = bind != null ? InetAddress.getByName(bind) : null; // null = all interfaces
        if (tls()) {
            SSLServerSocketFactory f = keyStoreServerFactory();   // Δ196: file-based keystore password
            if (f == null) f = (SSLServerSocketFactory) SSLServerSocketFactory.getDefault();
            return addr != null ? f.createServerSocket(port, 50, addr) : f.createServerSocket(port);
        }
        return addr != null ? new ServerSocket(port, 50, addr) : new ServerSocket(port);
    }

    /**
     * Δ196: a TLS server factory from {@code gatf.dist.keyStore} + {@code gatf.dist.keyStorePasswordFile}, or null when
     * {@code gatf.dist.keyStore} is unset (the javax.net.ssl defaults then apply, as before).
     */
    static SSLServerSocketFactory keyStoreServerFactory() throws IOException {
        String ks = System.getProperty("gatf.dist.keyStore");
        if (ks == null || ks.isEmpty()) {
            return null;
        }
        String pass = firstLine(System.getProperty("gatf.dist.keyStorePasswordFile"));
        char[] pw = pass != null ? pass.toCharArray() : new char[0];
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(java.nio.file.Path.of(ks))) {
            java.security.KeyStore store = java.security.KeyStore.getInstance(System.getProperty("gatf.dist.keyStoreType", "PKCS12"));
            store.load(in, pw);
            javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(store, pw);
            javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            return ctx.getServerSocketFactory();
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("cannot load gatf.dist.keyStore: " + e.getMessage(), e);
        } finally {
            java.util.Arrays.fill(pw, '\0');
        }
    }

    /** Coordinator side: connect to a node (optionally over TLS). */
    public static Socket clientSocket(String host, int port) throws IOException {
        if (tls()) {
            return SSLSocketFactory.getDefault().createSocket(host, port);
        }
        return new Socket(host, port);
    }

    /**
     * Coordinator side: before the protocol runs, present the shared secret (if configured) and always
     * stamp the protocol version, so a version-mismatched node is refused cleanly instead of failing
     * mid-deserialization.
     */
    public static void clientHandshake(Output out) {
        clientHandshake(out, PROTOCOL_VERSION);
    }

    /** Coordinator side: the handshake, stamping {@code version} (the v1 fallback for older nodes). */
    public static void clientHandshake(Output out, int version) {
        String sec = secret();
        if (sec != null) {
            out.writeString(sec);
        }
        out.writeInt(version);
        out.flush();
    }

    /**
     * Node side: verify the shared secret (if configured) and the protocol-version stamp before the
     * protocol runs. Returns false (caller drops the socket) on secret mismatch, version mismatch, or a
     * truncated handshake.
     */
    public static boolean serverHandshake(Input in) {
        return serverHandshakeVersion(in) != 0;
    }

    /**
     * Node side: as {@link #serverHandshake}, returning the coordinator's protocol version
     * ({@link #MIN_PROTOCOL_VERSION}..{@link #PROTOCOL_VERSION}), or 0 to drop the connection.
     */
    public static int serverHandshakeVersion(Input in) {
        try {
            if (secretFileBroken()) {   // Δ196: fail closed
                return 0;
            }
            String sec = secret();
            if (sec != null && !constantTimeEquals(sec, in.readString())) {
                return 0;
            }
            int v = in.readInt();
            return v >= MIN_PROTOCOL_VERSION && v <= PROTOCOL_VERSION ? v : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) {
            return false;
        }
        int r = 0;
        for (int i = 0; i < x.length; i++) {
            r |= x[i] ^ y[i];
        }
        return r == 0;
    }
}
