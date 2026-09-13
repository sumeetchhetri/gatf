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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

import org.glassfish.grizzly.http.HttpRequestPacket;
import org.glassfish.grizzly.http.server.HttpHandler;
import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.grizzly.http.server.Response;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.generator.core.GatfTestGeneratorUtil;

/**
 * Δ188 regression: a real Grizzly server wired like {@code GatfConfigToolUtil.execute()} (handlers, then
 * {@link UiGuard#guardAll}). Raw sockets, so the test controls Host / Origin / Sec-Fetch-Site exactly as a browser
 * or an attacker page would send them.
 */
class UiGuardIT {

    @TempDir static Path ROOT;
    static HttpServer server;
    static int port;
    static String host;
    static GatfDebugWebSocket wsApp;
    static final byte[] HOOK_SECRET = "hook-secret".getBytes(StandardCharsets.UTF_8);

    @BeforeAll
    static void start() throws Exception {
        GatfConfigToolUtil.authSrc = null;
        GatfConfigToolUtil.accessToken = null;
        UiGuard.setPolicy(UiSecurity.Policy.forBind("127.0.0.1", null, "http://localhost:5173", null));
        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(ROOT.toString());
        Files.createDirectories(ROOT.resolve("app"));
        Files.writeString(ROOT.resolve("app/index.html"), "<html>console</html>");
        Files.writeString(ROOT.resolve("secret.txt"), "TOP-SECRET-CONTENT");
        Files.writeString(ROOT.getParent().resolve(OUTSIDE), "OUTSIDE-ORIGINAL");
        Function<String, GatfPlugin> f = type ->
                type.startsWith("executor") ? new GatfTestCaseExecutorUtil() : new GatfTestGeneratorUtil();

        server = new HttpServer();
        NetworkListener nl = new NetworkListener("test", "127.0.0.1", 0);
        server.addListener(nl);
        GatfConfigToolUtil.handleRootContext(server, mojo);
        server.getServerConfiguration().addHttpHandler(new CacheLessStaticHttpHandler(false, ROOT.resolve("app").toString()), "/app");
        server.getServerConfiguration().addHttpHandler(new GatfMiscHandler(mojo), "/misc");
        server.getServerConfiguration().addHttpHandler(new GatfConfigurationHandler(mojo, f), "/configure");
        server.getServerConfiguration().addHttpHandler(new GatfTestCaseFilesHandler(mojo), "/testcasefiles");
        server.getServerConfiguration().addHttpHandler(new GatfApiHandler(mojo), "/api");
        server.getServerConfiguration().addHttpHandler(new GatfTestCaseHandler(mojo), "/testcases");
        server.getServerConfiguration().addHttpHandler(new GatfReportsHandler(mojo, f), "/reports");
        // how a machine endpoint (Δ197 webhook) uses the shared helper
        server.getServerConfiguration().addHttpHandler(new HttpHandler() {
            @Override
            public void service(Request request, Response response) throws Exception {
                byte[] body = UiGuard.readBodyCapped(request, response, 1024);
                if (body == null) return;
                if (!UiGuard.guardWebhook(request, response, HOOK_SECRET, body, request.getHeader("X-Gatf-Signature"))) return;
                response.setStatus(202);
            }
        }, "/hook");
        // a handler another card adds later without calling the guard itself: guardAll must still cover it
        server.getServerConfiguration().addHttpHandler(new HttpHandler() {
            @Override
            public void service(Request request, Response response) throws Exception {
                Files.writeString(ROOT.resolve("late-handler-ran"), "x");
                response.setStatus(200);
            }
        }, "/late");
        UiGuard.guardAll(server.getServerConfiguration());
        UiGuard.guardAll(server.getServerConfiguration());   // idempotent
        // the debugger socket, registered exactly as GatfConfigToolUtil.execute() does
        nl.registerAddOn(new org.glassfish.grizzly.websockets.WebSocketAddOn());
        wsApp = new GatfDebugWebSocket();
        org.glassfish.grizzly.websockets.WebSocketEngine.getEngine().register("", "/gatfjdb", wsApp);
        server.start();
        port = nl.getPort();
        host = "127.0.0.1:" + port;
    }

    @AfterAll
    static void stop() {
        if (wsApp != null) org.glassfish.grizzly.websockets.WebSocketEngine.getEngine().unregister(wsApp);
        if (server != null) server.shutdownNow();
        GatfConfigToolUtil.accessToken = null;
        GatfConfigToolUtil.authSrc = null;
        UiGuard.setPolicy(null);
    }

