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
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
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
        HttpServer server = new HttpServer();
        server.addListener(new NetworkListener("t", "127.0.0.1", port));
        server.getServerConfiguration().addHttpHandler(new CacheLessStaticHttpHandler(true, dir.toString()), "/r");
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
     * Δ217: the cause of the full-suite flake ("HTTP/1.1 header parser received no bytes"). The JDK HttpClient asks for an
     * h2c upgrade on plain http; Grizzly has no upgrade handler, answers 200 and then closes the socket without saying so,
     * so the client pooled a dead connection and the next request on it read nothing. The response must say close.
     */
    @Test
    void anUnhandledUpgradeRequestIsAnsweredWithConnectionClose() throws Exception {
        Files.writeString(dir.resolve("run-1-index.html"), "<p>one</p><div id=\"main\" class=\"\"></div>");
        Files.writeString(dir.resolve("app.js"), "x");
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        HttpServer server = new HttpServer();
        server.addListener(new NetworkListener("t", "127.0.0.1", port));
        server.getServerConfiguration().addHttpHandler(new CacheLessStaticHttpHandler(true, dir.toString()), "/r");
        server.start();
        try {
            for (String page : new String[] {"run-1-index.html", "app.js"}) {
                String upgrade = raw(port, "GET /r/" + page + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade, HTTP2-Settings\r\n"
                        + "Upgrade: h2c\r\nHTTP2-Settings: AAEAAEAAAAIAAAABAAMAAABkAAQBAAAAAAUAAEAA\r\n\r\n");
                assertTrue(upgrade.startsWith("HTTP/1.1 200"), upgrade);
                assertTrue(upgrade.toLowerCase().contains("\r\nconnection: close\r\n"), upgrade);
                // a plain request keeps the connection alive, as before
                String plain = raw(port, "GET /r/" + page + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
                assertTrue(plain.startsWith("HTTP/1.1 200"), plain);
                assertFalse(plain.toLowerCase().contains("connection: close"), plain);
            }
            // the 405 early return says it too
            String post = raw(port, "POST /r/app.js HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\nConnection: Upgrade\r\nUpgrade: h2c\r\n\r\n");
            assertTrue(post.startsWith("HTTP/1.1 405"), post);
            assertTrue(post.toLowerCase().contains("\r\nconnection: close\r\n"), post);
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
