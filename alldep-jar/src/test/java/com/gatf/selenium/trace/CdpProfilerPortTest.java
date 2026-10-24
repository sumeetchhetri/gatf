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

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.chromium.HasCdp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.report.ReportHandler;
import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.FakeCdpServer;

/**
 * Δ216: CPU profile and JS + CSS coverage over the session's CdpClient by method name (an Edge Grid answers HasCdp's
 * goog/cdp/execute with "unknown command"), with Δ214's per-feature degrade; and the degraded features in the trace's
 * metadata.json and the selenium summary report.
 */
class CdpProfilerPortTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private FakeCdpServer server;
    private CdpClient client;
    private final AtomicInteger viaHasCdp = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        ParityMatrix.resetDegraded();
        server = new FakeCdpServer();
        for (String m : new String[] { "Profiler.enable", "Profiler.start", "Profiler.startPreciseCoverage", "DOM.enable", "CSS.enable",
                "CSS.startRuleUsageTracking" }) {
            server.on(m, (p, s) -> map());
        }
        server.on("Profiler.stop", (p, s) -> map("profile", map("nodes", List.of(map("id", 1, "callFrame", map("functionName", "(root)"))),
                "startTime", 1, "endTime", 2)));
        server.on("Profiler.takePreciseCoverage", (p, s) -> map("result", List.of(map("scriptId", "7", "url", "http://x/a.js", "functions", List.of())),
                "timestamp", 3));
        server.on("CSS.stopRuleUsageTracking", (p, s) -> map("ruleUsage", List.of(map("styleSheetId", "s1", "startOffset", 0, "endOffset", 9, "used", true))));
        client = CdpClient.open(server.uri(), Collections.<String, String>emptyMap(), Duration.ofSeconds(5)).attach("T1");
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        server.close();
        ParityMatrix.resetDegraded();
    }

    /** An augmented Edge Grid driver: HasCdp is there, but the Grid answers goog/cdp/execute "unknown command". */
    private WebDriver edgeGridDriver() {
        return (WebDriver) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, JavascriptExecutor.class, HasCdp.class },
                (p, m, a) -> {
                    if ("executeCdpCommand".equals(m.getName())) {
                        viaHasCdp.incrementAndGet();
                        throw new WebDriverException("unknown command: Cannot call non W3C standard command while in W3C mode");
                    }
                    return "toString".equals(m.getName()) ? "edge-grid" : null;
                });
    }

    private WebDriver plainDriver() {
        return (WebDriver) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, JavascriptExecutor.class },
                (p, m, a) -> "toString".equals(m.getName()) ? "plain" : null);
    }

    @Test
    void cpuProfileGoesOverTheCdpClientNotGoogCdpExecute() throws Exception {
        CdpTransport t = new CdpTransport(edgeGridDriver(), client, new TraceConfig());
        assertThat(t.supports(Capability.CPU_PROFILE)).isTrue();
        t.startCpu();
        String profile = t.stopCpu();
        assertThat(viaHasCdp.get()).isZero();
        assertThat(server.calls("Profiler.start")).hasSize(1);
        assertThat(server.calls("Profiler.start").get(0).get("sessionId")).isEqualTo("S-T1");   // the page session
        JsonNode n = OM.readTree(profile);
        assertThat(n.get("nodes").get(0).get("callFrame").get("functionName").asText()).isEqualTo("(root)");
        assertThat(n.get("endTime").asInt()).isEqualTo(2);
    }

    @Test
    void coverageGoesOverTheCdpClientWithTheSameShapeAsBefore() throws Exception {
        CdpTransport t = new CdpTransport(edgeGridDriver(), client, new TraceConfig());
        assertThat(t.supports(Capability.COVERAGE)).isTrue();
        t.startCoverage();
        String cov = t.stopCoverage();
        assertThat(viaHasCdp.get()).isZero();
        assertThat(server.calls("Profiler.startPreciseCoverage").get(0).get("params")).isEqualTo(map("callCount", true, "detailed", true));
        JsonNode n = OM.readTree(cov);
        assertThat(n.fieldNames()).toIterable().containsExactly("js", "css");
        assertThat(n.get("js").get(0).get("url").asText()).isEqualTo("http://x/a.js");
        assertThat(n.get("css").get(0).get("styleSheetId").asText()).isEqualTo("s1");
    }

    @Test
    void withoutAClientOrHasCdpThereIsNoProfilerAndNothingIsCalled() {
        CdpTransport t = new CdpTransport(plainDriver(), null, new TraceConfig());
        assertThat(t.supports(Capability.CPU_PROFILE)).isFalse();
        assertThat(t.supports(Capability.COVERAGE)).isFalse();
        t.startCpu();
        t.startCoverage();
        assertThat(t.stopCpu()).isNull();
        assertThat(t.stopCoverage()).isNull();
        // a client and no HasCdp (a session Selenium does not augment) still serves both
        CdpTransport c = new CdpTransport(plainDriver(), client, new TraceConfig());
        assertThat(c.supports(Capability.CPU_PROFILE)).isTrue();
        c.startCpu();
        assertThat(c.stopCpu()).contains("(root)");
    }

    @Test
    void noClientFallsBackToHasCdpAsBefore() {
        AtomicInteger calls = new AtomicInteger();
        WebDriver local = (WebDriver) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, HasCdp.class },
                (p, m, a) -> {
                    if ("executeCdpCommand".equals(m.getName())) {
                        calls.incrementAndGet();
                        return "Profiler.stop".equals(a[0]) ? map("profile", map("nodes", List.of())) : map();
                    }
                    return null;
                });
        CdpTransport t = new CdpTransport(local, null, new TraceConfig());
        assertThat(t.supports(Capability.CPU_PROFILE)).isTrue();
        t.startCpu();
        assertThat(t.stopCpu()).isEqualTo("{\"nodes\":[]}");
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void aProfilerMethodChromeDroppedDegradesThatFeatureOnce() {
        server.on("Profiler.start", (p, s) -> new FakeCdpServer.Error(-32601, "'Profiler.start' wasn't found"));
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        java.io.PrintStream old = System.out;
        System.setOut(new java.io.PrintStream(buf, true));
        CdpTransport t = new CdpTransport(edgeGridDriver(), client, new TraceConfig());
        try {
            t.startCpu();
            assertThat(t.supports(Capability.CPU_PROFILE)).isFalse();
            t.startCpu();                                   // off: no second call
            assertThat(t.stopCpu()).isNull();
            assertThat(t.supports(Capability.COVERAGE)).isTrue();   // only that feature
        } finally {
            System.setOut(old);
        }
        assertThat(server.calls("Profiler.start")).hasSize(1);
        assertThat(buf.toString().split("WARNING", -1).length - 1).isEqualTo(1);
        assertThat(ParityMatrix.degraded()).containsEntry("CPU_PROFILE", "Profiler.start: method not found");
    }

    // --- verifier round ---

    /** A CSS method Chrome dropped turns CSS coverage off, not JS coverage (as the separate HasCdp try blocks did). */
    @Test
    void aDroppedCssMethodKeepsJsCoverage() throws Exception {
        server.on("CSS.startRuleUsageTracking", (p, s) -> new FakeCdpServer.Error(-32601, "'CSS.startRuleUsageTracking' wasn't found"));
        java.io.PrintStream old = System.out, oldErr = System.err;
        System.setOut(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true));
        System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true));
        try {
            CdpTransport t = new CdpTransport(edgeGridDriver(), client, new TraceConfig());
            t.startCoverage();
            JsonNode n = OM.readTree(t.stopCoverage());
            assertThat(n.get("js").get(0).get("url").asText()).isEqualTo("http://x/a.js");
            assertThat(n.has("css")).isFalse();
            CdpTransport next = new CdpTransport(edgeGridDriver(), client, new TraceConfig());   // the next script
            assertThat(next.supports(Capability.COVERAGE)).isTrue();
            next.startCoverage();
            assertThat(OM.readTree(next.stopCoverage()).has("js")).isTrue();
            assertThat(server.calls("CSS.startRuleUsageTracking")).hasSize(1);                 // CSS stays off: not asked again
        } finally {
            System.setOut(old);
            System.setErr(oldErr);
        }
        assertThat(ParityMatrix.degraded()).containsOnlyKeys(CdpTransport.COVERAGE_CSS);
    }

    /** A profiler that was started is stopped, even when CPU_PROFILE was degraded meanwhile (by another session). */
    @Test
    void aStartedProfilerIsAlwaysStopped() {
        CdpTransport t = new CdpTransport(edgeGridDriver(), client, new TraceConfig());
        t.startCpu();
        ParityMatrix.degrade("CPU_PROFILE", "Profiler.start", "method not found", null);
        assertThat(t.stopCpu()).contains("(root)");
        assertThat(server.calls("Profiler.stop")).hasSize(1);
        assertThat(t.stopCpu()).isNull();                                   // not started again: nothing sent
        assertThat(server.calls("Profiler.stop")).hasSize(1);
    }

    /** The whole-profile answers wait like Selenium's HTTP read timeout did, not the 10 s per-command CDP timeout. */
    @Test
    void profileResultsGetTheLongTimeout() {
        assertThat(CdpTransport.PROFILE_TIMEOUT).isGreaterThanOrEqualTo(Duration.ofMinutes(3));
        server.on("Profiler.stop", (p, s) -> {
            try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return map("profile", map("nodes", List.of()));
        });
        System.setProperty("gatf.cdp.timeoutMs", "100");
        try (CdpClient shortClient = CdpClient.open(server.uri(), Collections.<String, String>emptyMap(), Duration.ofSeconds(5)).attach("T1")) {
            CdpTransport t = new CdpTransport(edgeGridDriver(), shortClient, new TraceConfig());
            t.startCpu();
            assertThat(t.stopCpu()).isEqualTo("{\"nodes\":[]}");
        } finally {
            System.clearProperty("gatf.cdp.timeoutMs");
        }
    }

    /** "Degraded in this run": a new selenium run (configtool, schedules: same JVM) starts with nothing degraded. */
    @Test
    void aNewRunStartsWithNothingDegraded() {
        ParityMatrix.degrade("CPU_PROFILE", "Profiler.start", "method not found", null);
        com.gatf.executor.core.GatfTestCaseExecutorUtil u = new com.gatf.executor.core.GatfTestCaseExecutorUtil();
        try {
            u.doSeleniumTest(new GatfExecutorConfig(), null);   // an empty config fails after the run start: fine here
        } catch (Throwable expected) { /* no scripts, no context */ }
        assertThat(ParityMatrix.degraded()).isEmpty();
    }

    // --- degraded features are visible ---

    private static BrowserControl inertBrowser() {
        return (BrowserControl) Proxy.newProxyInstance(CdpProfilerPortTest.class.getClassLoader(), new Class<?>[] { BrowserControl.class },
                (p, m, a) -> {
                    if (m.isDefault()) return InvocationHandler.invokeDefault(p, m, a);
                    return m.getReturnType() == boolean.class ? Boolean.FALSE : null;
                });
    }

    private static JsonNode metadata(Path zip) throws Exception {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            return OM.readTree(z.getInputStream(z.getEntry("metadata.json")));
        }
    }

    @Test
    void theTraceHeaderListsDegradedFeaturesOnlyWhenThereAreSome(@TempDir Path dir) throws Exception {
        TraceRecorder clean = TraceRecorder.attach(inertBrowser(), new TraceConfig().setEnableTrace(true), dir.resolve(".trace/a"), "a.sel", "chrome");
        assertThat(metadata(clean.writeZip(dir.resolve("out/a-trace.zip"), "passed")).has("degraded")).isFalse();

        ParityMatrix.degrade("COVERAGE", "Profiler.startPreciseCoverage", "method not found", null);
        ParityMatrix.degrade("NETWORK", "Network.requestWillBeSent", "changed shape (no object \"request\")", null);
        TraceRecorder r = TraceRecorder.attach(inertBrowser(), new TraceConfig().setEnableTrace(true), dir.resolve(".trace/b"), "b.sel", "chrome");
        JsonNode m = metadata(r.writeZip(dir.resolve("out/b-trace.zip"), "passed"));
        assertThat(m.get("degraded").get("COVERAGE").asText()).isEqualTo("Profiler.startPreciseCoverage: method not found");
        assertThat(m.get("degraded").get("NETWORK").asText()).isEqualTo("Network.requestWillBeSent: changed shape (no object \"request\")");
        assertThat(m.get("outcome").asText()).isEqualTo("passed");
    }

    @Test
    void theSeleniumSummaryReportListsDegradedFeatures(@TempDir Path dir) throws Exception {
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setOutFilesBasePath(dir.toString());
        cfg.setOutFilesDir("out");
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(cfg);
        Files.createDirectories(dir.resolve("out/1"));
        ReportHandler.doSeleniumSummaryTestReport(1L, 0, "1", Collections.emptyMap(), Collections.emptyMap(), ctx, 1, "LRun");
        File data = dir.resolve("out/1/LRun-1-selenium-index.data.json").toFile();
        assertThat(OM.readTree(data).has("degraded")).isFalse();

        ParityMatrix.degrade("CPU_PROFILE", "Profiler.start", "method not found", null);
        ReportHandler.doSeleniumSummaryTestReport(1L, 0, "1", Collections.emptyMap(), Collections.emptyMap(), ctx, 1, "LRun");
        JsonNode n = OM.readTree(new String(Files.readAllBytes(data.toPath()), StandardCharsets.UTF_8));
        assertThat(n.get("type").asText()).isEqualTo("selenium-summary");
        @SuppressWarnings("unchecked")
        Map<String, Object> d = OM.convertValue(n.get("degraded"), Map.class);
        assertThat(d).containsOnly(Map.entry("CPU_PROFILE", "Profiler.start: method not found"));
    }
}
