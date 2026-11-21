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
package com.gatf.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import com.gatf.ui.http.GatfHttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ204: auth-mode index pages are rewritten in memory, never into a temp file per request. */
class CacheLessStaticHttpHandlerTest {

    @TempDir Path dir;

    static int tempCopies() {
        File[] l = new File(System.getProperty("java.io.tmpdir")).listFiles((d, n) -> n.startsWith("indx__") && n.endsWith(".html"));
        return l == null ? 0 : l.length;
    }

    @Test
    void concurrentRequestsForSeveralIndexPagesServeTheRightPageAndWriteNoTempFiles() throws Exception {
        Files.writeString(dir.resolve("run-1-index.html"), "<p>one</p><div id=\"main\" class=\"\"></div>");
        Files.writeString(dir.resolve("run-2-selenium-index.html"), "<p>two</p><div id=\"main\" class=\"\"></div>");
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        GatfHttpServer server = GatfHttpServer.create("127.0.0.1", port);
        server.addHttpHandler(new CacheLessStaticHttpHandler(true, dir.toString()), "/r");
        server.start();
        int copies = tempCopies();
        try {
            HttpClient c = HttpClient.newHttpClient();
            List<CompletableFuture<HttpResponse<String>>> fs = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                String page = i % 2 == 0 ? "run-1-index.html" : "run-2-selenium-index.html";
                fs.add(c.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/r/" + page)).build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            for (int i = 0; i < fs.size(); i++) {
                HttpResponse<String> r = fs.get(i).get();
                assertEquals(200, r.statusCode());
                assertEquals((i % 2 == 0 ? "<p>one</p>" : "<p>two</p>") + "<div id=\"main\" class=\"hidden\"></div>", r.body());
            }
        } finally {
            server.shutdownNow();
        }
        assertEquals(copies, tempCopies(), "requests wrote indx__ temp files");
    }

