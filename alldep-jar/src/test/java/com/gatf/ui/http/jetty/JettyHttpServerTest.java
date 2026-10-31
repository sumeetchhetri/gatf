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
package com.gatf.ui.http.jetty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.ui.http.GatfHttpHandler;
import com.gatf.ui.http.GatfHttpServer;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfServerOptions;
import com.gatf.ui.http.GatfWebSocket;
import com.gatf.ui.http.GatfWebSocketHandler;
import com.gatf.ui.http.HttpStatus;
import com.gatf.ui.http.Method;

/**
 * Δ220: the Jetty adapter on real sockets: HTTP/2 (h2c, and h2 by ALPN over TLS), WebSocket, event streams (flush,
 * suspend/resume, a client that goes away), large bodies, many clients, slow clients, Upgrade handling, error pages, the
 * buffered response rules, and start/stop without leaking the port.
 */
class JettyHttpServerTest {

    @TempDir Path dir;
    GatfHttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.shutdownNow();
    }

    GatfHttpServer start(GatfHttpHandler h) throws Exception {
        server = GatfHttpServer.create("127.0.0.1", 0);
        server.addHttpHandler(h, "/t");
        server.start();
        return server;
    }

    String url(String p) {
        return server.getScheme() + "://127.0.0.1:" + server.getPort() + p;
    }

    static final GatfHttpHandler HELLO = (rq, rs) -> {
        byte[] b = ("hello " + rq.getMethod() + " " + rq.getParameter("p")).getBytes(StandardCharsets.UTF_8);
        rs.setContentType("text/plain; charset=utf-8");
        rs.setContentLength(b.length);
        rs.getOutputStream().write(b);
    };

    // ---- HTTP/2 ----

    @Test
    void jdkClientGetsHttp2OverH2cAndBodiesStillWork() throws Exception {
        start(HELLO);
        HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(url("/t?p=%C3%A9"))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertEquals(HttpClient.Version.HTTP_2, r.version());
        assertEquals("hello GET é", r.body());
        for (int i = 0; i < 3; i++) {   // POST with a body: no upgrade on that request, and the client keeps working
            HttpResponse<String> p = c.send(HttpRequest.newBuilder(URI.create(url("/t?p=" + i)))
                    .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, p.statusCode());
            assertEquals("hello POST " + i, p.body());
        }
        HttpClient fresh = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        HttpResponse<String> p = fresh.send(HttpRequest.newBuilder(URI.create(url("/t")))
                .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, p.statusCode(), "first request of a connection with a body: answered over HTTP/1.1");
    }

    static Path keystore(Path dir) throws Exception {
        Path ks = dir.resolve("ui.p12");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair",
                "-alias", "gatf", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-storetype", "PKCS12", "-keystore", ks.toString(),
                "-storepass", "changeit-220", "-keypass", "changeit-220").redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
        return ks;
    }

    static SSLContext trustAll() throws Exception {
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[] {new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) {
            }

            public void checkServerTrusted(X509Certificate[] c, String a) {
            }

            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }}, new SecureRandom());
        return ctx;
    }

    @Test
    void tlsServesH2ByAlpnAndHttp11ToOlderClients() throws Exception {
        Path ks = keystore(dir);
        server = GatfHttpServer.create(GatfServerOptions.of("127.0.0.1", 0).withTls(ks.toString(), "changeit-220".toCharArray(), null));
        server.addHttpHandler(HELLO, "/t");
        server.start();
        assertEquals("https", server.getScheme());
        HttpClient h2 = HttpClient.newBuilder().sslContext(trustAll()).version(HttpClient.Version.HTTP_2).build();
        HttpResponse<String> r = h2.send(HttpRequest.newBuilder(URI.create(url("/t?p=s"))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertEquals(HttpClient.Version.HTTP_2, r.version());
        assertEquals("hello GET s", r.body());
        HttpClient h1 = HttpClient.newBuilder().sslContext(trustAll()).version(HttpClient.Version.HTTP_1_1).build();
        HttpResponse<String> r1 = h1.send(HttpRequest.newBuilder(URI.create(url("/t"))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(HttpClient.Version.HTTP_1_1, r1.version());
        assertEquals("hello GET null", r1.body());
    }

    @Test
    void tlsClientsThatOfferOnlyHttp11ByAlpnAreServed() throws Exception {
        Path ks = keystore(dir);
        server = GatfHttpServer.create(GatfServerOptions.of("127.0.0.1", 0).withTls(ks.toString(), "changeit-220".toCharArray(), null));
        server.addHttpHandler(HELLO, "/t");
        server.start();
        for (String[] offer : new String[][] {{"http/1.1"}, {"h2", "http/1.1"}, {}}) {
            try (javax.net.ssl.SSLSocket s = (javax.net.ssl.SSLSocket) trustAll().getSocketFactory().createSocket("127.0.0.1", server.getPort())) {
                s.setSoTimeout(5000);
                javax.net.ssl.SSLParameters p = s.getSSLParameters();
                p.setApplicationProtocols(offer);
                s.setSSLParameters(p);
                s.startHandshake();
                if (offer.length > 0) assertEquals(offer[0], s.getApplicationProtocol(), String.join(",", offer));
                if (!"h2".equals(s.getApplicationProtocol())) {
                    s.getOutputStream().write("GET /t?p=a HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    String r = new String(s.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                    assertTrue(r.startsWith("HTTP/1.1 200"), r);
                    assertTrue(r.endsWith("hello GET a"), r);
                }
            }
        }
    }

    @Test
    void aWrongKeystorePasswordFailsTheStartAndFreesThePort() throws Exception {
        Path ks = keystore(dir);
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        GatfHttpServer bad = GatfHttpServer.create(GatfServerOptions.of("127.0.0.1", port).withTls(ks.toString(), "nope".toCharArray(), null));
        Exception e = assertThrows(Exception.class, bad::start);
        assertFalse(String.valueOf(e.getMessage()).contains("changeit-220"));
        assertFalse(bad.isStarted());
        try (ServerSocket again = new ServerSocket(port, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
            assertTrue(again.isBound());
        }
    }

    // ---- WebSocket ----

    @Test
    void webSocketPushesAfterTheFirstMessageAndRefusedHandshakesGet403() throws Exception {
        LinkedBlockingQueue<String> closed = new LinkedBlockingQueue<String>();
        AtomicBoolean allow = new AtomicBoolean(true);
        server = GatfHttpServer.create("127.0.0.1", 0);
        server.addHttpHandler(HELLO, "/");
        server.addWebSocket("/ws", new GatfWebSocketHandler() {
            @Override
            public boolean accept(GatfRequest handshake) {
                return allow.get() && "ok".equals(handshake.getParameter("token"));
            }

            @Override
            public void onMessage(GatfWebSocket s, String text) {
                new Thread(() -> {
                    try {
                        for (int i = 0; i < 3; i++) s.send("{\"sid\":\"" + text + "\",\"n\":" + i + "}");
                        s.send("x".repeat(70000));   // a frame over 64 KiB
                    } catch (Exception e) {
                        closed.add("send failed " + e);
                    }
                }).start();
            }

            @Override
            public void onClose(GatfWebSocket s) {
                closed.add("closed " + s.isConnected());
            }
        });
        server.start();
        LinkedBlockingQueue<String> got = new LinkedBlockingQueue<String>();
        StringBuilder part = new StringBuilder();
        WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + server.getPort() + "/ws?token=ok"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                        part.append(data);
                        if (last) {
                            got.add(part.toString());
                            part.setLength(0);
                        }
                        w.request(1);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
        ws.sendText("s-1", true);
        for (int i = 0; i < 3; i++) assertEquals("{\"sid\":\"s-1\",\"n\":" + i + "}", got.poll(10, TimeUnit.SECONDS));
        assertEquals(70000, got.poll(10, TimeUnit.SECONDS).length());
        ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(10, TimeUnit.SECONDS);
        assertEquals("closed false", closed.poll(10, TimeUnit.SECONDS));

        Exception e = assertThrows(Exception.class, () -> HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + server.getPort() + "/ws?token=bad"), new WebSocket.Listener() { })
                .get(10, TimeUnit.SECONDS));
        assertTrue(String.valueOf(e.getCause()).contains("403") || e.getCause() instanceof java.net.http.WebSocketHandshakeException, e.toString());
        assertEquals(403, ((java.net.http.WebSocketHandshakeException) e.getCause()).getResponse().statusCode());
    }

    // ---- event streams ----

    @Test
    void aSuspendedResponseStreamsFlushedEventsAndEndsOnResume() throws Exception {
        CountDownLatch firstRead = new CountDownLatch(1);
        start((rq, rs) -> {
            rs.setContentType("text/event-stream; charset=utf-8");
            rs.suspend();
            assertTrue(rs.isSuspended());
            java.io.Writer w = rs.getWriter();
            new Thread(() -> {
                try {
                    w.write("data: one\n\n");
                    w.flush();
                    assertTrue(firstRead.await(10, TimeUnit.SECONDS), "the first event reached the client before the end");
                    w.write("data: two\n\n");
                    w.flush();
                } catch (Exception e) {
                    // the test fails on the client side
                } finally {
                    rs.resume();
                    rs.resume();   // harmless twice
                }
            }).start();
        });
        HttpResponse<InputStream> r = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
                .send(HttpRequest.newBuilder(URI.create(url("/t"))).build(), HttpResponse.BodyHandlers.ofInputStream());
        assertEquals("text/event-stream;charset=utf-8", r.headers().firstValue("Content-Type").orElse(null));
        BufferedReader rd = new BufferedReader(new InputStreamReader(r.body(), StandardCharsets.UTF_8));
        assertEquals("data: one", rd.readLine());
        firstRead.countDown();
        assertEquals("", rd.readLine());
        assertEquals("data: two", rd.readLine());
        assertEquals("", rd.readLine());
        assertNull(rd.readLine(), "resume() ended the response");
    }

    @Test
    void aBlockingStreamNoticesTheClientLeaving() throws Exception {
        AtomicReference<Exception> failure = new AtomicReference<Exception>();
        CountDownLatch done = new CountDownLatch(1);
        start((rq, rs) -> {
            rs.setContentType("text/event-stream");
            java.io.Writer w = rs.getWriter();
            try {
                for (int i = 0; i < 2000; i++) {
                    w.write(": ping " + "x".repeat(1000) + "\n\n");
                    w.flush();
                    Thread.sleep(5);
                }
            } catch (Exception e) {
                failure.set(e);
            } finally {
                done.countDown();
            }
        });
        try (Socket s = new Socket("127.0.0.1", server.getPort())) {
            s.getOutputStream().write(("GET /t HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            InputStream in = s.getInputStream();
            assertTrue(in.read(new byte[4096]) > 0);
        }
        assertTrue(done.await(20, TimeUnit.SECONDS), "the handler ended");
        assertNotNull(failure.get(), "a write failed once the client was gone");
    }

    // ---- bodies, concurrency, slow clients ----

    static byte[] sha(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    @Test
    void largeUploadsAndDownloadsStream() throws Exception {
        byte[] big = new byte[40 * 1024 * 1024 + 3];
        new java.util.Random(220).nextBytes(big);
        start((rq, rs) -> {
            if (Method.POST.equals(rq.getMethod())) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long n = 0;
                byte[] buf = new byte[65536];
                int r;
                try (InputStream in = rq.getInputStream()) {
                    while ((r = in.read(buf)) > 0) {
                        md.update(buf, 0, r);
                        n += r;
                    }
                }
                byte[] out = (n + " " + java.util.HexFormat.of().formatHex(md.digest())).getBytes(StandardCharsets.US_ASCII);
                rs.getOutputStream().write(out);
            } else {
                rs.setContentType("application/zip");
                rs.setContentLengthLong(big.length);
                OutputStream o = rs.getOutputStream();
                for (int off = 0; off < big.length; off += 1 << 20) o.write(big, off, Math.min(1 << 20, big.length - off));
            }
        });
        HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        HttpResponse<String> up = c.send(HttpRequest.newBuilder(URI.create(url("/t"))).POST(HttpRequest.BodyPublishers.ofByteArray(big)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(big.length + " " + java.util.HexFormat.of().formatHex(sha(big)), up.body());
        HttpResponse<byte[]> down = c.send(HttpRequest.newBuilder(URI.create(url("/t"))).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(String.valueOf(big.length), down.headers().firstValue("Content-Length").orElse(null));
        assertTrue(java.util.Arrays.equals(sha(big), sha(down.body())));
        HttpResponse<byte[]> down2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build()
                .send(HttpRequest.newBuilder(URI.create(url("/t"))).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(HttpClient.Version.HTTP_2, down2.version());
        assertTrue(java.util.Arrays.equals(sha(big), sha(down2.body())));
    }

    @Test
    void manyConcurrentRequestsOnBothProtocols() throws Exception {
        AtomicInteger inFlight = new AtomicInteger(), peak = new AtomicInteger();
        start((rq, rs) -> {
            int n = inFlight.incrementAndGet();
            peak.accumulateAndGet(n, Math::max);
            Thread.sleep(50);
            inFlight.decrementAndGet();
            HELLO.service(rq, rs);
        });
        for (HttpClient.Version v : HttpClient.Version.values()) {
            HttpClient c = HttpClient.newBuilder().version(v).build();
            List<CompletableFuture<HttpResponse<String>>> fs = new ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 64; i++) {
                fs.add(c.sendAsync(HttpRequest.newBuilder(URI.create(url("/t?p=" + i))).build(), HttpResponse.BodyHandlers.ofString()));
            }
            for (int i = 0; i < fs.size(); i++) {
                HttpResponse<String> r = fs.get(i).get(60, TimeUnit.SECONDS);
                assertEquals(200, r.statusCode());
                assertEquals("hello GET " + i, r.body());
            }
        }
        assertTrue(peak.get() > 1, "requests ran in parallel: " + peak.get());
    }

    @Test
    void aSlowClientDoesNotHoldUpOthers() throws Exception {
        start(HELLO);
        try (Socket slow = new Socket("127.0.0.1", server.getPort())) {
            OutputStream o = slow.getOutputStream();
            o.write("GET /t?p=slow HTTP/1.1\r\nHo".getBytes(StandardCharsets.US_ASCII));   // half a request, then nothing
            o.flush();
            HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
            for (int i = 0; i < 10; i++) {
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(url("/t?p=" + i))).timeout(Duration.ofSeconds(5)).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals("hello GET " + i, r.body());
            }
            o.write("st: x\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));   // the slow one finishes too
            o.flush();
            String all = new String(slow.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(all.startsWith("HTTP/1.1 200"), all);
            assertTrue(all.endsWith("hello GET slow"), all);
        }
    }

    @Test
    void aRefusedUploadIsAnsweredEvenIfTheHandlerNeverReadsTheBody() throws Exception {
        start((rq, rs) -> {
            rs.setStatus(HttpStatus.REQUEST_ENTITY_TOO_LARGE_413);
            rs.getOutputStream().write("too big".getBytes(StandardCharsets.US_ASCII));
        });
        HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < 3; i++) {   // and the connection stays usable
            HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create(url("/t")))
                    .POST(HttpRequest.BodyPublishers.ofString("x".repeat(3 * 1024 * 1024))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(413, r.statusCode());
            assertEquals("too big", r.body());
        }
    }

    @Test
    void clientsThatStallMidBodyHoldNoWorkerAndStillGetTheirAnswer() throws Exception {
        System.setProperty("gatf.ui.maxThreads", "8");
        try {
            start((rq, rs) -> {   // refuses without reading the body, as UiGuard does
                rs.setStatus(HttpStatus.FORBIDDEN_403);
                rs.getOutputStream().write("no".getBytes(StandardCharsets.US_ASCII));
            });
        } finally {
            System.clearProperty("gatf.ui.maxThreads");
        }
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 24; i++) {   // three times the pool: each promises 1000 bytes and sends 10
                Socket s = new Socket("127.0.0.1", server.getPort());
                stalled.add(s);
                s.setSoTimeout(5000);
                s.getOutputStream().write(("POST /t HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 1000\r\n\r\n0123456789").getBytes(StandardCharsets.US_ASCII));
            }
            for (Socket s : stalled) {
                byte[] head = new byte[12];
                int n = 0, r;
                while (n < head.length && (r = s.getInputStream().read(head, n, head.length - n)) > 0) n += r;
                assertEquals("HTTP/1.1 403", new String(head, 0, n, StandardCharsets.US_ASCII));
            }
            HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
            long t0 = System.nanoTime();
            HttpResponse<String> ok = c.send(HttpRequest.newBuilder(URI.create(url("/t"))).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, ok.statusCode());
            assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(3), "a fresh request waited on the stalled ones");
            Socket expect = new Socket("127.0.0.1", server.getPort());   // a body nobody asked for is never invited
            stalled.add(expect);
            expect.setSoTimeout(5000);
            expect.getOutputStream().write(("POST /t HTTP/1.1\r\nHost: 127.0.0.1\r\nExpect: 100-continue\r\nContent-Length: 50000\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            byte[] head = new byte[12];
            int n = 0, r;
            while (n < head.length && (r = expect.getInputStream().read(head, n, head.length - n)) > 0) n += r;
            assertEquals("HTTP/1.1 403", new String(head, 0, n, StandardCharsets.US_ASCII));
        } finally {
            for (Socket s : stalled) s.close();
        }
    }

    @Test
    void headKeepsTheLengthTheHandlerDeclared() throws Exception {
        start((rq, rs) -> {
            rs.setContentType("text/plain");
            rs.setContentLength(11);
            if (!Method.HEAD.equals(rq.getMethod())) rs.getOutputStream().write("hello world".getBytes(StandardCharsets.US_ASCII));
        });
        String r = raw(server.getPort(), "HEAD /t HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
        assertTrue(r.startsWith("HTTP/1.1 200"), r);
        assertTrue(r.contains("Content-Length: 11"), r);
        assertTrue(r.endsWith("\r\n\r\n"), r);
    }

    // ---- Upgrade, errors, response rules ----

    static String raw(int port, String req) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(3000);
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            try {
                while ((n = s.getInputStream().read(buf)) > 0) b.write(buf, 0, n);
            } catch (java.net.SocketTimeoutException e) {
                // kept open
            }
            return b.toString(StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void anUpgradeTheServerDoesNotPerformSaysCloseAndClosesTheConnection() throws Exception {
        start(HELLO);
        long t0 = System.nanoTime();
        String ws = raw(server.getPort(), "GET /t HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n");
        assertTrue(ws.startsWith("HTTP/1.1 200"), ws);
        assertTrue(ws.toLowerCase().contains("\r\nconnection: close\r\n"), ws);
        assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(3), "the server closed the socket (no read timeout)");
        String foo = raw(server.getPort(), "GET /t HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\nUpgrade: foo/1\r\n\r\n");
        assertTrue(foo.startsWith("HTTP/1.1 200") && foo.toLowerCase().contains("\r\nconnection: close\r\n"), foo);
        String h2c = raw(server.getPort(), "GET /t HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade, HTTP2-Settings\r\nUpgrade: h2c\r\n"
                + "HTTP2-Settings: AAEAAEAAAAIAAAABAAMAAABkAAQBAAAAAAUAAEAA\r\n\r\n");
        assertTrue(h2c.startsWith("HTTP/1.1 101 "), h2c);
    }

    @Test
    void aHandlerThatThrowsGets500WithoutAStackTraceUnlessItAlreadySentSomething() throws Exception {
        start((rq, rs) -> {
            rs.setHeader("Cache-Control", "no-store");
            rs.getOutputStream().write("partial".getBytes(StandardCharsets.US_ASCII));
            if (rq.getParameter("late") != null) {
                rs.flush();
            }
            throw new IllegalStateException("secret-detail-from-the-handler");
        });
        String r = raw(server.getPort(), "GET /t HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(r.startsWith("HTTP/1.1 500"), r);
        assertTrue(r.contains("Content-Type: text/html;charset=ISO-8859-1"), r);
        assertFalse(r.contains("secret-detail"), r);
        assertFalse(r.contains("partial"), r);
        assertFalse(r.contains("IllegalStateException"), r);
        String late = raw(server.getPort(), "GET /t?late=1 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(late.startsWith("HTTP/1.1 200"), "already committed: " + late);
        assertFalse(late.contains("0\r\n\r\n"), "the chunked body is not terminated, so the client sees the failure: " + late);
    }

    @Test
    void noRouteIs404AndHeadHasNoBody() throws Exception {
        start(HELLO);
        String r = raw(server.getPort(), "GET /nope HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(r.startsWith("HTTP/1.1 404"), r);
        assertTrue(r.endsWith("<h1>404 Not Found</h1></body></html>"), r);
        String head = raw(server.getPort(), "HEAD /t HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(head.startsWith("HTTP/1.1 200"), head);
        assertTrue(head.endsWith("\r\n\r\n"), "no body: " + head);
    }

    @Test
    void theResponseIsBufferedUntilFlushAndKeepsTheOldWriterRules() throws Exception {
        start((rq, rs) -> {
            switch (rq.getParameter("case")) {
                case "late-status":
                    rs.getWriter().write("{\"token\":\"t\"}");
                    rs.setContentType("application/json; charset=utf-8");
                    rs.setStatus(HttpStatus.OK_200);
                    break;
                case "writer-latin1":
                    rs.setContentType("text/plain");
                    rs.getWriter().write("café €");
                    break;
                case "wrong-length":
                    rs.setContentLength(3);
                    rs.getOutputStream().write("12345".getBytes(StandardCharsets.US_ASCII));
                    break;
                case "after-flush":
                    rs.getOutputStream().write("a".getBytes(StandardCharsets.US_ASCII));
                    rs.flush();
                    rs.setStatus(500);
                    rs.setHeader("X-Late", "1");
                    rs.addHeader("X-Late2", "1");
                    rs.setContentType("text/x-late");
                    assertTrue(rs.isCommitted());
                    break;
                case "form":
                    rs.getOutputStream().write((rq.getParameter("u") + "|" + rq.getParameter("q")).getBytes(StandardCharsets.UTF_8));
                    break;
                case "stream-first":
                    byte[] b = rq.getInputStream().readAllBytes();
                    rs.getOutputStream().write((new String(b, StandardCharsets.UTF_8) + "|" + rq.getParameter("u")).getBytes(StandardCharsets.UTF_8));
                    break;
                case "headers":
                    rs.setHeader("X-A", "1");
                    rs.addHeader("X-A", "2");
                    rs.setHeader("X-B", "gone");
                    rs.setHeader("X-B", null);
                    rs.setHeader("Content-Length", "2");
                    rs.getOutputStream().write("ok".getBytes(StandardCharsets.US_ASCII));
                    rs.setContentType(null);
                    break;
                default:
                    rs.setStatus(204);
            }
        });
        int p = server.getPort();
        String a = raw(p, "GET /t?case=late-status HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(a.startsWith("HTTP/1.1 200"), a);
        assertTrue(a.contains("Content-Type: application/json;charset=utf-8\r\n"), a);
        assertTrue(a.contains("Content-Length: 13\r\n"), a);
        String b = raw(p, "GET /t?case=writer-latin1 HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(b.contains("Content-Type: text/plain;charset=ISO-8859-1\r\n"), b);
        assertTrue(b.endsWith("café ?"), b);
        String c = raw(p, "GET /t?case=wrong-length HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(c.contains("Content-Length: 5\r\n") && c.endsWith("12345"), "the real length wins for a buffered body: " + c);
        String d = raw(p, "GET /t?case=after-flush HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(d.startsWith("HTTP/1.1 200"), d);
        assertFalse(d.contains("X-Late") || d.contains("text/x-late"), d);
        String form = "u=%C3%A9+1&x=2";
        String e = raw(p, "POST /t?case=form&q=q1 HTTP/1.1\r\nHost: x\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + form.length() + "\r\n\r\n" + form);
        assertTrue(new String(e.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8).endsWith("é 1|q1"), e);
        String f = raw(p, "POST /t?case=stream-first HTTP/1.1\r\nHost: x\r\nConnection: close\r\nContent-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + form.length() + "\r\n\r\n" + form);
        assertTrue(f.endsWith(form + "|null"), "a body already read is not parsed again: " + f);
        String g = raw(p, "GET /t?case=headers HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(g.contains("X-A: 1\r\n") && g.contains("X-A: 2\r\n"), g);
        assertFalse(g.contains("X-B") || g.contains("Content-Type"), g);
        String h = raw(p, "GET /t?case=none HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        assertTrue(h.startsWith("HTTP/1.1 204"), h);
        assertFalse(h.contains("Content-Length"), h);
    }

    // ---- lifecycle ----

    static long openFds() {
        String[] l = new java.io.File("/proc/self/fd").list();
        return l == null ? -1 : l.length;
    }

    @Test
    void startAndStopTwentyTimesOnOnePortWithoutLeaks() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        long fds = -1;
        int threads = -1;
        for (int i = 0; i < 20; i++) {
            GatfHttpServer s = GatfHttpServer.create("127.0.0.1", port);
            s.addHttpHandler(HELLO, "/t");
            s.start();
            assertEquals(port, s.getPort());
            HttpResponse<String> r = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build()
                    .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/t?p=" + i)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("hello GET " + i, r.body());
            s.shutdown(1000);
            assertFalse(s.isStarted());
            s.shutdown(1000);   // idempotent
            try (ServerSocket again = new ServerSocket(port, 50, java.net.InetAddress.getByName("127.0.0.1"))) {
                assertTrue(again.isBound(), "round " + i + ": the port is free");
            }
            if (i == 4) {
                System.gc();
                fds = openFds();
                threads = Thread.activeCount();
            }
        }
        System.gc();
        Thread.sleep(500);
        if (fds >= 0) assertTrue(openFds() <= fds + 10, "file descriptors: " + fds + " -> " + openFds());
        assertTrue(Thread.activeCount() <= threads + 10, "threads: " + threads + " -> " + Thread.activeCount());
        assertEquals(-1, GatfHttpServer.create("127.0.0.1", 0).getPort(), "no port before start");
    }

    @Test
    void handlersCanBeAddedAfterStartAndStartTwiceIsRefused() throws Exception {
        start(HELLO);
        server.addHttpHandler((rq, rs) -> rs.getOutputStream().write("late".getBytes(StandardCharsets.US_ASCII)), "/late");
        assertTrue(raw(server.getPort(), "GET /late HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").endsWith("late"));
        assertThrows(IllegalStateException.class, server::start);
        assertThrows(IllegalStateException.class, () -> server.addWebSocket("/ws", null));
    }

    @Test
    void writerContentTypeRule() {
        assertEquals("application/json;charset=utf-8", JettyResponse.writerContentType("application/json; charset=utf-8"));
        assertEquals("text/plain;charset=ISO-8859-1", JettyResponse.writerContentType("text/plain"));
        assertEquals("text/html;charset=UTF-8", JettyResponse.writerContentType("text/html ; foo=bar; Charset=UTF-8"));
        assertEquals(StandardCharsets.UTF_8, JettyRequest.charsetOf("a/b; charset=\"utf-8\"", StandardCharsets.ISO_8859_1));
        assertEquals(StandardCharsets.ISO_8859_1, JettyRequest.charsetOf("a/b; charset=nope-cs", StandardCharsets.ISO_8859_1));
        assertEquals(StandardCharsets.ISO_8859_1, JettyRequest.charsetOf(null, StandardCharsets.ISO_8859_1));
    }

    @Test
    void writeFilesForTheSeamAreServerFree() throws Exception {
        // the seam package names no server type: the next swap is one adapter
        try (java.util.stream.Stream<Path> files = Files.list(Path.of("src/main/java/com/gatf/ui/http"))) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".java"))::iterator) {
                String s = Files.readString(f);
                assertFalse(s.contains("org.eclipse.jetty") || s.contains("org.glassfish"), f.toString());
            }
        }
        try (java.util.stream.Stream<Path> files = Files.walk(Path.of("src/main/java/com/gatf"))) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.toString().endsWith(".java"))::iterator) {
                String s = Files.readString(f);
                assertFalse(s.contains("org.glassfish.grizzly"), f + " still names Grizzly");
                if (!f.toString().contains("ui/http/jetty")) assertFalse(s.contains("import org.eclipse.jetty"), f + " names Jetty outside the adapter");
            }
        }
    }
}
