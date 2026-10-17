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

import java.util.Map;

/**
 * G10 — {@code protocol=hybrid}: BiDi serves every capability it can (network, console, bodies, DOM,
 * screenshot, metrics, vitals, PDF); CDP is used ONLY for the Chromium-DevTools-only domains that have
 * no BiDi equivalent — CPU profile, coverage — and for screencast (CDP's out-of-band frame push beats
 * BiDi's polled approximation). Built only when the driver has DevTools (Chromium); elsewhere
 * {@link Transports} returns plain BiDi and those capabilities are simply unsupported.
 *
 * This is the "CDP switched off except where BiDi cannot follow" state D-2 aims for: recorders are
 * unchanged, and CDP's surface shrinks to three domains.
 *
 * Δ212 (D-3, zero feature loss): hybrid is also what {@code browserProtocol: auto} picks on a session with both, so it
 * must serve every feature CDP serves at CDP's fidelity. Console (browser-side Log entries) and metrics (CDP's
 * Performance metrics) therefore stay on CDP too, and the session features route per {@link #routeSession}.
 * {@link ParityMatrix} is generated from this routing.
 */
final class HybridTransport implements BrowserControl {

    private final BrowserControl bidi;
    private final BrowserControl cdp;

    HybridTransport(BrowserControl bidi, BrowserControl cdp) {
        this.bidi = bidi;
        this.cdp = cdp;
    }

    /** Which side serves a capability. */
    BrowserControl route(Capability c) {
        switch (c) {
            case CPU_PROFILE:
            case COVERAGE:
                return cdp;
            case SCREENCAST:
                return cdp.supports(c) ? cdp : bidi;
            case CONSOLE:   // Δ212: CDP Log.entryAdded has browser-side entries BiDi log.entryAdded lacks (zero loss)
            case METRICS:   // Δ212: CDP Performance.getMetrics, not BiDi's page-JS subset (zero loss)
            case ROUTE:   // M4: CDP Fetch on Chromium, BiDi interception otherwise
            case DOM_SNAPSHOT_RICH:   // H2: DOMSnapshot (out-of-band, pierces shadow roots) beats the script serializer
                return cdp.supports(c) ? cdp : bidi;
            default:
                return bidi.supports(c) ? bidi : cdp;
        }
    }

    @Override public boolean supports(Capability c) { return route(c).supports(c); }

    @Override public void enableNetwork(NetworkListener l) { bidi.enableNetwork(l); }
    @Override public void disableNetwork() { bidi.disableNetwork(); }
    @Override public void enableConsole(ConsoleListener l) { route(Capability.CONSOLE).enableConsole(l); }
    @Override public void disableConsole() { cdp.disableConsole(); bidi.disableConsole(); }
    @Override public String captureDomSnapshot() { return route(Capability.DOM_SNAPSHOT).captureDomSnapshot(); }
    @Override public byte[] captureScreenshot() { return route(Capability.SCREENSHOT).captureScreenshot(); }
    @Override public RichSnapshot captureLiteSnapshot(java.util.List<Object> targets, java.util.List<String> marks) {
        return route(Capability.DOM_SNAPSHOT).captureLiteSnapshot(targets, marks);
    }
    @Override public RichSnapshot captureRichSnapshot(java.util.List<Object> targets, java.util.List<String> marks) {
        return route(Capability.DOM_SNAPSHOT_RICH).captureRichSnapshot(targets, marks);
    }
    // bodies must come from the side that saw the request ids (BiDi owns network in hybrid mode)
    @Override public byte[] fetchBody(String requestId) { return bidi.fetchBody(requestId); }

    @Override public void enableMetrics() { route(Capability.METRICS).enableMetrics(); }
    @Override public void disableMetrics() { route(Capability.METRICS).disableMetrics(); }
    @Override public Map<String, Number> sampleMetrics() { return route(Capability.METRICS).sampleMetrics(); }
    @Override public String readWebVitals() { return bidi.readWebVitals(); }
    // Q9: CDP's binding reports pages out-of-band (survives cross-origin navigation); BiDi page buffer otherwise
    private volatile BrowserControl vitalsSide;
    @Override public boolean enablePageVitals(java.util.function.Consumer<String> sink) {
        if (cdp.enablePageVitals(sink)) { vitalsSide = cdp; return true; }
        if (bidi.enablePageVitals(sink)) { vitalsSide = bidi; return true; }
        return false;
    }
    @Override public String drainPageVitals() { BrowserControl v = vitalsSide; return v == null ? null : v.drainPageVitals(); }
    @Override public void disablePageVitals() { BrowserControl v = vitalsSide; if (v != null) v.disablePageVitals(); }

