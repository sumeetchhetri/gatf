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
package com.gatf.selenium.trace;

import static com.gatf.selenium.cdp.FakeCdpServer.map;
import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.FakeCdpServer;

/**
 * Δ214: CdpTransport over the version-neutral CdpClient (fake DevTools websocket): the same lines and values as the
 * typed bindings gave, netapix over Fetch, and the per-feature degrade (method not found / changed event shape: one
 * warning, the feature off, hybrid falls back to BiDi, nothing thrown).
 */
class CdpTransportPortTest {

    private FakeCdpServer server;
    private CdpClient client;
    private CdpTransport t;
    private final List<String> typed = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        ParityMatrix.resetDegraded();
        server = new FakeCdpServer();
        for (String m : new String[] { "Log.enable", "Runtime.enable", "Network.enable", "Network.setCacheDisabled",
                "Security.setIgnoreCertificateErrors", "Fetch.enable", "Fetch.continueResponse", "Performance.enable" }) {
            server.on(m, (p, s) -> map());
        }
        client = CdpClient.open(server.uri(), Collections.<String, String>emptyMap(), Duration.ofSeconds(5)).attach("T1");
        t = new CdpTransport(driver(), client, new TraceConfig());
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        server.close();
        ParityMatrix.resetDegraded();
    }

    private WebDriver driver() {
        return (WebDriver) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, JavascriptExecutor.class },
                (p, m, a) -> "executeScript".equals(m.getName()) ? "#file" : "toString".equals(m.getName()) ? "fake" : null);
    }

    private WebElement element() {
        return (WebElement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebElement.class }, (p, m, a) -> {
            if ("sendKeys".equals(m.getName())) typed.add(String.valueOf(((CharSequence[]) a[0])[0]));
            return null;
        });
    }

    @Test
    void sessionLinesAreTheSameAsBefore() {
        List<String> out = new CopyOnWriteArrayList<>();
        assertThat(t.logConsole(out::add)).isTrue();
        assertThat(t.logNetwork(out::add)).isTrue();
        server.emit("Log.entryAdded", map("entry", map("source", "network", "level", "error", "text", "Failed to load resource")), "S-T1");
        server.emit("Network.requestWillBeSent", map("requestId", "1", "request", map("url", "http://x/a", "method", "GET", "headers", map())), "S-T1");
        server.emit("Network.responseReceived", map("requestId", "1", "response", map("url", "http://x/a", "status", 200, "headers", map())), "S-T1");
        server.emit("Log.entryAdded", map("entry", map("level", "warning", "text", "other tab")), "S-T2");   // not this page
        await(() -> out.size() >= 3);
        sleep(100);
        assertThat(out).containsExactly("Browser Console Log [error]: Failed to load resource",
                "Browser Network Request [GET]: http://x/a", "Browser Network Response [200]: http://x/a");
        assertThat(server.calls("Log.enable").get(0).get("sessionId")).isEqualTo("S-T1");
        assertThat(server.calls("Network.enable").get(0).get("params")).isEqualTo(map());
    }

    @Test
    void cacheCertsAndMetricsUseTheSameCommands() {
        server.on("Performance.getMetrics", (p, s) -> map("metrics", List.of(map("name", "Nodes", "value", 12), map("name", "JSHeapUsedSize", "value", 1.5e6))));
        assertThat(t.disableCache()).isTrue();
        assertThat(t.ignoreCertErrors()).isTrue();
        assertThat(server.calls("Network.setCacheDisabled").get(0).get("params")).isEqualTo(map("cacheDisabled", true));
        assertThat(server.calls("Security.setIgnoreCertificateErrors").get(0).get("params")).isEqualTo(map("ignore", true));
        t.enableMetrics();
        Map<String, Number> m = t.sampleMetrics();
        assertThat(m.get("Nodes").intValue()).isEqualTo(12);
        assertThat(m.get("JSHeapUsedSize").doubleValue()).isEqualTo(1.5e6);
    }

    @Test
    void traceNetworkAndConsoleReachTheRecorderListeners() {
        List<String> got = new CopyOnWriteArrayList<>();
        server.on("Network.getResponseBody", (p, s) -> map("body", Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8)), "base64Encoded", true));
        t.enableNetwork(new NetworkListener() {
            public void onRequest(String id, String url, String method, Map<String, String> headers, long ts) { got.add("req " + id + " " + method + " " + url + " " + headers); }
            public void onResponse(String id, int status, String statusText, String mime, Map<String, String> headers, long ts) { got.add("res " + id + " " + status + " " + statusText + " " + mime); }
            public void onFinished(String id, long len, long ts) { got.add("fin " + id + " " + len); }
            public void onFailed(String id, String error, long ts) { got.add("fail " + id + " " + error); }
        });
        t.enableConsole((ts, level, text, url, line, source) -> got.add("con " + level + " " + text + " " + url + " " + line + " " + source));
        server.emit("Network.requestWillBeSent", map("requestId", "7", "request", map("url", "http://x/b", "method", "POST", "headers", map("A", "1"))), "S-T1");
        server.emit("Network.responseReceived", map("requestId", "7", "response", map("url", "http://x/b", "status", 201, "statusText", "Created", "mimeType", "text/plain", "headers", map())), "S-T1");
        server.emit("Network.loadingFinished", map("requestId", "7", "encodedDataLength", 5), "S-T1");
        server.emit("Network.loadingFailed", map("requestId", "8", "errorText", "net::ERR_ABORTED"), "S-T1");
        server.emit("Log.entryAdded", map("entry", map("level", "info", "text", "t", "url", "http://x/", "lineNumber", 3)), "S-T1");
        server.emit("Runtime.consoleAPICalled", map("type", "log", "args", List.of(map("type", "string", "value", "hi"), map("type", "number", "value", 2, "description", "2"))), "S-T1");
        await(() -> got.size() >= 6);
        assertThat(got).containsExactly("req 7 POST http://x/b {A=1}", "res 7 201 Created text/plain", "fin 7 5", "fail 8 net::ERR_ABORTED",
                "con info t http://x/ 3 log", "con log hi 2 null null console-api");
        assertThat(new String(t.fetchBody("7"), StandardCharsets.UTF_8)).isEqualTo("hello");
        assertThat(t.fetchBody("unknown")).isNull();
    }

    @Test
    void netapixAnswersResponseStagePausesOnly() {
        server.on("Fetch.getResponseBody", (p, s) -> map("body", "{\"ok\":1}", "base64Encoded", false));
        List<String> seen = new CopyOnWriteArrayList<>();
        List<Object[]> matched = new CopyOnWriteArrayList<>();
        assertThat(t.captureResponses(new ResponseTap() {
            public boolean active() { return true; }
            public void seen(String requestId, Integer status) { seen.add(requestId + ":" + status); }
            public boolean wants(String method, String url) { return ResponseTap.sameEndpoint("GET", "http://x/api", method, url); }
            public void onResponse(String requestId, Integer status, Map<String, String> headers, String mimeType, String body) {
                matched.add(new Object[] { requestId, status, headers, mimeType, body });
            }
        })).isTrue();
        assertThat(server.calls("Fetch.enable").get(0).get("params")).isEqualTo(map("patterns", List.of(map("urlPattern", "*", "requestStage", "Response"))));
        server.emit("Fetch.requestPaused", map("requestId", "q1", "request", map("url", "http://x/api", "method", "GET")), "S-T1");   // request stage: route's
        server.emit("Fetch.requestPaused", map("requestId", "p1", "request", map("url", "http://x/api?a=1", "method", "GET"), "responseStatusCode", 200,
                "responseHeaders", List.of(map("name", "Content-Type", "value", "application/json; charset=utf-8"))), "S-T1");
        server.emit("Fetch.requestPaused", map("requestId", "p2", "request", map("url", "http://x/other", "method", "GET"), "responseStatusCode", 404), "S-T1");
        await(() -> server.calls("Fetch.continueResponse").size() >= 2);
        assertThat(seen).containsExactly("p1:200", "p2:404");
        assertThat(matched).hasSize(1);
        assertThat(matched.get(0)[0]).isEqualTo("p1");
        assertThat(matched.get(0)[3]).isEqualTo("application/json");
        assertThat(matched.get(0)[4]).isEqualTo("{\"ok\":1}");
        List<Object> continued = new ArrayList<>();
        for (Map<String, Object> c : server.calls("Fetch.continueResponse")) continued.add(((Map<?, ?>) c.get("params")).get("requestId"));
        assertThat(continued).containsExactly("p1", "p2");
    }

    @Test
    void aMethodChromeDroppedTurnsThatFeatureOffWithOneWarning() {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        java.io.PrintStream old = System.out;
        System.setOut(new java.io.PrintStream(buf, true));
        try {
            server.on("Network.setCacheDisabled", (p, s) -> new FakeCdpServer.Error(-32601, "'Network.setCacheDisabled' wasn't found"));
            assertThat(t.disableCache()).isFalse();
            assertThat(t.supportsSession(SessionFeature.CACHE_DISABLED)).isFalse();
            assertThat(t.disableCache()).isFalse();                                   // asked again: no second call, no second warning
            assertThat(server.calls("Network.setCacheDisabled")).hasSize(1);
            assertThat(t.supportsSession(SessionFeature.CONSOLE_LOG)).isTrue();      // only that feature
        } finally {
            System.setOut(old);
        }
        String log = buf.toString();
        assertThat(log.split("WARNING", -1).length - 1).isEqualTo(1);
        assertThat(log).contains("Network.setCacheDisabled").contains("Browser cache disabled");
        assertThat(ParityMatrix.degraded()).containsKey("CACHE_DISABLED");
    }

    @Test
    void aChangedEventShapeTurnsThatFeatureOffAndHybridFallsBackToBidi() {
        List<String> out = new CopyOnWriteArrayList<>();
        t.logConsole(out::add);
        server.emit("Log.entryAdded", map("message", "Chrome 999 renamed entry"), "S-T1");
        await(() -> ParityMatrix.degraded("CONSOLE_LOG"));
        server.emit("Log.entryAdded", map("entry", map("level", "info", "text", "after")), "S-T1");
        sleep(150);
        assertThat(out).isEmpty();
        assertThat(t.supportsSession(SessionFeature.CONSOLE_LOG)).isFalse();
        BrowserControl bidi = ParityMatrix.chromiumBidi();
        HybridTransport h = new HybridTransport(bidi, t);
        assertThat(h.routeSession(SessionFeature.CONSOLE_LOG)).isSameAs(bidi);      // was CDP first
        assertThat(h.routeSession(SessionFeature.FILE_UPLOAD)).isSameAs(t);         // untouched
    }

    @Test
    void uploadFallsBackToSendKeysWhenTheDomMethodsAreGone() {
        assertThat(t.setFileInput(element(), List.of("/tmp/a.txt", "/tmp/b.txt"))).isTrue();   // DOM.getDocument not scripted: -32601
        assertThat(typed).containsExactly("/tmp/a.txt\n/tmp/b.txt");
        assertThat(ParityMatrix.degraded()).containsKey("FILE_UPLOAD");
        server.on("DOM.getDocument", (p, s) -> map("root", map("nodeId", 1)));
        server.on("DOM.querySelector", (p, s) -> map("nodeId", 5));
        server.on("DOM.setFileInputFiles", (p, s) -> map());
        ParityMatrix.resetDegraded();
        assertThat(t.setFileInput(element(), List.of("/tmp/c.txt"))).isTrue();
        assertThat(server.calls("DOM.querySelector").get(0).get("params")).isEqualTo(map("nodeId", 1, "selector", "#file"));
        assertThat(server.calls("DOM.setFileInputFiles").get(0).get("params")).isEqualTo(map("files", List.of("/tmp/c.txt"), "nodeId", 5));
        assertThat(typed).hasSize(1);
    }

    @Test
    void closeRemovesOnlyThisTransportsListeners() {
        List<String> a = new CopyOnWriteArrayList<>(), b = new CopyOnWriteArrayList<>();
        CdpTransport other = new CdpTransport(driver(), client, new TraceConfig());
        t.logConsole(a::add);
        other.logConsole(b::add);
        t.close();
        server.emit("Log.entryAdded", map("entry", map("level", "info", "text", "x")), "S-T1");
        await(() -> b.size() == 1);
        sleep(100);
        assertThat(a).isEmpty();
        assertThat(client.isOpen()).isTrue();
    }

    @Test
    void noClientMeansNoCdpFeatures() {
        CdpTransport none = new CdpTransport(driver(), null, new TraceConfig());
        assertThat(none.supports(Capability.NETWORK)).isFalse();
        assertThat(none.supportsSession(SessionFeature.CONSOLE_LOG)).isFalse();
        assertThat(none.logConsole(s -> {})).isFalse();
        assertThat(none.captureResponses(null)).isFalse();
        assertThat(none.setFileInput(element(), List.of("x"))).isFalse();
    }

    private static void await(java.util.function.BooleanSupplier c) {
        long end = System.currentTimeMillis() + 5000;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("condition not met in 5 s");
            sleep(10);
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Verifier M1: after RESPONSE_CAPTURE degrades on one odd event, later paused responses are still continued (no hung page). */
    @Test
    void netapixDegradeNeverLeavesPausedResponsesHanging() throws Exception {
        assertThat(t.captureResponses(new ResponseTap() {
            public boolean active() { return true; }
            public boolean wants(String m, String u) { return false; }
            public void onResponse(String id, Integer s, Map<String, String> h, String mt, String b) { }
        })).isTrue();
        server.emit("Fetch.requestPaused", map("requestId", "r1", "responseStatusCode", 200), "S-T1");   // no 'request': changed shape
        await(() -> ParityMatrix.degraded("RESPONSE_CAPTURE"));
        assertThat(ParityMatrix.degraded("RESPONSE_CAPTURE")).isTrue();
        server.emit("Fetch.requestPaused", map("requestId", "r2", "responseStatusCode", 200, "request", map("url", "http://x/", "method", "GET")), "S-T1");
        await(() -> continued("r1") && continued("r2"));
        assertThat(continued("r1")).isTrue();
        assertThat(continued("r2")).isTrue();
    }

    private boolean continued(String id) {
        return server.calls("Fetch.continueResponse").stream().anyMatch(m -> id.equals(((Map<?, ?>) m.get("params")).get("requestId")));
    }
}
