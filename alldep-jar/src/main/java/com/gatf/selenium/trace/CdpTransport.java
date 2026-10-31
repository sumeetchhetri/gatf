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

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.codec.binary.Base64;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chromium.HasCdp;

import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.CdpClients;
import com.gatf.selenium.cdp.CdpException;

/**
 * CDP implementation of {@link BrowserControl} over the session's {@link CdpClient} (Δ214: GATF's own
 * version-neutral client; commands and events by method name, no selenium-devtools-vNN binding). The
 * commands and event fields are the ones the typed bindings used before, so the output is unchanged.
 *
 * Reuses the client initBrowser opened and only ADDS listeners; {@link #disableNetwork()} /
 * {@link #disableConsole()} flip volatile flags that the listener bodies check, and {@link #close()}
 * also removes this transport's own listeners. Never throws upward: a recorder must not break a test run.
 *
 * Δ214 per-feature degrade: when Chrome answers -32601 (method not found) to a feature's command, or an
 * event the feature needs arrives in a changed shape, that one feature is turned off for the run with one
 * warning ({@link ParityMatrix#degrade}); {@link #supports} / {@link #supportsSession} then say no, so a
 * hybrid session serves it over BiDi where it can. The test is never failed for it.
 *
 * @author Sumeet Chhetri
 */
public final class CdpTransport implements BrowserControl {

    private final WebDriver driver;
    private final CdpClient cdp;
    private final TraceConfig cfg;
    private final ConcurrentHashMap<String, Boolean> reqIds = new ConcurrentHashMap<>();
    private final List<Runnable> removers = new java.util.concurrent.CopyOnWriteArrayList<>();   // this transport's listeners

    private volatile boolean networkOn = false;
    private volatile boolean consoleOn = false;
    private volatile boolean videoOn = false;
    private volatile NetworkListener netListener;
    private volatile com.gatf.selenium.route.RouteTable routes;   // M4
    private volatile boolean routesOn = false;
    private boolean routeListenerAdded = false;
    private boolean routesKeepResponseStage = false;
    private volatile ConsoleListener conListener;
    private volatile VideoListener videoListener;

    private static final String VITALS_JS =
        "return JSON.stringify((function(){var o={};try{" +
        "var n=performance.getEntriesByType('navigation')[0];" +
        "if(n){o.ttfb=n.responseStart;o.domContentLoaded=n.domContentLoadedEventEnd;o.load=n.loadEventEnd;o.domInteractive=n.domInteractive;}" +
        "var p=performance.getEntriesByType('paint');" +
        "for(var i=0;i<p.length;i++){if(p[i].name==='first-contentful-paint')o.fcp=p[i].startTime;if(p[i].name==='first-paint')o.fp=p[i].startTime;}" +
        "var l=performance.getEntriesByType('largest-contentful-paint');" +
        "if(l&&l.length){o.lcp=l[l.length-1].startTime;}" +
        "}catch(e){o.error=String(e);}return o;})());";

    CdpTransport(WebDriver driver, CdpClient cdp, TraceConfig cfg) {
        this.driver = driver;
        this.cdp = cdp;
        this.cfg = cfg;
    }

    // --- Δ214: CDP by method name, with per-feature degrade ---