    @Override public boolean enableRoutes(com.gatf.selenium.route.RouteTable t, boolean keepResponseStage) {
        String sc = routeScope;   // H3: re-enabled after `unroute all`: keep the scoped BiDi intercept
        return sc != null ? enableRoutes(t, keepResponseStage, sc) : route(Capability.ROUTE).enableRoutes(t, keepResponseStage);
    }
    @Override public void disableRoutes() {
        if (scopedRoutes) { scopedRoutes = false; bidi.disableRoutes(); return; }
        route(Capability.ROUTE).disableRoutes();
    }
    // H3 (Δ153): only BiDi scopes an intercept to one tab (disableRoutes then goes to BiDi too)
    private volatile boolean scopedRoutes;
    private volatile String routeScope;
    @Override public boolean enableRoutes(com.gatf.selenium.route.RouteTable t, boolean keepResponseStage, String browsingContext) {
        if (browsingContext == null) return enableRoutes(t, keepResponseStage);
        scopedRoutes = bidi.enableRoutes(t, keepResponseStage, browsingContext);
        if (scopedRoutes) routeScope = browsingContext;   // a failed scope must not capture the 2-arg fallback
        return scopedRoutes;
    }
    // contexts: BiDi first (as ContextMatrix), else CDP
    @Override public com.gatf.selenium.context.ContextOps contextOps() {
        com.gatf.selenium.context.ContextOps o = bidi.contextOps();
        return o != null ? o : cdp.contextOps();
    }

    @Override public void startCpu() { cdp.startCpu(); }
    @Override public String stopCpu() { return cdp.stopCpu(); }
    @Override public void startCoverage() { cdp.startCoverage(); }
    @Override public String stopCoverage() { return cdp.stopCoverage(); }

    @Override public void enableVideo(VideoListener l) { route(Capability.SCREENCAST).enableVideo(l); }
    @Override public void disableVideo() { cdp.disableVideo(); bidi.disableVideo(); }

    @Override public byte[] printPdf() { return route(Capability.PRINT_PDF).printPdf(); }

    // --- Δ212: session features. BiDi first where its output covers CDP's; CDP first where it does not (zero loss) ---
    /**
     * Which side serves a session feature. CONSOLE_LOG stays on CDP: CDP Log.entryAdded carries browser-side entries
     * (failed loads, interventions, violations) that BiDi log.entryAdded (page console + JS errors) does not.
     * RESPONSE_CAPTURE stays with ROUTE (CDP Fetch first): one Fetch client must answer both stages. FILE_UPLOAD stays
     * on CDP (DOM.setFileInputFiles, as before). The rest go to BiDi. Either side falls back to the other.
     */
    BrowserControl routeSession(SessionFeature f) {
        BrowserControl first;
        switch (f) {
            case CONSOLE_LOG:
            case FILE_UPLOAD:
                first = cdp;
                break;
            case RESPONSE_CAPTURE:
                first = route(Capability.ROUTE) == cdp ? cdp : bidi;
                break;
            default:
                first = bidi;
        }
        return first.supportsSession(f) ? first : other(first);
    }

    private BrowserControl other(BrowserControl side) { return side == cdp ? bidi : cdp; }

    /** Serve on the routed side; if it declines at run time, on the other side when that supports it. */
    private boolean serve(SessionFeature f, java.util.function.Predicate<BrowserControl> call) {
        BrowserControl s = routeSession(f);
        if (s.supportsSession(f) && call.test(s)) return true;
        BrowserControl o = other(s);
        return o.supportsSession(f) && call.test(o);
    }

    @Override public boolean supportsSession(SessionFeature f) { return routeSession(f).supportsSession(f); }
    @Override public boolean logConsole(java.util.function.Consumer<String> out) { return serve(SessionFeature.CONSOLE_LOG, s -> s.logConsole(out)); }
    @Override public boolean logNetwork(java.util.function.Consumer<String> out) { return serve(SessionFeature.NETWORK_LOG, s -> s.logNetwork(out)); }
    @Override public boolean trackTabs(TabListener l) { return serve(SessionFeature.TAB_TRACKING, s -> s.trackTabs(l)); }
    @Override public boolean disableCache() { return serve(SessionFeature.CACHE_DISABLED, BrowserControl::disableCache); }
    @Override public boolean ignoreCertErrors() { return serve(SessionFeature.INSECURE_CERTS, BrowserControl::ignoreCertErrors); }
    private volatile BrowserControl captureSide;   // the side that took captureResponses (its window follows it)
    @Override public boolean captureResponses(ResponseTap tap) {
        return serve(SessionFeature.RESPONSE_CAPTURE, s -> { boolean ok = s.captureResponses(tap); if (ok) captureSide = s; return ok; });
    }
    @Override public void responseCaptureWindow(boolean open) { BrowserControl c = captureSide; if (c != null) c.responseCaptureWindow(open); }
    @Override public boolean setFileInput(Object element, java.util.List<String> files) { return serve(SessionFeature.FILE_UPLOAD, s -> s.setFileInput(element, files)); }

    @Override
    public void close() {
        try { bidi.close(); } catch (Exception ignored) {}
        try { cdp.close(); } catch (Exception ignored) {}
    }
}
