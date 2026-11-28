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
package com.gatf.selenium.cdp;

import static com.gatf.selenium.cdp.FakeCdpServer.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Δ214: the version-neutral CDP client against an in-process fake DevTools websocket: attach, send/receive, events,
 * timeouts, method-not-found, close; the endpoint rules (se:cdp + D-1 rewrite, debuggerAddress → /json/version); and the
 * classpath guards (no selenium-devtools binding, one Selenium core version).
 */
class CdpClientTest {

    private FakeCdpServer server;
    private CdpClient client;

    @BeforeEach
    void start() throws Exception {
        server = new FakeCdpServer();
    }

    @AfterEach
    void stop() throws Exception {
        if (client != null) client.close();
        server.close();
    }

    private CdpClient attached() {
        client = CdpClient.open(server.uri(), java.util.Collections.emptyMap(), Duration.ofSeconds(5)).attach("T1");
        return client;
    }

    @Test
    void attachesFlatToThePageAndFollowsNewTargets() {
        CdpClient c = attached();
        assertThat(c.sessionId()).isEqualTo("S-T1");
        assertThat(c.targetId()).isEqualTo("T1");
        Map<String, Object> a = server.calls("Target.attachToTarget").get(0);
        assertThat(a.get("params")).isEqualTo(map("targetId", "T1", "flatten", true));
        assertThat(a.get("sessionId")).isNull();                                   // browser level
        List<Map<String, Object>> auto = server.calls("Target.setAutoAttach");
        assertThat(auto).hasSize(2);
        assertThat(auto.get(0).get("sessionId")).isEqualTo("S-T1");               // the page's children
        assertThat(auto.get(1).get("sessionId")).isNull();                         // new tabs, from the browser
        assertThat(auto.get(1).get("params")).isEqualTo(map("autoAttach", true, "waitForDebuggerOnStart", false, "flatten", true));
        // a new tab is followed
        server.emit("Target.attachedToTarget", map("sessionId", "S-T2", "targetInfo", map("targetId", "T2", "type", "page")), null);
        await(() -> c.targets().containsKey("T2"));
        assertThat(c.targets()).containsEntry("T2", "S-T2");
        server.emit("Target.detachedFromTarget", map("sessionId", "S-T2"), null);
        await(() -> !c.targets().containsKey("T2"));
    }

    @Test
    void followedTabsAreResumedAndOtherTargetsDetached() {
        server.on("Runtime.runIfWaitingForDebugger", (p, s) -> map());
        server.on("Target.detachFromTarget", (p, s) -> map());
        CdpClient c = attached();
        server.emit("Target.attachedToTarget", map("sessionId", "S-dup", "targetInfo", map("targetId", "T1", "type", "page")), null);   // GATF's own page
        server.emit("Target.attachedToTarget", map("sessionId", "S-ui", "targetInfo", map("targetId", "U1", "type", "browser_ui")), null);
        server.emit("Target.attachedToTarget", map("sessionId", "S-T2", "targetInfo", map("targetId", "T2", "type", "page"), "waitingForDebugger", false), null);
        await(() -> server.calls("Runtime.runIfWaitingForDebugger").size() == 2 && server.calls("Target.detachFromTarget").size() == 1);
        assertThat(server.calls("Runtime.runIfWaitingForDebugger").stream().map(m -> m.get("sessionId"))).containsExactlyInAnyOrder("S-ui", "S-T2");
        assertThat(server.calls("Target.detachFromTarget").get(0).get("params")).isEqualTo(map("sessionId", "S-ui"));
        await(() -> !c.targets().containsKey("U1"));
        assertThat(c.targets()).containsOnlyKeys("T2");
        assertThat(c.isOpen()).isTrue();
    }

