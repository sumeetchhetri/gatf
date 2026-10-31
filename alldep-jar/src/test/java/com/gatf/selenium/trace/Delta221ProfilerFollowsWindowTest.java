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
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchWindowException;
import org.openqa.selenium.WebDriver;

import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.FakeCdpServer;

/**
 * Δ221: CPU profile and coverage follow the script's current window (a Chromium window handle is its CDP target id),
 * as chromedriver's goog/cdp/execute did: two tabs on the fake CDP server, GATF attached to T1, the browser session
 * following T2.
 */
class Delta221ProfilerFollowsWindowTest {

    private FakeCdpServer server;
    private CdpClient client;
    /** The driver's current window handle; null makes getWindowHandle throw (a closed window). */
    private final AtomicReference<String> window = new AtomicReference<>("T1");

    @BeforeEach
    void start() throws Exception {
        ParityMatrix.resetDegraded();
        server = new FakeCdpServer();
        for (String m : new String[] { "Profiler.enable", "Profiler.start", "Profiler.startPreciseCoverage", "DOM.enable", "CSS.enable",
                "CSS.startRuleUsageTracking", "Runtime.runIfWaitingForDebugger" }) {
            server.on(m, (p, s) -> map());
        }
        server.on("Profiler.stop", (p, s) -> map("profile", map("nodes", List.of(), "page", s)));
        server.on("Profiler.takePreciseCoverage", (p, s) -> map("result", List.of(map("url", "page " + s))));
        server.on("CSS.stopRuleUsageTracking", (p, s) -> map("ruleUsage", List.of(map("styleSheetId", s))));
        client = CdpClient.open(server.uri(), Collections.<String, String>emptyMap(), Duration.ofSeconds(5)).attach("T1");
        // a second tab the browser session auto-attached (window.open, or `tab` in a script)
        server.emit("Target.attachedToTarget", map("sessionId", "S-T2", "targetInfo", map("targetId", "T2", "type", "page", "url", "http://x/2")), null);
        long until = System.currentTimeMillis() + 5000;
        while (!client.targets().containsKey("T2") && System.currentTimeMillis() < until) Thread.sleep(10);
        assertThat(client.targets()).containsEntry("T2", "S-T2");
    }

    @AfterEach
    void stop() throws Exception {
        client.close();
        server.close();
        ParityMatrix.resetDegraded();
    }

    private WebDriver driver() {
        return (WebDriver) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebDriver.class, JavascriptExecutor.class },
                (p, m, a) -> {
                    if ("getWindowHandle".equals(m.getName())) {
                        String w = window.get();
                        if (w == null) throw new NoSuchWindowException("no such window");
                        return w;
                    }
                    return "toString".equals(m.getName()) ? "chrome" : null;
                });
    }

    private String lastSession(String method) {
        List<java.util.Map<String, Object>> c = server.calls(method);
        assertThat(c).as(method).isNotEmpty();
        return String.valueOf(c.get(c.size() - 1).get("sessionId"));
    }

    @Test
    void afterATabSwitchTheProfileIsOfTheTabTheScriptIsOn() {
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        window.set("T2");
        t.startCpu();
        assertThat(lastSession("Profiler.enable")).isEqualTo("S-T2");
        assertThat(lastSession("Profiler.start")).isEqualTo("S-T2");
        assertThat(t.stopCpu()).contains("S-T2");
        assertThat(lastSession("Profiler.stop")).isEqualTo("S-T2");
    }

    @Test
    void anOlderChromedriverHandleWithTheCdwindowPrefixIsFollowed() {
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        window.set("CDwindow-T2");
        assertThat(t.windowSession()).isEqualTo("S-T2");
    }

    @Test
    void coverageFollowsTheWindowToo() {
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        window.set("T2");
        t.startCoverage();
        for (String m : new String[] { "Profiler.startPreciseCoverage", "DOM.enable", "CSS.enable", "CSS.startRuleUsageTracking" }) {
            assertThat(lastSession(m)).as(m).isEqualTo("S-T2");
        }
        String cov = t.stopCoverage();
        assertThat(cov).contains("page S-T2").contains("\"styleSheetId\":\"S-T2\"");
    }

    @Test
    void onTheAttachedPageNothingChanges() {
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        t.startCpu();
        assertThat(t.stopCpu()).contains("S-T1");
        assertThat(lastSession("Profiler.start")).isEqualTo("S-T1");
    }

    @Test
    void aProfilerStartedOnOneTabIsStoppedThereAfterASwitch() {
        // goog/cdp/execute sent Profiler.stop to the new tab, which never started one, and the profile was lost
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        t.startCpu();
        t.startCoverage();
        window.set("T2");
        assertThat(t.stopCpu()).contains("S-T1");
        assertThat(lastSession("Profiler.stop")).isEqualTo("S-T1");
        assertThat(t.stopCoverage()).contains("page S-T1");
        assertThat(lastSession("CSS.stopRuleUsageTracking")).isEqualTo("S-T1");
    }

    @Test
    void anUnknownOrClosedWindowUsesTheAttachedPage() {
        CdpTransport t = new CdpTransport(driver(), client, new TraceConfig());
        window.set("T9");   // a window the client does not follow
        assertThat(t.windowSession()).isEqualTo("S-T1");
        window.set(null);   // getWindowHandle throws
        assertThat(t.windowSession()).isEqualTo("S-T1");
        t.startCpu();
        assertThat(lastSession("Profiler.start")).isEqualTo("S-T1");
    }
}
