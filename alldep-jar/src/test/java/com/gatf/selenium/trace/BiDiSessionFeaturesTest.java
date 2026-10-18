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

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.HasCapabilities;
import org.openqa.selenium.ImmutableCapabilities;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.bidi.HasBiDi;
import org.openqa.selenium.remote.RemoteWebElement;

/**
 * Δ212: the BiDi ports of initBrowser's CDP calls that are plain commands (cache, insecure certs, file upload), against
 * an in-process BiDi connection: BidiRaw sends through any object with a send(Command) method. The event-driven ports
 * (console, network log, tabs, netapix) need a browser: tools/smoke/trace-e2e.sh --protocol bidi.
 */
class BiDiSessionFeaturesTest {

    /** Stands in for Selenium's BiDi Handle: records each raw command, answers or fails. */
    static final class FakeHandle {
        final List<String> methods = new ArrayList<String>();
        final List<Map<String, Object>> params = new ArrayList<Map<String, Object>>();
        final Map<String, Object> answer = new HashMap<String, Object>();
        final List<String> failing = new ArrayList<String>();

        @SuppressWarnings("unused")
        private Object send(org.openqa.selenium.bidi.Command<?> c) {
            methods.add(c.getMethod());
            params.add(c.getParams());
            if (failing.contains(c.getMethod())) throw new IllegalStateException("unknown command " + c.getMethod());
            return answer;
        }
    }

    private static WebDriver driver(Object handle, Boolean insecure) {
        return (WebDriver) Proxy.newProxyInstance(BiDiSessionFeaturesTest.class.getClassLoader(),
                new Class<?>[] { WebDriver.class, HasBiDi.class, HasCapabilities.class }, (p, m, a) -> {
                    switch (m.getName()) {
                        case "maybeGetBiDi": return handle == null ? Optional.empty() : Optional.of(handle);
                        case "getCapabilities": return insecure == null ? new ImmutableCapabilities() : new ImmutableCapabilities("acceptInsecureCerts", insecure);
                        case "getWindowHandle": return "ctx-1";
                        case "hashCode": return System.identityHashCode(p);
                        case "equals": return p == a[0];
                        case "toString": return "fake-bidi-driver";
                        default: return null;
                    }
                });
    }

    @Test
    void cacheBypassOverBidi() {
        FakeHandle h = new FakeHandle();
        BiDiTransport t = new BiDiTransport(driver(h, true));
        assertThat(t.supportsSession(SessionFeature.CACHE_DISABLED)).isTrue();
        assertThat(t.disableCache()).isTrue();
        assertThat(h.methods).containsExactly("network.setCacheBehavior");
        assertThat(h.params.get(0)).containsEntry("cacheBehavior", "bypass");
        h.failing.add("network.setCacheBehavior");                                  // an older browser refuses it
        assertThat(t.disableCache()).isFalse();                                       // hybrid then asks CDP
    }

    @Test
    void insecureCertsFollowTheSessionCapability() {
        assertThat(new BiDiTransport(driver(new FakeHandle(), true)).supportsSession(SessionFeature.INSECURE_CERTS)).isTrue();
        assertThat(new BiDiTransport(driver(new FakeHandle(), true)).ignoreCertErrors()).isTrue();
        assertThat(new BiDiTransport(driver(new FakeHandle(), false)).ignoreCertErrors()).isFalse();
        assertThat(new BiDiTransport(driver(new FakeHandle(), null)).supportsSession(SessionFeature.INSECURE_CERTS)).isFalse();
    }

    @Test
    void uploadUsesInputSetFilesWithTheElementsSharedId() {
        FakeHandle h = new FakeHandle();
        BiDiTransport t = new BiDiTransport(driver(h, true));
        RemoteWebElement el = new RemoteWebElement();
        el.setId("el-7");
        assertThat(t.setFileInput(el, Arrays.asList("/tmp/a.txt", "/tmp/a.txt"))).isTrue();
        assertThat(h.methods).containsExactly("input.setFiles");
        Map<String, Object> p = h.params.get(0);
        assertThat(p).containsEntry("context", "ctx-1").containsEntry("files", Arrays.asList("/tmp/a.txt", "/tmp/a.txt"));
        Map<String, Object> ref = new LinkedHashMap<String, Object>();
        ref.put("sharedId", "el-7");
        assertThat(p).containsEntry("element", ref);
    }