    /**
     * Δ217 found the cause of the full-suite flake ("HTTP/1.1 header parser received no bytes"): the JDK HttpClient asks for
     * an h2c upgrade on plain http, and Grizzly answered 200 and then closed the socket without saying so. Δ220: on Jetty the
     * h2c upgrade succeeds (101, then HTTP/2 on the same connection); an Upgrade the server does not perform (here: an h2c
     * request with a body, which HTTP/2 upgrade does not allow) is answered with Connection: close.
     */
    @Test
    void h2cUpgradeSucceeds() throws Exception {
        Files.writeString(dir.resolve("run-1-index.html"), "<p>one</p><div id=\"main\" class=\"\"></div>");
        Files.writeString(dir.resolve("app.js"), "x");
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        GatfHttpServer server = GatfHttpServer.create("127.0.0.1", port);
        server.addHttpHandler(new CacheLessStaticHttpHandler(true, dir.toString()), "/r");
        server.start();
        try {
            for (String page : new String[] {"run-1-index.html", "app.js"}) {
                String upgrade = raw(port, "GET /r/" + page + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade, HTTP2-Settings\r\n"
                        + "Upgrade: h2c\r\nHTTP2-Settings: AAEAAEAAAAIAAAABAAMAAABkAAQBAAAAAAUAAEAA\r\n\r\n");
                assertTrue(upgrade.startsWith("HTTP/1.1 101"), upgrade);
                assertTrue(upgrade.toLowerCase().contains("\r\nupgrade: h2c\r\n"), upgrade);
                // a plain request keeps the connection alive, as before
                String plain = raw(port, "GET /r/" + page + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
                assertTrue(plain.startsWith("HTTP/1.1 200"), plain);
                assertFalse(plain.toLowerCase().contains("connection: close"), plain);
            }
            // the JDK client (HTTP_2 preferred) now really gets HTTP/2 over h2c, and pooled connections stay good
            HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
            for (int i = 0; i < 5; i++) {
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/r/app.js")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, r.statusCode());
                assertEquals("x", r.body());
                assertEquals(HttpClient.Version.HTTP_2, r.version());
            }
            // an Upgrade the server does not perform (h2c with a request body) says close, here on the 405 early return
            String post = raw(port, "POST /r/app.js HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 1\r\nConnection: Upgrade, HTTP2-Settings\r\n"
                    + "Upgrade: h2c\r\nHTTP2-Settings: AAEAAEAAAAIAAAABAAMAAABkAAQBAAAAAAUAAEAA\r\n\r\nx");
            assertTrue(post.startsWith("HTTP/1.1 405"), post);
            assertTrue(post.toLowerCase().contains("\r\nconnection: close\r\n"), post);
        } finally {
            server.shutdownNow();
        }
    }

    /**
     * Δ240b: {@code /app} without its slash answered 404. A mount that opts in answers GET/HEAD of the bare prefix with
     * 301 to the prefix plus "/", query kept; other methods, and mounts that did not opt in (report files), keep the 404.
     */
    @Test
    void barePrefixRedirectsOnlyWhenTheMountOptsIn() throws Exception {
        Files.writeString(dir.resolve("index.html"), "<html>spa</html>");
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        GatfHttpServer server = GatfHttpServer.create("127.0.0.1", port);
        server.addHttpHandler(new CacheLessStaticHttpHandler(false, dir.toString()).redirectBarePrefix(), "/app");
        server.addHttpHandler(new CacheLessStaticHttpHandler(false, dir.toString()), "/r");
        server.start();
        try {
            String get = raw(port, "GET /app?tab=runs&q=a%20b HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
            assertTrue(get.startsWith("HTTP/1.1 301"), get);
            assertTrue(get.contains("\r\nLocation: /app/?tab=runs&q=a%20b\r\n"), get);
            String head = raw(port, "HEAD /app HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
            assertTrue(head.startsWith("HTTP/1.1 301") && head.contains("\r\nLocation: /app/\r\n"), head);
            String post = raw(port, "POST /app HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            assertTrue(post.startsWith("HTTP/1.1 404"), post);
            String other = raw(port, "GET /r HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
            assertTrue(other.startsWith("HTTP/1.1 404"), other);
            // the slash form and the files under it are served as before
            HttpClient c = HttpClient.newHttpClient();
            for (String p : new String[] {"/app/", "/app/index.html"}) {
                HttpResponse<String> r = c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + p)).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, r.statusCode(), p);
                assertEquals("<html>spa</html>", r.body(), p);
            }
            // a client that follows redirects lands on the SPA from the bare prefix
            HttpClient follow = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
            HttpResponse<String> r = follow.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/app?x=1")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, r.statusCode());
            assertEquals("/app/", r.uri().getPath());
            assertEquals("x=1", r.uri().getQuery());
        } finally {
            server.shutdownNow();
        }
    }

    /** Sends one request and reads until the server closes or goes quiet for a second. */
    private static String raw(int port, String req) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(1000);
            OutputStream o = s.getOutputStream();
            o.write(req.getBytes(StandardCharsets.US_ASCII));
            o.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try {
                for (int n; (n = in.read(buf)) > 0;) {
                    b.write(buf, 0, n);
                }
            } catch (java.net.SocketTimeoutException quiet) {
                // keep-alive connection: the response is complete
            }
            return b.toString(StandardCharsets.UTF_8);
        }
    }

    @Test
    void rewriteIsTheSameAsBefore() {
        String in = "<form id=\"loginform\" class=\"log-form hidden\"><nav id=\"toptoolbar\" class=\"x\"><ul id=\"subnav\" class=\"y\">"
                + "<div id=\"myModal\" class=\"m\"><div id=\"main\" class=\"\">";
        assertEquals("<form id=\"loginform\" class=\"log-form\"><nav id=\"toptoolbar\" class=\"hidden x\"><ul  id=\"subnav\" class=\"hidden y\">"
                + "<div id=\"myModal\" class=\"hidden m\"><div id=\"main\" class=\"hidden\">", CacheLessStaticHttpHandler.authIndexHtml(in));
    }
}