    /** An event the feature needs arrived without a field it reads (Chrome changed the event). */
    static final class ShapeChanged extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ShapeChanged(String what) { super(what); }
    }

    /** {@code feature}'s command on the session; a method Chrome does not have turns the feature off (one warning). */
    private Map<String, Object> call(String feature, String method, Map<String, ?> params) {
        try {
            return cdp.send(method, params);
        } catch (CdpException e) {
            if (e.methodNotFound()) ParityMatrix.degrade(feature, method, "method not found", System.out::println);
            throw e;
        }
    }

    /** Listen to {@code event} for {@code feature}: a changed event shape turns the feature off (one warning). */
    private void listen(final String feature, final String event, final java.util.function.Consumer<Map<String, Object>> l) {
        removers.add(cdp.on(event, ev -> {
            if (ParityMatrix.degraded(feature)) return;
            try {
                l.accept(ev);
            } catch (ShapeChanged e) {
                ParityMatrix.degrade(feature, event, "changed shape (" + e.getMessage() + ")", System.out::println);
            }
        }));
    }

    private boolean off(String feature) {
        return ParityMatrix.degraded(feature);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Map<String, Object> m, String k) {
        Object o = m == null ? null : m.get(k);
        if (!(o instanceof Map)) throw new ShapeChanged("no object '" + k + "'");
        return (Map<String, Object>) o;
    }

    static String str(Map<String, Object> m, String k) {
        Object o = m == null ? null : m.get(k);
        if (o == null || o instanceof Map || o instanceof List) throw new ShapeChanged("no string '" + k + "'");
        return String.valueOf(o);
    }

    static String optStr(Map<String, Object> m, String k) {
        Object o = m == null ? null : m.get(k);
        return o == null ? null : String.valueOf(o);
    }

    static Integer optInt(Map<String, Object> m, String k) {
        Object o = m == null ? null : m.get(k);
        return o instanceof Number ? Integer.valueOf(((Number) o).intValue()) : null;
    }

    @Override
    public boolean supports(Capability c) {
        if (off(c.name())) return false;   // Δ214: degraded for this run
        switch (c) {
            case NETWORK:
            case CONSOLE:
            case METRICS:
            case RESPONSE_BODY: return cdp != null;
            case DOM_SNAPSHOT:  return driver instanceof JavascriptExecutor;
            case DOM_SNAPSHOT_RICH: return driver instanceof JavascriptExecutor;   // H2: DOMSnapshot via HasCdp, else script
            case SCREENSHOT:    return driver instanceof TakesScreenshot;
            case CPU_PROFILE:
            case COVERAGE:      return cdp != null || driver instanceof HasCdp;   // Δ216: by method name over the CdpClient
            case SCREENCAST:    return cdp != null && driver instanceof HasCdp;
            case PRINT_PDF:     return driver instanceof HasCdp || driver instanceof org.openqa.selenium.PrintsPage;
            case ROUTE:         return cdp != null;
            default:            return false;
        }
    }

    @Override
    public void enableNetwork(NetworkListener l) {
        if (cdp == null || off(Capability.NETWORK.name())) return;
        this.netListener = l;
        this.networkOn = true;
        final String f = Capability.NETWORK.name();
        try { call(f, "Network.enable", new HashMap<String, Object>()); } catch (CdpException e) { return; }   // all defaults, as before
        listen(f, "Network.requestWillBeSent", ev -> {
            if (!networkOn || netListener == null) return;
            Map<String, Object> req = obj(ev, "request");
            String id = str(ev, "requestId"), url = str(req, "url"), method = str(req, "method");
            try {
                netListener.onRequest(id, url, method, headers(req.get("headers")), System.currentTimeMillis());
            } catch (RuntimeException ignored) {}
        });
        listen(f, "Network.responseReceived", ev -> {
            if (!networkOn || netListener == null) return;
            String rid = str(ev, "requestId");
            Map<String, Object> res = obj(ev, "response");
            reqIds.put(rid, Boolean.TRUE);           // keep the id for the body fetch
            Integer st = optInt(res, "status");
            try {
                netListener.onResponse(rid, st == null ? 0 : st.intValue(), optStr(res, "statusText"),
                        optStr(res, "mimeType"), headers(res.get("headers")), System.currentTimeMillis());
            } catch (RuntimeException ignored) {}
        });
        listen(f, "Network.loadingFinished", ev -> {
            if (!networkOn || netListener == null) return;
            String rid = str(ev, "requestId");
            Object n = ev.get("encodedDataLength");
            try {
                netListener.onFinished(rid, n instanceof Number ? ((Number) n).longValue() : -1, System.currentTimeMillis());
            } catch (RuntimeException ignored) {}
        });
        listen(f, "Network.loadingFailed", ev -> {
            if (!networkOn || netListener == null) return;
            String rid = str(ev, "requestId");
            try {
                netListener.onFailed(rid, String.valueOf(ev.get("errorText")), System.currentTimeMillis());
            } catch (RuntimeException ignored) {}
        });
    }

    @Override
    public void disableNetwork() { this.networkOn = false; }

    @Override
    public void enableConsole(ConsoleListener l) {
        if (cdp == null || off(Capability.CONSOLE.name())) return;
        this.conListener = l;
        this.consoleOn = true;
        final String f = Capability.CONSOLE.name();
        try { call(f, "Log.enable", new HashMap<String, Object>()); } catch (Exception ignored) {}
        listen(f, "Log.entryAdded", ev -> {
            if (!consoleOn || conListener == null) return;
            Map<String, Object> e = obj(ev, "entry");
            String level = str(e, "level"), text = optStr(e, "text");
            try {
                conListener.onEntry(System.currentTimeMillis(), level, text, optStr(e, "url"), optInt(e, "lineNumber"), "log");
            } catch (RuntimeException ignored) {}
        });
        try { call(f, "Runtime.enable", new HashMap<String, Object>()); } catch (Exception ignored) {}
        listen(f, "Runtime.consoleAPICalled", ev -> {
            if (!consoleOn || conListener == null) return;
            String type = str(ev, "type");
            String text = argsToText(ev.get("args"));
            try {
                conListener.onEntry(System.currentTimeMillis(), type, text, null, null, "console-api");
            } catch (RuntimeException ignored) {}
        });
    }

    @Override
    public void disableConsole() { this.consoleOn = false; }

    /**
     * H3 (Δ153): Target.createBrowserContext / createTarget / disposeBrowserContext. Chromium refuses these on a page
     * target ("Not allowed"), so they go over their own browser-level connection (no session id), opened on first use
     * from the session's se:cdp / debuggerAddress and closed by {@code ContextOps.close()}.
     */
    @Override
    public com.gatf.selenium.context.ContextOps contextOps() {
        if (!(driver instanceof org.openqa.selenium.HasCapabilities)) return null;
        final java.util.concurrent.atomic.AtomicReference<CdpClient> conn = new java.util.concurrent.atomic.AtomicReference<>();
        com.gatf.selenium.context.ContextOps.Sender s = (m, p) -> {
            CdpClient c = conn.get();
            if (c == null || !c.isOpen()) {
                c = CdpClients.browser(driver);   // Δ214: a browser-level client of its own (no page attached)
                conn.set(c);
            }
            return c.sendTo(null, m, p, java.time.Duration.ofSeconds(30));
        };
        return com.gatf.selenium.context.ContextCalls.cdp(s, () -> {
            CdpClient c = conn.getAndSet(null);
            if (c != null) {
                try { c.close(); } catch (Exception ignored) {}
            }
        });
    }

    @Override
    public String captureDomSnapshot() {
        try {
            if (driver instanceof JavascriptExecutor) {
                Object html = ((JavascriptExecutor) driver).executeScript("return document.documentElement.outerHTML");
                return html == null ? null : String.valueOf(html);
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** H2 (Δ146): CDP DOMSnapshot.captureSnapshot (+ page CSSOM/targets by script); the script serializer when the
     *  driver has no raw CDP channel or the command fails. Never throws. */
    @Override
    public RichSnapshot captureRichSnapshot(List<Object> targets, List<String> marks) {
        if (!(driver instanceof JavascriptExecutor)) return null;
        try {
            final JavascriptExecutor js = (JavascriptExecutor) driver;
            DomCapture.ScriptRunner run = args -> js.executeScript(DomCapture.META_JS, args);
            DomCapture.Caps caps = DomCapture.Caps.of(cfg);
            if (driver instanceof HasCdp) {
                try {
                    Object meta = DomCapture.runMeta(run, targets, marks, false, caps);
                    Map<String, Object> snap = ((HasCdp) driver).executeCdpCommand("DOMSnapshot.captureSnapshot", DomCapture.cdpParams());
                    RichSnapshot r = DomCapture.fromCdp(snap, meta, marks, targets == null ? 0 : targets.size(), caps);
                    if (r != null) return r;
                } catch (Exception cdpFailed) { /* fall through to the script serializer */ }
            }
            return DomCapture.captureByScript(run, targets, marks, caps);
        } catch (Exception e) {
            return null;
        }
    }

    /** Δ146a: lite = the sanitizing script serializer without stylesheets (never raw outerHTML). Never throws. */
    @Override
    public RichSnapshot captureLiteSnapshot(java.util.List<Object> targets, java.util.List<String> marks) {
        if (!(driver instanceof JavascriptExecutor)) return null;
        try {
            final JavascriptExecutor js = (JavascriptExecutor) driver;
            return DomCapture.captureLite(args -> js.executeScript(DomCapture.META_JS, args), targets, marks, DomCapture.Caps.of(cfg));
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public byte[] captureScreenshot() {
        try {
            if (driver instanceof TakesScreenshot) {
                return ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Override
    public byte[] fetchBody(String requestId) {
        try {
            if (cdp == null || !reqIds.containsKey(requestId)) return null;
            Map<String, Object> r = cdp.send("Network.getResponseBody", CdpClient.params("requestId", requestId));
            Object body = r.get("body");
            if (body == null) return null;
            return Boolean.TRUE.equals(r.get("base64Encoded")) ? Base64.decodeBase64(String.valueOf(body))
                    : String.valueOf(body).getBytes(StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;   // body no longer available (evicted) — HAR keeps the entry, drops the body
        }
    }

    @Override
    public void close() {
        if (routesOn) disableRoutes();   // no Fetch interception may outlive the transport (the session can be kept for reuse)
        this.networkOn = false;
        this.consoleOn = false;
        this.netListener = null;
        this.conListener = null;
        this.reqIds.clear();
        for (Runnable r : removers) {   // Δ214: this transport's listeners go; the shared client stays open
            try { r.run(); } catch (RuntimeException ignored) {}
        }
        removers.clear();
        routeListenerAdded = false;
        vitalsListenerAdded = false;
    }

    @Override
    public void enableMetrics() {
        if (cdp == null) return;
        try { call(Capability.METRICS.name(), "Performance.enable", new HashMap<String, Object>()); } catch (Exception ignored) {}
    }

    @Override
    public void disableMetrics() {
        if (cdp == null) return;
        try { cdp.send("Performance.disable", new HashMap<String, Object>()); } catch (Exception ignored) {}
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Number> sampleMetrics() {
        Map<String, Number> out = new LinkedHashMap<>();
        if (cdp == null || off(Capability.METRICS.name())) return out;
        try {
            Object ms = call(Capability.METRICS.name(), "Performance.getMetrics", new HashMap<String, Object>()).get("metrics");
            if (ms instanceof List) for (Object o : (List<Object>) ms) {
                if (!(o instanceof Map)) continue;
                Object n = ((Map<String, Object>) o).get("name"), v = ((Map<String, Object>) o).get("value");
                if (n != null && v instanceof Number) out.put(String.valueOf(n), (Number) v);
            }
        } catch (Exception ignored) {}
        return out;
    }

    @Override
    public String readWebVitals() {
        try {
            if (driver instanceof JavascriptExecutor) {
                try {   // Q9: async script so LCP/CLS (observer-only entries) are included
                    Object a = ((JavascriptExecutor) driver).executeAsyncScript(WebVitals.ASYNC_JS);
                    if (a != null) return String.valueOf(a);
                } catch (Exception ignored) {}
                Object r = ((JavascriptExecutor) driver).executeScript(VITALS_JS);
                return r == null ? null : String.valueOf(r);
            }
        } catch (Exception ignored) {}
        return null;
    }

    // --- Q9: per-navigation vitals. Runtime.addBinding gives the page an out-of-band sink (bindingCalled events on
    // this DevTools session), so a page's entry arrives as it is left, cross-origin navigations included. ---
    private volatile java.util.function.Consumer<String> vitalsSink;
    private volatile Object vitalsScriptId;
    private boolean vitalsListenerAdded = false;

    @Override
    public synchronized boolean enablePageVitals(java.util.function.Consumer<String> sink) {
        if (cdp == null || !(driver instanceof HasCdp) || !(driver instanceof JavascriptExecutor)) return false;
        try {
            try { cdp.send("Runtime.enable", new HashMap<String, Object>()); } catch (Exception ignored) {}
            Map<String, Object> b = new HashMap<>();
            b.put("name", WebVitals.SINK);
            cdp.send("Runtime.addBinding", b);
            if (!vitalsListenerAdded) {
                vitalsListenerAdded = true;
                removers.add(cdp.on("Runtime.bindingCalled", ev -> {
                    java.util.function.Consumer<String> s = vitalsSink;
                    if (s == null || !WebVitals.SINK.equals(ev.get("name"))) return;
                    try { s.accept(optStr(ev, "payload")); } catch (Exception ignored) {}
                }));
            }
            vitalsSink = sink;
            Map<String, Object> a = new HashMap<>();
            a.put("source", WebVitals.PRELOAD_JS);
            vitalsScriptId = ((HasCdp) driver).executeCdpCommand("Page.addScriptToEvaluateOnNewDocument", a).get("identifier");
        } catch (Exception e) {
            vitalsSink = null;
            return false;
        }
        try { ((JavascriptExecutor) driver).executeScript(WebVitals.PRELOAD_JS); } catch (Exception ignored) {}
        return true;
    }

    @Override
    public String drainPageVitals() {
        try {
            if (driver instanceof JavascriptExecutor) {
                Object r = ((JavascriptExecutor) driver).executeScript(WebVitals.DRAIN_JS);
                return r == null ? null : String.valueOf(r);
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Override
    public synchronized void disablePageVitals() {
        vitalsSink = null;
        Object id = vitalsScriptId;
        vitalsScriptId = null;
        try {
            if (id != null) {
                Map<String, Object> a = new HashMap<>();
                a.put("identifier", id);
                ((HasCdp) driver).executeCdpCommand("Page.removeScriptToEvaluateOnNewDocument", a);
            }
        } catch (Exception ignored) {}
        try {
            Map<String, Object> b = new HashMap<>();
            b.put("name", WebVitals.SINK);
            if (cdp != null) cdp.send("Runtime.removeBinding", b);
        } catch (Exception ignored) {}
    }

    // --- G10: print-to-PDF via raw CDP Page.printToPDF, falling back to the W3C classic print command ---
    @Override
    public byte[] printPdf() {
        try {
            if (driver instanceof HasCdp) {
                Map<String, Object> args = new HashMap<>();
                args.put("printBackground", true);
                Object data = ((HasCdp) driver).executeCdpCommand("Page.printToPDF", args).get("data");
                if (data != null) return java.util.Base64.getDecoder().decode(String.valueOf(data));
            }
        } catch (Exception ignored) {}
        try {
            if (driver instanceof org.openqa.selenium.PrintsPage) {
                return java.util.Base64.getDecoder().decode(((org.openqa.selenium.PrintsPage) driver)
                        .print(new org.openqa.selenium.print.PrintOptions()).getContent());
            }
        } catch (Exception ignored) {}
        return null;
    }

    // --- CPU profile + coverage, serialized generically. Δ216: over the session's CdpClient by method name (an Edge
    // Grid answers HasCdp's goog/cdp/execute with "unknown command"); HasCdp only when there is no client. ---

    /**
     * Δ216: one CPU / coverage command: the CdpClient (method-not-found degrades {@code feature}), else HasCdp. Δ221: on
     * {@code session}, the page the script is on ({@link #windowSession()}).
     */
    private Map<String, Object> profiler(String session, String feature, String method, Map<String, Object> params) {
        if (cdp == null) return ((HasCdp) driver).executeCdpCommand(method, params);
        try {
            return cdp.sendTo(session, method, params, CdpClient.defaultTimeout());
        } catch (CdpException e) {
            if (e.methodNotFound()) ParityMatrix.degrade(feature, method, "method not found", System.out::println);
            throw e;
        }
    }

    /**
     * Δ221: the page session of the driver's current window, so CPU profile and coverage follow a tab or window switch
     * as chromedriver's {@code goog/cdp/execute} did (a Chromium window handle is its CDP target id): GATF's attached page,
     * or a tab the client follows ({@link CdpClient#targets()}). The attached page when the handle can't be read or is
     * not followed, as before.
     */
    String windowSession() {
        if (cdp == null) return null;
        String h = null;
        try { h = driver == null ? null : driver.getWindowHandle(); } catch (RuntimeException e) { /* closed window: the attached page */ }
        if (h != null && h.startsWith("CDwindow-")) h = h.substring(9);   // older chromedriver handles
        if (h == null || h.equals(cdp.targetId())) return cdp.sessionId();
        String s = cdp.targets().get(h);
        return s != null ? s : cdp.sessionId();
    }

    /**
     * Δ221: where a started profiler is stopped: the page the script is on when the profiler runs there, else the page
     * it was started on (Profiler.stop on a page that never started one fails, and the profile would be lost).
     */
    private String stopSession(String startedOn) {
        String now = windowSession();
        return startedOn == null || startedOn.equals(now) ? now : startedOn;
    }

    /**
     * Δ216: the commands that hand back a whole profile or coverage report can take long on a large page: they get
     * {@link #PROFILE_TIMEOUT} (Selenium's HTTP read timeout, which bounded them over HasCdp), not the per-command one.
     */
    private Map<String, Object> profilerResult(String session, String feature, String method) {
        if (cdp == null) return ((HasCdp) driver).executeCdpCommand(method, new HashMap<>());
        try {
            return cdp.sendTo(session, method, new HashMap<String, Object>(), PROFILE_TIMEOUT);
        } catch (CdpException e) {
            if (e.methodNotFound()) ParityMatrix.degrade(feature, method, "method not found", System.out::println);
            throw e;
        }
    }

    static final java.time.Duration PROFILE_TIMEOUT = java.time.Duration.ofMinutes(3);

    /** Δ216: CSS rule usage degrades on its own, so a Chrome that drops a CSS method keeps JS coverage. */
    static final String COVERAGE_CSS = "COVERAGE_CSS";

    private volatile boolean cpuStarted, jsCoverageStarted, cssCoverageStarted;
    /** Δ221: the page session each was started on (null over HasCdp or before a start). */
    private volatile String cpuSession, jsCoverageSession, cssCoverageSession;

    /** Δ216: CPU / coverage can be served: a CdpClient (any Chromium, Grid or local), or a raw HasCdp channel. */
    private boolean profilerUsable(String feature) {
        return !off(feature) && (cdp != null || driver instanceof HasCdp);
    }

    @Override
    public void startCpu() {
        final String f = Capability.CPU_PROFILE.name();
        if (!profilerUsable(f)) return;
        try {
            String s = windowSession();   // Δ221: the page the script is on
            profiler(s, f, "Profiler.enable", new HashMap<>());
            profiler(s, f, "Profiler.start", new HashMap<>());
            cpuSession = s;
            cpuStarted = true;
        } catch (Exception ignored) {}
    }

    @Override
    public String stopCpu() {
        final String f = Capability.CPU_PROFILE.name();
        if (!cpuStarted && !profilerUsable(f)) return null;   // a started profiler is always stopped
        String s = stopSession(cpuStarted ? cpuSession : null);   // Δ221
        cpuStarted = false;
        cpuSession = null;
        try {
            Map<String, Object> r = profilerResult(s, f, "Profiler.stop");
            Object profile = r == null ? null : r.get("profile");
            return profile == null ? null : Json.write(profile);
        } catch (Exception ignored) { return null; }
    }

    @Override
    public void startCoverage() {
        final String f = Capability.COVERAGE.name();
        if (!profilerUsable(f)) return;
        String s = windowSession();   // Δ221: the page the script is on
        try {
            profiler(s, f, "Profiler.enable", new HashMap<>());
            Map<String, Object> pc = new HashMap<>();
            pc.put("callCount", true);
            pc.put("detailed", true);
            profiler(s, f, "Profiler.startPreciseCoverage", pc);
            jsCoverageSession = s;
            jsCoverageStarted = true;
        } catch (Exception e) { System.err.println("[gatf-trace] JS coverage start failed: " + e); }
        if (off(COVERAGE_CSS)) return;
        try {
            profiler(s, COVERAGE_CSS, "DOM.enable", new HashMap<>());
            profiler(s, COVERAGE_CSS, "CSS.enable", new HashMap<>());
            profiler(s, COVERAGE_CSS, "CSS.startRuleUsageTracking", new HashMap<>());
            cssCoverageSession = s;
            cssCoverageStarted = true;
        } catch (Exception e) { System.err.println("[gatf-trace] CSS coverage start failed: " + e); }
    }

    @Override
    public String stopCoverage() {
        final String f = Capability.COVERAGE.name();
        if (cdp == null && !(driver instanceof HasCdp)) return null;   // a feature degraded mid-run still hands back what it has
        Map<String, Object> out = new LinkedHashMap<>();
        boolean any = false;
        boolean js0 = jsCoverageStarted || !off(f), css0 = cssCoverageStarted || !off(COVERAGE_CSS);
        String jsS = stopSession(jsCoverageStarted ? jsCoverageSession : null), cssS = stopSession(cssCoverageStarted ? cssCoverageSession : null);   // Δ221
        jsCoverageStarted = false;
        cssCoverageStarted = false;
        jsCoverageSession = null;
        cssCoverageSession = null;
        if (js0) try {
            Map<String, Object> js = profilerResult(jsS, f, "Profiler.takePreciseCoverage");
            out.put("js", js == null ? null : js.get("result"));
            any = true;
        } catch (Exception e) { System.err.println("[gatf-trace] JS coverage take failed: " + e); }
        if (css0) try {
            Map<String, Object> css = profilerResult(cssS, COVERAGE_CSS, "CSS.stopRuleUsageTracking");
            out.put("css", css == null ? null : css.get("ruleUsage"));
            any = true;
        } catch (Exception e) { System.err.println("[gatf-trace] CSS coverage stop failed: " + e); }
        return any ? Json.write(out) : null;
    }

    @Override
    public void enableVideo(VideoListener l) {
        if (cdp == null || off(Capability.SCREENCAST.name())) return;
        this.videoListener = l;
        this.videoOn = true;
        int quality = cfg != null ? cfg.getVideoQuality() : 60;
        int everyNth = cfg != null ? cfg.getVideoEveryNthFrame() : 2;
        // Start the screencast on the SAME websocket session the frame listener is on. HasCdp.executeCdpCommand goes
        // through the Grid's HTTP /goog/cdp/execute channel, a different CDP session -- frames started there never
        // reach this listener.
        final String f = Capability.SCREENCAST.name();
        listen(f, "Page.screencastFrame", ev -> {
            if (!videoOn || videoListener == null) return;
            String data = str(ev, "data");
            try {
                byte[] jpg = Base64.decodeBase64(data);
                videoListener.onFrame(jpg, System.currentTimeMillis());
                Object sid = ev.get("sessionId");   // the frame number (not the CDP session)
                if (sid != null) {
                    Map<String, Object> ack = new HashMap<>();
                    ack.put("sessionId", sid);
                    cdp.send("Page.screencastFrameAck", ack);
                }
            } catch (Exception ignored) {}
        });
        try {
            call(f, "Page.enable", new HashMap<String, Object>());
            Map<String, Object> args = new HashMap<>();
            args.put("format", "jpeg");
            args.put("quality", quality);
            args.put("everyNthFrame", everyNth);
            call(f, "Page.startScreencast", args);
        } catch (Exception e) { System.err.println("[gatf-trace] startScreencast failed: " + e); }
    }

    @Override
    public void disableVideo() {
        this.videoOn = false;
        try {
            if (cdp != null) cdp.send("Page.stopScreencast", new HashMap<String, Object>());
        } catch (Exception ignored) {}
    }

    /**
     * M4: Fetch.enable on the request stage (plus the response stage when netapix shares the session) and one
     * requestPaused listener that asks the route table. Commands are raw CDP (see CdpRoutes); Δ214: the paused
     * event too.
     */
    @Override
    public synchronized boolean enableRoutes(com.gatf.selenium.route.RouteTable table, boolean keepResponseStage) {
        if (cdp == null || off(Capability.ROUTE.name())) return false;
        this.routes = table;
        this.routesOn = true;
        this.routesKeepResponseStage = keepResponseStage;
        java.util.List<Map<String, Object>> patterns = new java.util.ArrayList<>();
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("urlPattern", "*");
        req.put("requestStage", "Request");
        patterns.add(req);
        if (keepResponseStage) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("urlPattern", "*");
            res.put("requestStage", "Response");
            patterns.add(res);
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("patterns", patterns);
        // the listener goes first: a request paused between Fetch.enable and addListener would hang
        if (!routeListenerAdded) {
            routeListenerAdded = true;
            removers.add(cdp.on("Fetch.requestPaused", ev -> {
                // response-stage pauses belong to netapix (it continues them itself)
                if (ev.get("responseStatusCode") != null || ev.get("responseErrorReason") != null) return;
                String id = optStr(ev, "requestId");
                if (id == null) return;
                com.gatf.selenium.route.Route d = null;
                try {
                    Map<String, Object> rq = obj(ev, "request");
                    com.gatf.selenium.route.RouteTable t = routes;
                    if (routesOn && t != null) d = t.match(str(rq, "method"), str(rq, "url"), postData(rq));
                    Object[] c = com.gatf.selenium.route.CdpRoutes.command(d, id, headers(rq.get("headers")));
                    @SuppressWarnings("unchecked") Map<String, Object> params = (Map<String, Object>) c[1];
                    cdp.send((String) c[0], params);
                } catch (Exception e) {
                    // never leave a request paused: fall back to letting it through (said out loud: the real backend answers)
                    System.out.println("route: " + (d == null ? "continue" : d.toString()) + " failed (" + e.getMessage() + "); request sent to the network");
                    try {
                        Map<String, Object> cp = new LinkedHashMap<>();
                        cp.put("requestId", id);
                        cdp.send("Fetch.continueRequest", cp);
                    } catch (Exception ignored) {}
                }
            }));
        }
        try {
            call(Capability.ROUTE.name(), "Fetch.enable", p);
        } catch (CdpException e) {
            if (e.methodNotFound()) { routesOn = false; return false; }
            throw e;
        }
        return true;
    }

    @Override
    public synchronized void disableRoutes() {
        routesOn = false;
        try {
            if (cdp == null) return;
            if (routesKeepResponseStage) {   // netapix still needs its response-stage pauses
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("urlPattern", "*");
                res.put("requestStage", "Response");
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("patterns", java.util.Collections.singletonList(res));
                cdp.send("Fetch.enable", p);
            } else {
                cdp.send("Fetch.disable", new HashMap<String, Object>());
            }
        } catch (Exception ignored) {}
    }

    // Request.postData (CDP marks it deprecated in favour of postDataEntries): the body only breaks ties between HAR
    // entries, so its absence degrades quietly. Absent for large bodies.
    static String postData(Map<String, Object> request) {
        Object o = request == null ? null : request.get("postData");
        return o == null ? null : String.valueOf(o);
    }

    // --- Δ212: session features, moved from SeleniumTest.initBrowser / upload (same CDP calls, same output) ---

    @Override
    public boolean supportsSession(SessionFeature f) {
        if (cdp == null || off(f.name())) return false;   // Δ214: degraded for this run
        return f != SessionFeature.FILE_UPLOAD || driver instanceof JavascriptExecutor;
    }

    @Override
    public boolean logConsole(java.util.function.Consumer<String> out) {
        final String f = SessionFeature.CONSOLE_LOG.name();
        if (cdp == null || off(f)) return false;
        try { call(f, "Log.enable", new HashMap<String, Object>()); } catch (CdpException e) { if (e.methodNotFound()) return false; throw e; }
        listen(f, "Log.entryAdded", ev -> {
            Map<String, Object> e = obj(ev, "entry");
            out.accept(SessionLines.console(str(e, "level"), optStr(e, "text")));
        });
        return true;
    }

    @Override
    public boolean logNetwork(java.util.function.Consumer<String> out) {
        final String f = SessionFeature.NETWORK_LOG.name();
        if (cdp == null || off(f)) return false;
        try { call(f, "Network.enable", new HashMap<String, Object>()); } catch (CdpException e) { if (e.methodNotFound()) return false; throw e; }
        listen(f, "Network.requestWillBeSent", ev -> {
            Map<String, Object> rq = obj(ev, "request");
            String line = SessionLines.request(str(rq, "method"), str(rq, "url"));
            try { out.accept(line); } catch (RuntimeException ignored) {}
        });
        listen(f, "Network.responseReceived", ev -> {
            Map<String, Object> rs = obj(ev, "response");
            String line = SessionLines.response(optInt(rs, "status"), str(rs, "url"));
            try { out.accept(line); } catch (RuntimeException ignored) {}
        });
        return true;
    }

    /** As before Δ214: no Target.setDiscoverTargets is sent, so this listener does not fire over CDP (see Gaps). */
    @Override
    public boolean trackTabs(TabListener l) {
        final String f = SessionFeature.TAB_TRACKING.name();
        if (cdp == null || off(f)) return false;
        listen(f, "Target.targetCreated", ev -> {
            Map<String, Object> ti = obj(ev, "targetInfo");
            if ("page".equals(ti.get("type"))) l.opened(str(ti, "targetId"), optStr(ti, "title"), optStr(ti, "url"));
        });
        listen(f, "Target.targetDestroyed", ev -> l.closed(str(ev, "targetId")));
        return true;
    }

    @Override
    public boolean disableCache() {
        final String f = SessionFeature.CACHE_DISABLED.name();
        if (cdp == null || off(f)) return false;
        try { call(f, "Network.setCacheDisabled", CdpClient.params("cacheDisabled", true)); } catch (CdpException e) { if (e.methodNotFound()) return false; throw e; }
        return true;
    }

    @Override
    public boolean ignoreCertErrors() {
        final String f = SessionFeature.INSECURE_CERTS.name();
        if (cdp == null || off(f)) return false;
        try { call(f, "Security.setIgnoreCertificateErrors", CdpClient.params("ignore", true)); } catch (CdpException e) { if (e.methodNotFound()) return false; throw e; }
        return true;
    }

    /** netapix: Fetch on the response stage, which works only when enabled right after the session is created. */
    @Override
    @SuppressWarnings("unchecked")
    public boolean captureResponses(ResponseTap tap) {
        final String f = SessionFeature.RESPONSE_CAPTURE.name();
        if (cdp == null || off(f)) return false;
        Map<String, Object> pattern = new LinkedHashMap<>();
        pattern.put("urlPattern", "*");
        pattern.put("requestStage", "Response");
        // verifier M1: not through listen(): a degraded feature must still continue every paused response
        removers.add(cdp.on("Fetch.requestPaused", requestPaused -> {
            // M4: request-stage pauses belong to route (enableRoutes answers them); netapix handles responses only
            Object sc = requestPaused.get("responseStatusCode");
            if (sc == null && requestPaused.get("responseErrorReason") == null) return;
            String rid = optStr(requestPaused, "requestId");
            if (rid == null) {
                ParityMatrix.degrade(f, "Fetch.requestPaused", "changed shape (no string 'requestId')", System.out::println);
                return;
            }
            try {
                if (!off(f) && tap.active()) {
                    Integer status = sc instanceof Number ? Integer.valueOf(((Number) sc).intValue()) : null;
                    tap.seen(rid, status);
                    Map<String, Object> rq = obj(requestPaused, "request");
                    if (tap.wants(str(rq, "method"), str(rq, "url"))) {
                        Map<String, String> headerMap = new LinkedHashMap<>();
                        Object hs = requestPaused.get("responseHeaders");
                        if (hs instanceof List) for (Object he : (List<Object>) hs) {
                            if (he instanceof Map) headerMap.put(String.valueOf(((Map<String, Object>) he).get("name")), String.valueOf(((Map<String, Object>) he).get("value")));
                        }
                        Map<String, Object> firsb = cdp.send("Fetch.getResponseBody", CdpClient.params("requestId", rid));
                        tap.onResponse(rid, status, headerMap, ResponseTap.mimeType(headerMap),
                                ResponseTap.decodeBody(optStr(firsb, "body"), Boolean.TRUE.equals(firsb.get("base64Encoded"))));
                    }
                }
            } catch (ShapeChanged e) {
                ParityMatrix.degrade(f, "Fetch.requestPaused", "changed shape (" + e.getMessage() + ")", System.out::println);
            } finally {
                try {
                    cdp.send("Fetch.continueResponse", CdpClient.params("requestId", rid));
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }));
        try {
            call(f, "Fetch.enable", CdpClient.params("patterns", java.util.Collections.singletonList(pattern)));
        } catch (CdpException e) {
            if (e.methodNotFound()) return false;
            throw e;
        }
        return true;
    }

    /**
     * upload: the element's CSS path (GatfUtil), then DOM.querySelector + DOM.setFileInputFiles. Failures are printed.
     * Δ214: a Chrome without those DOM methods turns FILE_UPLOAD off and the files go in by sendKeys (one per line).
     */
    @Override
    @SuppressWarnings("unchecked")
    public boolean setFileInput(Object element, List<String> files) {
        final String f = SessionFeature.FILE_UPLOAD.name();
        if (cdp == null || !(driver instanceof JavascriptExecutor)) return false;
        if (!off(f)) {
            try {
                String cssSelctor = (String) ((JavascriptExecutor) driver).executeScript("return window.GatfUtil.getCssSelector($(arguments[0]))", element);
                Map<String, Object> doc = call(f, "DOM.getDocument", new HashMap<String, Object>());
                Object rootId = obj(doc, "root").get("nodeId");
                Map<String, Object> q = call(f, "DOM.querySelector", CdpClient.params("nodeId", rootId, "selector", cssSelctor));
                call(f, "DOM.setFileInputFiles", CdpClient.params("files", files, "nodeId", q.get("nodeId")));
                return true;
            } catch (CdpException e) {
                if (!e.methodNotFound()) { e.printStackTrace(); return true; }
            } catch (ShapeChanged e) {
                ParityMatrix.degrade(f, "DOM.getDocument", "changed shape (" + e.getMessage() + ")", System.out::println);
            } catch (Exception e) {
                e.printStackTrace();
                return true;
            }
        }
        if (!(element instanceof org.openqa.selenium.WebElement)) return false;
        ((org.openqa.selenium.WebElement) element).sendKeys(String.join("\n", files));
        return true;
    }

    private static Map<String, String> headers(Object headers) {
        Map<String, String> m = new LinkedHashMap<>();
        if (headers instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) headers).entrySet()) {
                m.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    static String argsToText(Object args) {
        if (!(args instanceof List) || ((List<Object>) args).isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        for (Object o : (List<Object>) args) {
            if (b.length() > 0) b.append(' ');
            Map<String, Object> a = o instanceof Map ? (Map<String, Object>) o : null;
            String s = optStr(a, "description");
            if (s == null && a != null && a.get("value") != null) s = String.valueOf(a.get("value"));
            b.append(s == null ? "" : s);
        }
        return b.toString();
    }
}