    @AfterEach
    void resetAuth() {
        GatfConfigToolUtil.accessToken = null;
        GatfConfigToolUtil.authSrc = null;
    }

    // ---- the drive-by attack: another website POSTs a script into the project ----

    @Test
    void crossOriginUploadIsRefusedAndWritesNothing() throws Exception {
        Raw r = send("POST", "/testcasefiles?upload=true&testcaseFileName=pwn.sel", hdr("Host", host, "Origin", "https://evil.example",
                "Sec-Fetch-Site", "cross-site", "Content-Type", "text/plain"), "open chrome\ngoto https://evil.example\n");
        assertThat(r.status).isEqualTo(403);
        assertThat(r.headers).doesNotContainKey("access-control-allow-origin");
        assertThat(ROOT.resolve("pwn.sel")).doesNotExist();
    }

    @Test
    void sameOriginUploadStillWorks() throws Exception {
        Raw r = send("POST", "/testcasefiles?upload=true&testcaseFileName=ok.sel", hdr("Host", host, "Origin", "http://" + host,
                "Sec-Fetch-Site", "same-origin", "Content-Type", "text/plain"), "open chrome\n");
        assertThat(r.status).isEqualTo(200);
        assertThat(ROOT.resolve("ok.sel")).exists();
    }

    @Test
    void cliClientWithoutBrowserHeadersStillWorks() throws Exception {
        assertThat(send("GET", "/api/health", hdr("Host", host), null).status).isNotIn(400, 401, 403);
    }

    @Test
    void noCorsGetFromAnotherSiteIsRefused() throws Exception {
        // <img src="http://127.0.0.1:9080/api/..."> sends no Origin, but Sec-Fetch-Site: cross-site
        assertThat(send("GET", "/api/config", hdr("Host", host, "Sec-Fetch-Site", "cross-site"), null).status).isEqualTo(403);
        assertThat(send("GET", "/misc", hdr("Host", host, "Referer", "https://evil.example/x"), null).status).isEqualTo(403);
    }

    @Test
    void lateRegisteredHandlerIsGuardedToo() throws Exception {
        assertThat(send("POST", "/late", hdr("Host", host, "Origin", "https://evil.example"), "").status).isEqualTo(403);
        assertThat(ROOT.resolve("late-handler-ran")).doesNotExist();
    }

    @Test
    void noWildcardCorsAnywhere() throws Exception {
        Raw same = send("GET", "/misc", hdr("Host", host, "Origin", "http://" + host), null);
        assertThat(same.headers.get("access-control-allow-origin")).isNull();
    }

    @Test
    void preflightFromAllowListedOriginOnly() throws Exception {
        Raw ok = send("OPTIONS", "/testcasefiles", hdr("Host", host, "Origin", "http://localhost:5173",
                "Access-Control-Request-Method", "PUT"), null);
        assertThat(ok.status).isEqualTo(204);
        assertThat(ok.headers.get("access-control-allow-origin")).isEqualTo("http://localhost:5173");
        Raw bad = send("OPTIONS", "/testcasefiles", hdr("Host", host, "Origin", "https://evil.example",
                "Access-Control-Request-Method", "PUT"), null);
        assertThat(bad.status).isEqualTo(403);
    }

    // ---- DNS rebinding: attacker.example resolves to 127.0.0.1, so the browser sends Host: attacker.example ----

    @Test
    void reboundHostIsRefused() throws Exception {
        assertThat(send("GET", "/api/config", hdr("Host", "attacker.example:" + port), null).status).isEqualTo(403);
        assertThat(send("POST", "/testcasefiles?upload=true&testcaseFileName=r.sel", hdr("Host", "attacker.example:" + port,
                "Origin", "http://attacker.example:" + port, "Content-Type", "text/plain"), "x").status).isEqualTo(403);
        assertThat(ROOT.resolve("r.sel")).doesNotExist();
        // the static console is behind the Host rule as well
        assertThat(send("GET", "/app/", hdr("Host", "attacker.example:" + port), null).status).isEqualTo(403);
    }

    @Test
    void consoleOpensFromALinkOnAnotherSite() throws Exception {
        Raw r = send("GET", "/app/", hdr("Host", host, "Sec-Fetch-Site", "cross-site", "Sec-Fetch-Mode", "navigate"), null);
        assertThat(r.status).isEqualTo(200);
        assertThat(r.body).contains("console");
    }

