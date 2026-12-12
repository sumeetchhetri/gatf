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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.generator.core.GatfTestGeneratorUtil;
import com.gatf.ui.http.GatfHttpServer;

/**
 * Δ220: behaviour parity of the server swap. {@link HttpParityRecorder} recorded 98 requests against the Grizzly server
 * of the base build (wired as {@code GatfConfigToolUtil.execute()} wires it) into {@code http-parity/grizzly-goldens.txt};
 * here the same requests go to the Jetty server, wired the same way, and every status, Content-Type, Cache-Control,
 * Location, Allow, CORS header and (normalized) body must match. The only accepted difference is the body of the
 * server's own error pages (Grizzly's branded HTML with a stack-trace slot; now a one-line page with the same status and
 * Content-Type).
 */
class HttpParityTest {

    @TempDir static Path ROOT;
    static GatfHttpServer server;
    static com.gatf.schedule.ScheduleService schedules;

    @BeforeAll
    static void start() throws Exception {
        // Δ244e: the goldens were recorded in a fresh JVM. Runs that earlier tests in this JVM made stay registered in
        // ReportHandler and showed up in GET /reports?action=paths (main CI: {"paths":[{"<session>":[…]}]} vs []).
        com.gatf.executor.report.ReportHandler.clearPaths();
        HttpParityRecorder.fixture(ROOT);
        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(ROOT.toAbsolutePath().toString());
        GatfConfigToolUtil.authSrc = null;
        GatfConfigToolUtil.configureUiSecurity("127.0.0.1", 0, true);
        Function<String, GatfPlugin> f = t -> t.startsWith("executor") ? new GatfTestCaseExecutorUtil() : new GatfTestGeneratorUtil();
        server = GatfHttpServer.create("127.0.0.1", 0);
        GatfConfigToolUtil.handleRootContext(server, mojo);
        server.addHttpHandler(new CacheLessStaticHttpHandler(false, ROOT.resolve("app").toString()).redirectBarePrefix(), "/app");
        server.addHttpHandler(new GatfConfigurationHandler(mojo, f), "/configure");
        server.addHttpHandler(new GatfReportsHandler(mojo, f), "/reports");
        server.addHttpHandler(new GatfMiscHandler(mojo), "/misc");
        server.addHttpHandler(new GatfTestCaseFilesHandler(mojo), "/testcasefiles");
        server.addHttpHandler(new GatfTestCaseHandler(mojo), "/testcases");
        server.addHttpHandler(new GatfPluginExecutionHandler(mojo, f), "/execute");
        server.addHttpHandler(new GatfProfileHandler(mojo, f), "/profile");
        server.addHttpHandler(new GatfApiHandler(mojo), "/api");
        server.addHttpHandler(new GatfImportHandler(mojo), "/import");
        server.addHttpHandler(new GatfRecordHandler(mojo), "/record");
        server.addHttpHandler(new GatfCrawlHandler(mojo), "/crawl");
        schedules = com.gatf.schedule.ScheduleService.start(ROOT.toFile(), new ScheduleRunLauncher(mojo, f), m -> { });
        server.addHttpHandler(new GatfScheduleHandler(mojo, schedules), "/schedules");
        server.addHttpHandler(new GatfTriggerHandler(schedules), "/trigger");
        server.addHttpHandler(new GatfDataSourceHandler(mojo), "/datasources");
        server.addHttpHandler(new GatfLoadLiveHandler(mojo), "/loadlive");
        UiGuard.guardAll(server.routes());
        server.start();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutdownNow();
        if (schedules != null) schedules.stop();
        UiGuard.setPolicy(null);
        GatfConfigToolUtil.accessToken = null;
    }