    @Test
    void uploadFallsBackToClassicSendKeysWhenRefused() {
        FakeHandle h = new FakeHandle();
        h.failing.add("input.setFiles");                                              // e.g. an element inside a frame
        List<String> typed = new ArrayList<String>();
        WebElement el = (WebElement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { WebElement.class }, (p, m, a) -> {
            if (m.getName().equals("sendKeys")) typed.add(String.valueOf(((CharSequence[]) a[0])[0]));
            return null;
        });
        assertThat(new BiDiTransport(driver(h, true)).setFileInput(el, Arrays.asList("/x/1", "/x/2"))).isTrue();
        assertThat(typed).containsExactly("/x/1\n/x/2");
    }

    @Test
    void withoutASocketNothingIsSupportedOrSent() {
        BiDiTransport t = new BiDiTransport(driver(null, true));
        for (SessionFeature f : SessionFeature.values()) assertThat(t.supportsSession(f)).as(f.name()).isFalse();
        assertThat(t.disableCache()).isFalse();
        assertThat(t.ignoreCertErrors()).isFalse();
        assertThat(t.setFileInput(new RemoteWebElement(), Arrays.asList("/a"))).isFalse();
        assertThat(t.logConsole(x -> { })).isFalse();
        assertThat(t.logNetwork(x -> { })).isFalse();
        assertThat(t.trackTabs(null)).isFalse();
        assertThat(t.captureResponses(null)).isFalse();
    }

    @Test
    void netapixCollectorExistsOnlyWhileAStepWaits() {
        FakeHandle h = new FakeHandle();
        h.answer.put("collector", "c-1");
        BiDiTransport t = new BiDiTransport(driver(h, true));
        t.responseCaptureWindow(true);                     // not capturing: nothing sent
        assertThat(h.methods).isEmpty();
        t.tapOn = true;                                    // as captureResponses leaves it (its event module needs a real socket)
        t.responseCaptureWindow(true);
        t.responseCaptureWindow(true);                     // one collector per window
        assertThat(h.methods).containsExactly("network.addDataCollector");
        assertThat(h.params.get(0)).containsEntry("maxEncodedDataSize", BiDiTransport.TAP_MAX_BODY);
        t.responseCaptureWindow(false);                    // removing it frees every body it kept
        t.responseCaptureWindow(false);
        assertThat(h.methods).containsExactly("network.addDataCollector", "network.removeDataCollector");
        assertThat(h.params.get(1)).containsEntry("collector", "c-1");
        t.responseCaptureWindow(true);                     // close() removes an open window's collector too
        t.close();
        assertThat(h.methods).containsExactly("network.addDataCollector", "network.removeDataCollector",
                "network.addDataCollector", "network.removeDataCollector");
        t.responseCaptureWindow(true);                     // closed: capturing is off
        assertThat(h.methods).hasSize(4);
    }

    @Test
    void netapixCollectorRefusedIsNotFatal() {
        FakeHandle h = new FakeHandle();
        h.failing.add("network.addDataCollector");
        BiDiTransport t = new BiDiTransport(driver(h, true));
        t.tapOn = true;
        t.responseCaptureWindow(true);                     // the match is then reported with status + headers only
        t.responseCaptureWindow(false);
        assertThat(h.methods).containsExactly("network.addDataCollector");
    }

    @Test
    void transportsSessionAndCdpUsable() {
        WebDriver d = driver(new FakeHandle(), true);
        assertThat(Transports.cdpUsable(d)).isFalse();                                 // no DevTools at all
        assertThat(Transports.session(d, "none")).isNull();
        assertThat(Transports.session(d, null)).isNull();
        assertThat(Transports.session(d, "bidi")).isInstanceOf(BiDiTransport.class);
        assertThat(Transports.session(d, "hybrid")).isInstanceOf(BiDiTransport.class); // no usable CDP: BiDi alone
        assertThat(Transports.create(d, new TraceConfig().setProtocol("auto"))).isInstanceOf(BiDiTransport.class);
    }
}