    // ---- path traversal on the static handler ----

    @Test
    void staticHandlerRefusesTraversal() throws Exception {
        for (String p : new String[] {"/app/../secret.txt", "/app/%2e%2e/secret.txt", "/app/..%2fsecret.txt", "/app/%2e%2e%2fsecret.txt",
                "/app/..\\secret.txt", "/app/%2e%2e%5csecret.txt"}) {
            Raw r = send("GET", p, hdr("Host", host), null);
            assertThat(r.body).as(p).doesNotContain("TOP-SECRET-CONTENT");
        }
    }

    // ---- token: anonymous mode off loopback / GATF_UI_TOKEN ----

    @Test
    void accessTokenIsRequiredWhenSet() throws Exception {
        GatfConfigToolUtil.accessToken = "tok-123";
        assertThat(send("GET", "/misc", hdr("Host", host), null).status).isEqualTo(401);
        assertThat(send("GET", "/misc?token=wrong", hdr("Host", host), null).status).isEqualTo(401);
        assertThat(send("GET", "/misc?token=tok-123", hdr("Host", host), null).status).isNotIn(401, 403);
        assertThat(send("GET", "/misc", hdr("Host", host, UiSecurity.TOKEN_HEADER, "tok-123"), null).status).isNotIn(401, 403);
        // an upload without the token writes nothing
        assertThat(send("POST", "/testcasefiles?upload=true&testcaseFileName=nt.sel", hdr("Host", host, "Content-Type", "text/plain"), "x").status)
                .isEqualTo(401);
        assertThat(ROOT.resolve("nt.sel")).doesNotExist();
    }

    // ---- auth.props users ----

    @Test
    void loginUsesUsersAndRefusesCrossOriginLogin() throws Exception {
        Properties p = new Properties();
        p.setProperty("alice", "pa55");
        GatfConfigToolUtil.authSrc = p;
        assertThat(send("GET", "/misc", hdr("Host", host), null).status).isEqualTo(401);
        String form = "username=alice&password=wrong";
        assertThat(send("POST", "/login", hdr("Host", host, "Content-Type", "application/x-www-form-urlencoded"), form).status).isEqualTo(401);
        Raw ok = send("POST", "/login", hdr("Host", host, "Content-Type", "application/x-www-form-urlencoded"), "username=alice&password=pa55");
        assertThat(ok.status).isEqualTo(200);
        assertThat(ok.body).contains("\"token\"");
        assertThat(send("POST", "/login", hdr("Host", host, "Origin", "https://evil.example", "Content-Type", "application/x-www-form-urlencoded"),
                "username=alice&password=pa55").status).isEqualTo(403);
    }

    // ---- debugger WebSocket upgrade ----

    @Test
    void debugSocketRefusesCrossSiteAndMissingToken() {
        GatfDebugWebSocket ws = new GatfDebugWebSocket();
        assertThat(ws.isApplicationRequest(upgrade(host, null, null))).isTrue();
        assertThat(ws.isApplicationRequest(upgrade(host, "http://" + host, null))).isTrue();
        assertThat(ws.isApplicationRequest(upgrade(host, "https://evil.example", null))).isFalse();
        assertThat(ws.isApplicationRequest(upgrade("attacker.example:" + port, null, null))).isFalse();
        GatfConfigToolUtil.accessToken = "tok-ws";
        assertThat(ws.isApplicationRequest(upgrade(host, null, null))).isFalse();
        assertThat(ws.isApplicationRequest(upgrade(host, null, "token=tok-ws"))).isTrue();
        assertThat(ws.isApplicationRequest(upgrade(host, null, "a=1&token=tok%2Dws"))).isTrue();
    }

    // ---- the same rules on a real WebSocket upgrade (Grizzly never calls isApplicationRequest for a path-registered app) ----

    static final String WS = "Upgrade|websocket|Connection|Upgrade|Sec-WebSocket-Key|dGhlIHNhbXBsZSBub25jZQ==|Sec-WebSocket-Version|13";