    static Map<String, String> sections(String text) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (String block : text.split("\n(?=### )")) {
            String b = block.trim();
            if (b.isEmpty()) continue;
            int nl = b.indexOf('\n');
            m.put(b.substring(0, nl), b.substring(nl + 1));
        }
        return m;
    }

    /** Grizzly's own error page (404/500 it generated itself) differs in body only. */
    static String comparable(String section) {
        if (section.contains("body: <html><head><title>Grizzly 2.4.4</title>") || section.contains("body: <html><head><title>404 Not Found</title>")
                || section.contains("body: <html><head><title>500 Internal Server Error</title>")) {
            return section.replaceAll("body: <html>.*", "body: (server error page)");
        }
        return sortedListing(section);
    }

    /**
     * Wave-5 merge: /testcasefiles lists files in the file system's own order (ext4 hash order where the goldens were
     * recorded, APFS order on a Mac), which neither server decides. Compare such a [[path, attrs], ...] body as a set.
     */
    static String sortedListing(String section) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?m)^body: (\\[\\[\".*\\]\\])\\s*$").matcher(section);
        if (!m.find()) return section;
        try {
            com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
            List<List<Object>> rows = om.readValue(m.group(1), new com.fasterxml.jackson.core.type.TypeReference<List<List<Object>>>() {});
            rows.sort(java.util.Comparator.comparing(r -> String.valueOf(r.get(0))));
            return section.substring(0, m.start(1)) + om.writeValueAsString(rows) + section.substring(m.end(1));
        } catch (Exception e) {
            return section;
        }
    }

    @Test
    void aFileListingComparesInAnyOrder() {
        String linux = "status: 200\nbody: [[\"cases.xml\",\"\"],[\"a.sel\",\"\"],[\"up.sel\",\"\"],[\"sub/b.sel\",\"\"]]";
        String mac = "status: 200\nbody: [[\"up.sel\",\"\"],[\"cases.xml\",\"\"],[\"a.sel\",\"\"],[\"sub/b.sel\",\"\"]]";
        assertEquals(comparable(linux), comparable(mac));
        assertTrue(!comparable(linux).equals(comparable(mac.replace("up.sel", "up2.sel"))), "a different file still differs");
    }

    @Test
    void everyRecordedRequestAnswersAsOnGrizzly() throws Exception {
        String golden;
        try (InputStream in = HttpParityTest.class.getResourceAsStream("/http-parity/grizzly-goldens.txt")) {
            golden = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String now = HttpParityRecorder.record("127.0.0.1", server.getPort(), ROOT);
        Map<String, String> want = sections(golden);
        Map<String, String> got = sections(now);
        assertEquals(new ArrayList<String>(want.keySet()), new ArrayList<String>(got.keySet()), "the same requests");
        assertTrue(want.size() >= 98, "recorded " + want.size());
        List<String> diffs = new ArrayList<String>();
        for (Map.Entry<String, String> e : want.entrySet()) {
            String w = comparable(e.getValue());
            String g = comparable(got.get(e.getKey()));
            if (!w.equals(g)) diffs.add(e.getKey() + "\n--- grizzly\n" + w + "\n+++ jetty\n" + g);
        }
        if (!diffs.isEmpty()) Files.writeString(ROOT.getParent().resolve("http-parity-jetty.txt"), now);
        assertTrue(diffs.isEmpty(), diffs.size() + " differ:\n" + String.join("\n\n", diffs));
    }

    static String raw(String req) throws Exception {
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", server.getPort())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long end = System.currentTimeMillis() + 5000;
            try {
                while ((n = s.getInputStream().read(buf)) > 0 && System.currentTimeMillis() < end) {
                    b.write(buf, 0, n);
                    if (b.toString(StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 101")) break;   // h2 frames follow
                }
            } catch (java.net.SocketTimeoutException e) {
                // the connection stayed open
            }
            return b.toString(StandardCharsets.ISO_8859_1);
        }
    }

    static final String H2C = "Connection: Upgrade, HTTP2-Settings\r\nUpgrade: h2c\r\nHTTP2-Settings: AAEAAEAAAAIAAAABAAMAAABkAAQBAAAAAAUAAEAA\r\n";

    /**
     * Δ217's open item, on every route: after an Upgrade request each handler (API, 404s, static, the root redirect)
     * either upgrades (h2c) or answers with Connection: close, so no client pools a connection the server dropped.
     */
    @Test
    void everyRouteUpgradesToH2cOrSaysClose() throws Exception {
        List<String> paths = new ArrayList<String>();
        for (String p : server.routes().snapshot().keySet()) paths.add(p.isEmpty() ? "/" : p + "/x");
        paths.add("/app/index.html");
        paths.add("/app/missing.js");
        paths.add("/reports/missing.txt");
        assertTrue(paths.size() >= 22, paths.toString());
        for (String p : paths) {
            String up = raw("GET " + p + " HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\n" + H2C + "\r\n");
            assertTrue(up.startsWith("HTTP/1.1 101 "), p + ": " + up);
            String withBody = raw("POST " + p + " HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 2\r\n" + H2C + "\r\n{}");
            assertTrue(withBody.startsWith("HTTP/1.1 ") && withBody.toLowerCase().contains("\r\nconnection: close\r\n"), p + ": " + withBody);
            String ws = raw("GET " + p + " HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n");
            assertTrue(ws.startsWith("HTTP/1.1 ") && ws.toLowerCase().contains("\r\nconnection: close\r\n"), p + ": " + ws);
        }
    }

    /**
     * Δ240b (the TODO(Δ188) notes): the webhook route is behind the shared Δ188 guard. A foreign Host is refused by
     * the guard before the HMAC check; a foreign Origin is not (CI posts have none), and the unsigned call then fails the
     * signature check (401).
     */
    @Test
    void triggerRouteIsBehindTheSharedGuard() throws Exception {
        String body = "{}";
        String evilHost = raw("POST /trigger/deploy HTTP/1.1\r\nHost: evil.example\r\nContent-Type: application/json\r\nContent-Length: 2\r\n"
                + "Connection: close\r\n\r\n" + body);
        assertTrue(evilHost.startsWith("HTTP/1.1 403"), evilHost);
        String evilOrigin = raw("POST /trigger/deploy HTTP/1.1\r\nHost: 127.0.0.1:" + server.getPort() + "\r\nOrigin: http://evil.example\r\n"
                + "Content-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n" + body);
        assertTrue(!evilOrigin.startsWith("HTTP/1.1 403"), evilOrigin);
        assertTrue(!evilOrigin.toLowerCase().contains("access-control-allow-origin"), evilOrigin);
    }

    /** The Δ217 flake scenario, now over HTTP/2: the JDK client's default (h2c) with 48 requests in flight, twice. */
    @Test
    void manyConcurrentConsoleRequestsOverTheDefaultJdkClient() throws Exception {
        java.net.http.HttpClient c = java.net.http.HttpClient.newHttpClient();
        String[] ps = {"/api/health", "/app/index.html", "/schedules", "/loadlive/snapshot", "/reports/hello.txt", "/api/configs"};
        for (int round = 0; round < 2; round++) {
            List<java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>>> fs = new ArrayList<>();
            for (int i = 0; i < 48; i++) {
                fs.add(c.sendAsync(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + server.getPort() + ps[i % ps.length]))
                        .build(), java.net.http.HttpResponse.BodyHandlers.ofString()));
            }
            for (java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<String>> f : fs) {
                java.net.http.HttpResponse<String> r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, r.statusCode(), r.uri().toString());
                assertEquals(java.net.http.HttpClient.Version.HTTP_2, r.version());
            }
        }
    }
}