    @Test
    void attachFallsBackToTheFirstPageWhenTheHandleIsNotATarget() {
        client = CdpClient.open(server.uri(), java.util.Collections.emptyMap(), Duration.ofSeconds(5)).attach("CDwindow-not-a-target");
        assertThat(client.targetId()).isEqualTo("T1");
        assertThat(client.sessionId()).isEqualTo("S-T1");
        assertThat(server.calls("Target.getTargets")).hasSize(1);
    }

    @Test
    void sendsOnThePageSessionAndReturnsTheResult() {
        server.on("Runtime.evaluate", (p, s) -> map("result", map("type", "number", "value", 42), "session", s));
        Map<String, Object> r = attached().send("Runtime.evaluate", map("expression", "6*7"));
        assertThat(r.get("session")).isEqualTo("S-T1");
        assertThat(((Map<?, ?>) r.get("result")).get("value")).isEqualTo(42);
        Map<String, Object> sent = server.calls("Runtime.evaluate").get(0);
        assertThat(sent.get("params")).isEqualTo(map("expression", "6*7"));
        assertThat(sent.get("id")).isInstanceOf(Number.class);
        // the browser session, explicitly
        server.on("Browser.getVersion", (p, s) -> map("product", "Chrome/999", "session", String.valueOf(s)));
        assertThat(client.sendTo(null, "Browser.getVersion", null, Duration.ofSeconds(2)).get("session")).isEqualTo("null");
    }

    @Test
    void eventsReachTheirListenersInOrderOnlyForThePageSession() throws Exception {
        CdpClient c = attached();
        List<Object> page = new CopyOnWriteArrayList<>(), any = new CopyOnWriteArrayList<>();
        Runnable off = c.on("Network.requestWillBeSent", ev -> page.add(ev.get("requestId")));
        c.onAny("Network.requestWillBeSent", (sid, ev) -> any.add(sid + ":" + ev.get("requestId")));
        for (int i = 1; i <= 50; i++) server.emit("Network.requestWillBeSent", map("requestId", "r" + i), "S-T1");
        server.emit("Network.requestWillBeSent", map("requestId", "other"), "S-T2");   // another tab's session
        await(() -> any.size() == 51);
        assertThat(page).hasSize(50);
        assertThat(page.get(0)).isEqualTo("r1");
        assertThat(page.get(49)).isEqualTo("r50");
        assertThat(any).contains("S-T2:other");
        off.run();
        server.emit("Network.requestWillBeSent", map("requestId", "late"), "S-T1");
        await(() -> any.size() == 52);
        assertThat(page).hasSize(50);
        c.clearListeners();
        server.emit("Network.requestWillBeSent", map("requestId", "cleared"), "S-T1");
        Thread.sleep(200);
        assertThat(any).hasSize(52);
    }

    @Test
    void aListenerMaySendCommands() throws Exception {
        CdpClient c = attached();
        server.on("Fetch.continueResponse", (p, s) -> map());
        CountDownLatch done = new CountDownLatch(1);
        c.on("Fetch.requestPaused", ev -> {
            c.send("Fetch.continueResponse", map("requestId", ev.get("requestId")));
            done.countDown();
        });
        server.emit("Fetch.requestPaused", map("requestId", "p1", "responseStatusCode", 200), "S-T1");
        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(server.calls("Fetch.continueResponse").get(0).get("params")).isEqualTo(map("requestId", "p1"));
    }