    static int upgradeStatus(String path, String... extra) throws Exception {
        String[] ws = WS.split("\\|");
        String[] all = new String[ws.length + extra.length];
        System.arraycopy(ws, 0, all, 0, ws.length);
        System.arraycopy(extra, 0, all, ws.length, extra.length);
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10000);
            StringBuilder req = new StringBuilder("GET " + path + " HTTP/1.1\r\n");
            for (int i = 0; i < all.length; i += 2) req.append(all[i]).append(": ").append(all[i + 1]).append("\r\n");
            req.append("\r\n");
            s.getOutputStream().write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            StringBuilder line = new StringBuilder();
            InputStream in = s.getInputStream();
            int c;
            while ((c = in.read()) != -1 && c != '\n') line.append((char) c);
            return Integer.parseInt(line.toString().split(" ")[1]);
        }
    }

    @Test
    void realWebSocketUpgradeAppliesTheRules() throws Exception {
        assertThat(upgradeStatus("/gatfjdb", "Host", host)).isEqualTo(101);
        assertThat(upgradeStatus("/gatfjdb", "Host", host, "Origin", "http://" + host)).isEqualTo(101);
        assertThat(upgradeStatus("/gatfjdb", "Host", host, "Origin", "https://evil.example")).isEqualTo(403);
        assertThat(upgradeStatus("/gatfjdb", "Host", host, "Origin", "null")).isEqualTo(403);
        assertThat(upgradeStatus("/gatfjdb", "Host", "attacker.example:" + port)).isEqualTo(403);
        GatfConfigToolUtil.accessToken = "tok-up";
        assertThat(upgradeStatus("/gatfjdb", "Host", host)).isEqualTo(403);
        assertThat(upgradeStatus("/gatfjdb?token=bad", "Host", host)).isEqualTo(403);
        assertThat(upgradeStatus("/gatfjdb?token=tok-up", "Host", host)).isEqualTo(101);
    }

    // ---- path traversal through testcaseFileName (/testcases and /reports) ----

    static final String OUTSIDE = "uiguardit-outside-" + System.nanoTime() + ".txt";

    @Test
    void testcasesRefusesDotDotForReadAndWrite() throws Exception {
        Path outside = ROOT.getParent().resolve(OUTSIDE);
        String name = "../" + OUTSIDE;
        Raw get = send("GET", "/testcases?testcaseFileName=" + name, hdr("Host", host), null);
        assertThat(get.status).isEqualTo(400);
        assertThat(get.body).doesNotContain("OUTSIDE-ORIGINAL");
        assertThat(send("POST", "/testcases?testcaseFileName=" + name, hdr("Host", host, "Content-Type", "text/plain"), "PWNED").status).isEqualTo(400);
        assertThat(send("PUT", "/testcases?configType=loggingapi&testcaseFileName=" + name, hdr("Host", host, "Content-Type", "text/plain"), "PWNED").status)
                .isEqualTo(400);
        assertThat(send("PUT", "/testcases?testcaseFileName=" + outside.toAbsolutePath(), hdr("Host", host, "Content-Type", "text/plain"), "PWNED").status)
                .isEqualTo(400);
        assertThat(send("PUT", "/reports?action=validateTest&testcaseFileName=../" + OUTSIDE.replace(".txt", ".sel"), hdr("Host", host), "{}").status)
                .isEqualTo(400);
        assertThat(Files.readString(outside)).isEqualTo("OUTSIDE-ORIGINAL");
        assertThat(ROOT.getParent().resolve(OUTSIDE + ".bk")).doesNotExist();
    }

    // ---- the shared webhook helper (Δ197) ----

    @Test
    void webhookHelperNeedsAValidSignatureAndCapsTheBody() throws Exception {
        String body = "{\"ref\":\"main\"}";
        String sig = UiSecurity.signHmacSha256(HOOK_SECRET, body.getBytes(StandardCharsets.UTF_8));
        assertThat(send("POST", "/hook", hdr("Host", host, "X-Gatf-Signature", sig), body).status).isEqualTo(202);
        assertThat(send("POST", "/hook", hdr("Host", host), body).status).isEqualTo(401);
        assertThat(send("POST", "/hook", hdr("Host", host, "X-Gatf-Signature", sig), body.replace("main", "evil")).status).isEqualTo(401);
        assertThat(send("POST", "/hook", hdr("Host", host, "X-Gatf-Signature", sig), "x".repeat(2000)).status).isEqualTo(413);
        assertThat(send("POST", "/hook", hdr("Host", "attacker.example:" + port, "X-Gatf-Signature", sig), body).status).isEqualTo(403);
    }

    // ---- start-up: anonymous + non-loopback bind generates a token in an owner-only file ----

    @Test
    void nonLoopbackAnonymousBindGeneratesTokenFile(@TempDir Path home) throws Exception {
        String oldHome = System.getProperty("user.home");
        UiSecurity.Policy keep = UiGuard.getPolicy();
        System.setProperty("user.home", home.toString());
        java.io.PrintStream oldOut = System.out, oldErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(captured, true));
            System.setErr(new java.io.PrintStream(captured, true));
            GatfConfigToolUtil.configureUiSecurity("0.0.0.0", 9080, true);
            System.setOut(oldOut);
            System.setErr(oldErr);
            assertThat(GatfConfigToolUtil.accessToken).isNotNull().hasSize(43);
            assertThat(captured.toString(StandardCharsets.UTF_8)).as("the token is never printed").doesNotContain(GatfConfigToolUtil.accessToken)
                    .contains(".gatf");
            File tf = home.resolve(".gatf/ui-token").toFile();
            assertThat(Files.readString(tf.toPath())).isEqualTo(GatfConfigToolUtil.accessToken);
            if (!System.getProperty("os.name").toLowerCase().contains("win")) {
                assertThat(Files.getPosixFilePermissions(tf.toPath())).containsExactlyInAnyOrder(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
            }
            GatfConfigToolUtil.configureUiSecurity("127.0.0.1", 9080, true);
            assertThat(GatfConfigToolUtil.accessToken).as("loopback stays anonymous").isNull();
            GatfConfigToolUtil.configureUiSecurity("0.0.0.0", 9080, false);
            assertThat(GatfConfigToolUtil.accessToken).as("auth.props users replace the token").isNull();
            System.setProperty("gatf.ui.allowAnonymous", "true");
            GatfConfigToolUtil.configureUiSecurity("0.0.0.0", 9080, true);
            assertThat(GatfConfigToolUtil.accessToken).as("explicit opt-out").isNull();
            // ...but DNS rebinding stays out: only IP-literal, loopback or allow-listed Host names
            assertThat(UiSecurity.check(UiGuard.getPolicy(), "GET", "192.168.1.20:9080", null, null, null).allowed()).isTrue();
            assertThat(UiSecurity.check(UiGuard.getPolicy(), "GET", "rebind.attacker.example:9080", null, null, null).status).isEqualTo(403);
            System.clearProperty("gatf.ui.allowAnonymous");
            System.setProperty("gatf.ui.token", "fixed-token");
            GatfConfigToolUtil.configureUiSecurity("127.0.0.1", 9080, true);
            assertThat(GatfConfigToolUtil.accessToken).isEqualTo("fixed-token");
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
            System.clearProperty("gatf.ui.allowAnonymous");
            System.clearProperty("gatf.ui.token");
            System.setProperty("user.home", oldHome);
            GatfConfigToolUtil.accessToken = null;
            UiGuard.setPolicy(keep);
        }
    }

    // ---- raw HTTP helpers ----

    static HttpRequestPacket upgrade(String hostHdr, String origin, String query) {
        HttpRequestPacket.Builder b = HttpRequestPacket.builder().method("GET").uri("/gatfjdb").protocol("HTTP/1.1")
                .header("Host", hostHdr).header("Upgrade", "websocket");
        if (origin != null) b.header("Origin", origin);
        if (query != null) b.query(query);
        return b.build();
    }

    static Map<String, String> hdr(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    static final class Raw {
        int status;
        Map<String, String> headers = new LinkedHashMap<>();
        String body = "";
    }

    static Raw send(String method, String path, Map<String, String> headers, String body) throws Exception {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(15000);
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder(method + " " + path + " HTTP/1.1\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            if (body != null) req.append("Content-Length: ").append(b.length).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream o = s.getOutputStream();
            o.write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            o.write(b);
            o.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            in.transferTo(all);
            String resp = all.toString(StandardCharsets.UTF_8);
            Raw r = new Raw();
            int he = resp.indexOf("\r\n\r\n");
            String head = he < 0 ? resp : resp.substring(0, he);
            r.body = he < 0 ? "" : resp.substring(he + 4);
            String[] lines = head.split("\r\n");
            r.status = Integer.parseInt(lines[0].split(" ")[1]);
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) r.headers.put(lines[i].substring(0, c).trim().toLowerCase(), lines[i].substring(c + 1).trim());
            }
            return r;
        }
    }
}