    @Test
    void aMissingAnswerTimesOut() {
        server.on("Page.hang", (p, s) -> FakeCdpServer.NO_ANSWER);
        CdpClient c = attached();
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> c.send("Page.hang", map(), Duration.ofMillis(300)))
                .isInstanceOfSatisfying(CdpException.class, e -> {
                    assertThat(e.timedOut()).isTrue();
                    assertThat(e.method()).isEqualTo("Page.hang");
                });
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isBetween(250L, 4000L);
        assertThat(c.isOpen()).isTrue();                                            // a timeout does not close the client
        server.on("Page.ok", (p, s) -> map("ok", true));
        assertThat(c.send("Page.ok", map()).get("ok")).isEqualTo(true);
    }

    @Test
    void anUnknownMethodSaysMethodNotFound() {
        CdpClient c = attached();
        assertThatThrownBy(() -> c.send("Network.gone", map()))
                .isInstanceOfSatisfying(CdpException.class, e -> {
                    assertThat(e.methodNotFound()).isTrue();
                    assertThat(e.code()).isEqualTo(CdpException.METHOD_NOT_FOUND);
                    assertThat(e.getMessage()).contains("Network.gone");
                });
        server.on("DOM.bad", (p, s) -> new FakeCdpServer.Error(-32000, "Could not find node with given id"));
        assertThatThrownBy(() -> c.send("DOM.bad", map()))
                .isInstanceOfSatisfying(CdpException.class, e -> assertThat(e.methodNotFound()).isFalse());
        // some Chrome builds send the "wasn't found" text with the generic code
        assertThat(new CdpException("X.y", -32000, "'X.y' wasn't found").methodNotFound()).isTrue();
    }

    @Test
    void closeFailsPendingCallsAndLaterSends() throws Exception {
        server.on("Page.hang", (p, s) -> FakeCdpServer.NO_ANSWER);
        CdpClient c = attached();
        CountDownLatch failed = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try { c.send("Page.hang", map(), Duration.ofSeconds(20)); } catch (CdpException e) { if (e.closed()) failed.countDown(); }
        });
        t.start();
        await(() -> !server.calls("Page.hang").isEmpty());
        c.close();
        assertThat(failed.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(c.isOpen()).isFalse();
        assertThatThrownBy(() -> c.send("Page.enable", map())).isInstanceOfSatisfying(CdpException.class, e -> assertThat(e.closed()).isTrue());
        c.close();   // twice is fine
    }

    @Test
    void theBrowserGoingAwayFailsPendingCalls() throws Exception {
        server.on("Page.hang", (p, s) -> FakeCdpServer.NO_ANSWER);
        CdpClient c = attached();
        CountDownLatch failed = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try { c.send("Page.hang", map(), Duration.ofSeconds(20)); } catch (CdpException e) { if (e.closed()) failed.countDown(); }
        });
        t.start();
        await(() -> !server.calls("Page.hang").isEmpty());
        server.drop();
        assertThat(failed.await(10, TimeUnit.SECONDS)).isTrue();
        await(() -> !c.isOpen());
    }

    @Test
    void largeMessagesArriveWhole() {
        StringBuilder b = new StringBuilder();
        while (b.length() < 3_000_000) b.append("0123456789abcdef");
        String body = b.toString();
        server.on("Network.getResponseBody", (p, s) -> map("body", body, "base64Encoded", false));
        assertThat(attached().send("Network.getResponseBody", map("requestId", "1")).get("body")).isEqualTo(body);
    }

    @Test
    void aRefusedConnectionIsAClosedCdpException() throws Exception {
        // Δ240f: independent of the JVM proxy settings (JAVA_TOOL_OPTIONS / http.proxyHost with a nonProxyHosts that
        // misses 127.*: the attempt went to the proxy instead) and of port reuse (a freed port can be taken by
        // another listener): the port stays bound by a socket that never listens, so every connect is refused
        java.net.ProxySelector jvm = java.net.ProxySelector.getDefault();
        try (java.net.Socket hold = new java.net.Socket()) {
            hold.bind(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0));
            URI dead = URI.create("ws://127.0.0.1:" + hold.getLocalPort() + "/devtools/browser/fake");
            java.net.ProxySelector.setDefault(java.net.ProxySelector.of(null));   // DIRECT, whatever the environment says
            assertThatThrownBy(() -> CdpClient.open(dead, java.util.Collections.emptyMap(), Duration.ofSeconds(2)))
                    .isInstanceOfSatisfying(CdpException.class, e -> assertThat(e.closed()).isTrue())
                    .hasMessageContaining("cannot open " + dead)
                    // Linux refuses at once (ConnectException); macOS drops the SYN to a bound, non-listening socket, so
                    // the same attempt ends as an HttpConnectTimeoutException after the connect timeout: both are "cannot open"
                    .hasMessageMatching("(?s).*(ConnectException|HttpConnectTimeoutException).*");
        } finally {
            java.net.ProxySelector.setDefault(jvm);
        }
    }

    @Test
    void handshakeCarriesGridBasicAuthButNeverPrintsIt() {
        URI grid = URI.create("http://alice:s3cr%40t@grid.example:4444/wd/hub");
        Map<String, String> h = CdpEndpoint.headers(grid);
        assertThat(h).containsEntry("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString("alice:s3cr@t".getBytes()));
        client = CdpClient.open(server.uri(), h, Duration.ofSeconds(5));
        assertThat(server.handshakes.get(0).get("authorization")).isEqualTo(h.get("Authorization"));
        CdpEndpoint ep = CdpEndpoint.of(map("browserName", "chrome", "se:cdp", "ws://10.0.0.5:4444/session/abc/se/cdp"), grid);
        assertThat(ep.toString()).doesNotContain("alice").doesNotContain("s3cr");
        assertThat(client.toString()).doesNotContain("alice");
    }

    // --- endpoint rules ---

    @Test
    void gridEndpointIsSeCdpRewrittenToTheGridAddress() {
        Map<String, Object> caps = map("browserName", "chrome", "se:cdp", "ws://172.17.0.2:4444/session/abc/se/cdp",
                "goog:chromeOptions", map("debuggerAddress", "localhost:39999"));
        CdpEndpoint ep = CdpEndpoint.of(caps, URI.create("http://127.0.0.1:4444"));
        assertThat(ep.local).isFalse();
        assertThat(ep.uri).isEqualTo(URI.create("ws://127.0.0.1:4444/session/abc/se/cdp"));
        assertThat(CdpEndpoint.of(caps, URI.create("https://grid.example/selenium/")).uri)
                .isEqualTo(URI.create("wss://grid.example/selenium/session/abc/se/cdp"));            // reverse-proxy prefix kept
        assertThat(CdpEndpoint.of(caps, URI.create("http://grid:4444/wd/hub")).uri)
                .isEqualTo(URI.create("ws://grid:4444/session/abc/se/cdp"));                         // legacy /wd/hub is not a prefix
        assertThat(CdpEndpoint.rewrite(URI.create("ws://h:1/selenium/session/x/se/cdp"), URI.create("http://g:2/selenium")))
                .isEqualTo(URI.create("ws://g:2/selenium/session/x/se/cdp"));                         // prefix not doubled
        assertThat(CdpEndpoint.of(caps, null).uri).isEqualTo(URI.create("ws://172.17.0.2:4444/session/abc/se/cdp"));
        System.setProperty("gatf.cdp.rewrite", "false");
        try {
            assertThat(CdpEndpoint.of(caps, URI.create("http://127.0.0.1:4444")).uri).isEqualTo(URI.create("ws://172.17.0.2:4444/session/abc/se/cdp"));
        } finally {
            System.clearProperty("gatf.cdp.rewrite");
        }
    }

    @Test
    void localEndpointIsDebuggerAddressThenJsonVersion() {
        CdpEndpoint chrome = CdpEndpoint.of(map("browserName", "chrome", "goog:chromeOptions", map("debuggerAddress", "127.0.0.1:" + server.port())), null);
        assertThat(chrome.local).isTrue();
        assertThat(chrome.uri).isEqualTo(URI.create("http://127.0.0.1:" + server.port() + "/json/version"));
        assertThat(chrome.websocket(u -> CdpClients.httpGet(u, Duration.ofSeconds(5)))).isEqualTo(server.uri());
        CdpEndpoint edge = CdpEndpoint.of(map("browserName", "MicrosoftEdge", "ms:edgeOptions", map("debuggerAddress", "localhost:9333")), null);
        assertThat(edge.uri).isEqualTo(URI.create("http://localhost:9333/json/version"));
        assertThatThrownBy(() -> chrome.websocket(u -> "{\"Browser\":\"x\"}")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyChromiumSessionsHaveAnEndpoint() {
        assertThat(CdpEndpoint.of(map("browserName", "firefox", "moz:debuggerAddress", "127.0.0.1:9222"), null)).isNull();
        assertThat(CdpEndpoint.of(map("browserName", "firefox", "se:cdp", "ws://h:1/session/x/se/cdp"), null)).isNull();
        assertThat(CdpEndpoint.of(map("browserName", "safari"), null)).isNull();
        assertThat(CdpEndpoint.of(map("browserName", "chrome"), null)).isNull();                    // no se:cdp, no debuggerAddress
        assertThat(CdpEndpoint.of(null, null)).isNull();
    }

    // --- verifier round (blind Opus review) ---

    /** D-1 host rules: only an address the Grid's network alone can reach is rewritten; a cloud's own CDP host is kept. */
    @Test
    void rewriteOnlyInternalHosts() {
        URI grid = URI.create("https://user:pw@grid.example.com:8443/selenium/");
        assertThat(CdpEndpoint.rewrite(URI.create("ws://172.18.0.3:4444/session/a/se/cdp"), grid))
                .isEqualTo(URI.create("wss://grid.example.com:8443/selenium/session/a/se/cdp"));
        assertThat(CdpEndpoint.rewrite(URI.create("ws://selenium_hub:4444/session/a/se/cdp"), grid))      // URI.getHost() is null here
                .isEqualTo(URI.create("wss://grid.example.com:8443/selenium/session/a/se/cdp"));
        assertThat(CdpEndpoint.rewrite(URI.create("ws://[fd00::5]:4444/session/a/se/cdp"), grid))
                .isEqualTo(URI.create("wss://grid.example.com:8443/selenium/session/a/se/cdp"));
        URI cloud = URI.create("wss://cdp.cloud.example.net/session/a/se/cdp");
        assertThat(CdpEndpoint.rewrite(cloud, grid)).isEqualTo(cloud);
        assertThat(CdpEndpoint.rewrite(URI.create("ws://8.8.8.8:4444/s/se/cdp"), grid)).isEqualTo(URI.create("ws://8.8.8.8:4444/s/se/cdp"));
        URI local = URI.create("ws://127.0.0.1:4444/session/a/se/cdp");
        assertThat(CdpEndpoint.rewrite(local, URI.create("http://127.0.0.1:4444/wd/hub"))).isEqualTo(local);   // same host: kept
        assertThat(CdpEndpoint.rewrite(local, null)).isEqualTo(local);
        assertThat(CdpEndpoint.headers(URI.create("http://a%40b:p%3Aw@selenium_hub:4444/")))
                .containsEntry("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString("a@b:p:w".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** A Grid RemoteWebDriver as BrowserDrivers builds it (Selenium wraps the executor): Grid URL found, rewrite + basic auth applied. */
    @Test
    void gridSessionThroughRemoteWebDriverGetsRewriteAndAuth() throws Exception {
        try (FakeHub hub = new FakeHub("ws://10.9.9.9:4444/session/abc/se/cdp")) {
            org.openqa.selenium.remote.RemoteWebDriver d = hub.driver();
            assertThat(CdpClients.remoteUrl(d)).isNotNull();
            CdpEndpoint ep = CdpClients.endpoint(d);
            assertThat(ep.uri).isEqualTo(URI.create("ws://127.0.0.1:" + hub.port() + "/session/abc/se/cdp"));
            assertThat(ep.headers).containsKey("Authorization");
            assertThat(ep.toString()).doesNotContain("secret");
            // the hub is no websocket: one failed attempt, then no retry until fresh()
            assertThat(CdpClients.get(d)).isNull();
            assertThat(CdpClients.failed(d)).isTrue();
            int seen = hub.wsAttempts.get();
            assertThat(seen).isEqualTo(1);
            assertThat(CdpClients.get(d)).isNull();
            assertThat(hub.wsAttempts.get()).isEqualTo(seen);
            assertThat(CdpClients.fresh(d)).isNull();
            assertThat(hub.wsAttempts.get()).isEqualTo(seen + 1);
            CdpClients.close(d);
            assertThat(CdpClients.failed(d)).isFalse();
        }
    }

    /** A Grid session whose se:cdp is reachable: get() opens, attaches (first page when the handle is unknown) and caches. */
    @Test
    void gridSessionThroughRemoteWebDriverAttaches() throws Exception {
        try (FakeHub hub = new FakeHub(server.uri().toString().replace("/devtools/browser/fake", "/session/abc/se/cdp"))) {
            org.openqa.selenium.remote.RemoteWebDriver d = hub.driver();
            CdpClient c = CdpClients.get(d);
            try {
                assertThat(c).isNotNull();
                assertThat(c.sessionId()).isEqualTo("S-T1");
                assertThat(CdpClients.get(d)).isSameAs(c);
                assertThat(server.handshakes.get(0).get("authorization"))
                        .isEqualTo("Basic " + java.util.Base64.getEncoder().encodeToString("user:secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } finally {
                CdpClients.close(d);
            }
            assertThat(CdpClients.isOpen(d)).isFalse();
        }
    }

    @Test
    void concurrentSendsAreAllAnswered() throws Exception {
        CdpClient c = attached();
        server.on("Echo", (p, s) -> map("echo", p));
        java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(32);
        try {
            List<java.util.concurrent.Future<Map<String, Object>>> fs = new java.util.ArrayList<>();
            for (int i = 0; i < 500; i++) { final int n = i; fs.add(ex.submit(() -> c.send("Echo", CdpClient.params("n", n)))); }
            for (int i = 0; i < 500; i++) assertThat(((Map<?, ?>) fs.get(i).get(10, TimeUnit.SECONDS).get("echo")).get("n")).isEqualTo(i);
        } finally {
            ex.shutdownNow();
        }
    }

    @Test
    void throwingListenersAndJunkFramesDoNotStopDispatch() throws Exception {
        CdpClient c = attached();
        server.on("Echo", (p, s) -> map("echo", p));
        List<Object> got = new CopyOnWriteArrayList<>();
        c.on("E", ev -> { throw new StackOverflowError("boom"); });
        c.on("E", ev -> { throw new AssertionError("boom"); });
        c.on("E", ev -> { throw new IllegalStateException("boom"); });
        c.on("E", ev -> got.add(ev.get("n")));
        server.sendText("{not json");
        server.sendText("[1,2]");
        server.sendText("{\"id\":\"x\",\"result\":{}}");
        server.sendText("{\"id\":987654,\"result\":{}}");
        server.emit("E", map("n", 1), "S-T1");
        server.emit("E", map("n", 2), "S-T1");
        await(() -> got.size() >= 2);
        assertThat(got).containsExactly(1, 2);
        assertThat(c.send("Echo", map()).get("echo")).isEqualTo(map());
    }

    @Test
    void listenerClosingTheClientDoesNotHang() throws Exception {
        CdpClient c = attached();
        CountDownLatch l = new CountDownLatch(1);
        c.on("E", ev -> { c.close(); l.countDown(); });
        server.emit("E", map(), "S-T1");
        assertThat(l.await(5, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> c.send("Echo", map())).isInstanceOfSatisfying(CdpException.class, e -> assertThat(e.closed()).isTrue());
    }

    @Test
    void listenerSendingWhileManyEventsQueue() throws Exception {
        CdpClient c = attached();
        server.on("Echo", (p, s) -> map());
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        c.on("E", ev -> { c.send("Echo", map()); n.incrementAndGet(); });
        for (int i = 0; i < 200; i++) server.emit("E", map(), "S-T1");
        await(() -> n.get() == 200);
        assertThat(n.get()).isEqualTo(200);
    }

    /** A Selenium Grid hub stand-in: answers new-session with these capabilities and everything else with an error. */
    static final class FakeHub implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer http;
        final java.util.concurrent.atomic.AtomicInteger wsAttempts = new java.util.concurrent.atomic.AtomicInteger();

        FakeHub(String seCdp) throws java.io.IOException {
            http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            http.createContext("/", ex -> {
                String path = ex.getRequestURI().getPath();
                byte[] b;
                int code = 200;
                if (path.endsWith("/se/cdp")) {
                    wsAttempts.incrementAndGet();
                    b = "not a websocket".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    code = 404;
                } else if ("POST".equals(ex.getRequestMethod()) && path.endsWith("/session")) {
                    b = ("{\"value\":{\"sessionId\":\"abc\",\"capabilities\":{\"browserName\":\"chrome\",\"browserVersion\":\"999\","
                            + "\"se:cdp\":\"" + seCdp + "\"}}}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                } else {
                    b = "{\"value\":{\"error\":\"unknown command\",\"message\":\"fake hub\",\"stacktrace\":\"\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    code = 404;
                }
                ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                ex.sendResponseHeaders(code, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            http.start();
        }

        int port() { return http.getAddress().getPort(); }

        org.openqa.selenium.remote.RemoteWebDriver driver() throws Exception {
            return new org.openqa.selenium.remote.RemoteWebDriver(new java.net.URL("http://user:secret@127.0.0.1:" + port() + "/"),
                    new org.openqa.selenium.chrome.ChromeOptions());
        }

        @Override
        public void close() { http.stop(0); }
    }

    // --- classpath guards ---

    /** No selenium-devtools-vNN / -latest on the classpath: a Selenium bump that brings one must exclude it in pom.xml. */
    @Test
    void noCdpBindingOnTheClasspath() {
        assertThat(ServiceLoader.load(org.openqa.selenium.devtools.CdpInfo.class, CdpClientTest.class.getClassLoader()).iterator().hasNext())
                .as("a selenium-devtools-vNN binding is on the classpath; list Selenium modules, not selenium-java (Δ214, wave-3 merge)").isFalse();
        for (String c : new String[] { "org.openqa.selenium.devtools.latest.network.Network", "org.openqa.selenium.devtools.v153.network.Network",
                "org.openqa.selenium.devtools.v158.network.Network" }) {
            assertThatThrownBy(() -> Class.forName(c)).as(c).isInstanceOf(ClassNotFoundException.class);
        }
    }

    /**
     * Δ211a (moved from CdpBindingsTest): nothing pulls an older Selenium core in. Every core class comes from a jar of
     * the pom's selenium.version.
     */
    @Test
    void seleniumCoreIsOneVersion() throws Exception {
        String pom = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("../pom.xml")), java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<selenium.version>([^<]+)</selenium.version>").matcher(pom);
        assertThat(m.find()).isTrue();
        String jar = "-" + m.group(1) + ".jar";
        for (Class<?> c : new Class<?>[] { org.openqa.selenium.json.Json.class, org.openqa.selenium.WebDriver.class,
                org.openqa.selenium.remote.RemoteWebDriver.class, org.openqa.selenium.remote.http.HttpClient.class,
                org.openqa.selenium.bidi.BiDi.class, org.openqa.selenium.chrome.ChromeDriver.class }) {
            String src = String.valueOf(c.getProtectionDomain().getCodeSource().getLocation());
            assertThat(src).as(c.getName()).endsWith(jar);
        }
    }

    static void await(java.util.function.BooleanSupplier cond) {
        long end = System.currentTimeMillis() + 5000;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("condition not met in 5 s");
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
    }
}
