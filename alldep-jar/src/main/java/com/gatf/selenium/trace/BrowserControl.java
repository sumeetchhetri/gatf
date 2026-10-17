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

/**
 * Protocol-neutral browser control surface (decision D-2). Recorders depend ONLY on this
 * interface — never on CDP or BiDi types directly — which is what lets the active transport
 * be switched by config ({@code protocol=cdp|bidi}) instead of a rewrite. Two implementations
 * exist: {@code CdpTransport} (Selenium devtools.vNNN bindings, active today) and
 * {@code BiDiTransport} (skeleton until parity).
 *
 * Implementations are constructed from a WebDriver by {@code Transports.create(..)} in the
 * selenium package glue; this interface stays free of Selenium types so the recorder core
 * compiles and unit-tests with a plain javac and no classpath.
 *
 * @author Sumeet Chhetri
 */
public interface BrowserControl extends AutoCloseable {

    /** Whether this transport can serve the given capability right now. */
    boolean supports(Capability c);

    /** Begin delivering network events to the listener. No-op if NETWORK unsupported. */
    void enableNetwork(NetworkListener listener);
    void disableNetwork();

    /** Begin delivering console/log entries to the listener. No-op if CONSOLE unsupported. */
    void enableConsole(ConsoleListener listener);
    void disableConsole();

    /** Current document outer HTML, or null if unavailable. */
    String captureDomSnapshot();

    /** PNG screenshot bytes, or null if unavailable. */
    byte[] captureScreenshot();

    /** Decoded response body bytes for a request id, or null if not retrievable/too late. */
    byte[] fetchBody(String requestId);

    // --- Phase 2 metrics (default no-ops so only transports that support them override) ---

    /** Begin the metrics domain (CDP Performance.enable). Default no-op. */
    default void enableMetrics() { }

    /** Stop the metrics domain (CDP Performance.disable). Default no-op. */
    default void disableMetrics() { }

    /** Current runtime metrics as name → value (CDP Performance.getMetrics), or empty. */
    default java.util.Map<String, Number> sampleMetrics() { return java.util.Collections.emptyMap(); }

    /** Web-vitals read from the page's Performance Timeline as a JSON object string, or null. */
    default String readWebVitals() { return null; }

    /**
     * Q9 per-navigation vitals: install {@link WebVitals#PRELOAD_JS} on every new document (and the current one).
     * Entries the page reports out-of-band as it is left go to {@code sink} as JSON; the rest stay buffered in the page
     * for {@link #drainPageVitals()}. Returns false when unsupported (only the final page is then measured).
     */
    default boolean enablePageVitals(java.util.function.Consumer<String> sink) { return false; }

    /** Page-buffered per-navigation entries (JSON array string) not yet delivered to the sink, or null. */
    default String drainPageVitals() { return null; }

    /** Remove the per-navigation observer from new documents. Default no-op. */
    default void disablePageVitals() { }

    // --- Phase 2 CPU profile + coverage (retrieved at stop; default no-ops) ---

    /** Begin CPU sampling profile (CDP Profiler.start). Default no-op. */
    default void startCpu() { }

    /** Stop and return the CPU profile as a .cpuprofile JSON string, or null. */
    default String stopCpu() { return null; }

    /** Begin JS + CSS coverage tracking. Default no-op. */
    default void startCoverage() { }

    /** Stop and return coverage as a JSON string ({js,css}), or null. */
    default String stopCoverage() { return null; }

    // --- Phase 2 screencast/video (default no-ops) ---

    /** Begin the screencast, delivering decoded JPEG frames to the listener. Default no-op. */
    default void enableVideo(VideoListener listener) { }

    /** Stop the screencast. Default no-op. */
    default void disableVideo() { }
    // --- M4: network mocking (default unsupported) ---
    /**
     * Intercept every request and let {@code routes} decide (fulfill / abort / continue with headers); a request no
     * rule matches continues untouched. {@code keepResponseStage}: GATF's netapix capture also pauses responses on
     * this session, so the interception must keep that stage. Returns false when this transport cannot intercept.
     */
    default boolean enableRoutes(com.gatf.selenium.route.RouteTable routes, boolean keepResponseStage) { return false; }

    /** Stop intercepting (pending requests are released). Default no-op. */
    default void disableRoutes() { }

    /**
     * H3 (Δ153): as {@link #enableRoutes(com.gatf.selenium.route.RouteTable, boolean)}, limited to one top-level
     * browsing context (a per-test context's tab) so a route never reaches another context. Null = unscoped. Only
     * BiDi can scope an intercept; the default refuses a scoped request.
     */
    default boolean enableRoutes(com.gatf.selenium.route.RouteTable routes, boolean keepResponseStage, String browsingContext) {
        return browsingContext == null && enableRoutes(routes, keepResponseStage);
    }

    // --- H3 (Δ153): per-test browser contexts (default unsupported) ---
    /** The context operations of this transport, or null when unsupported (not a {@link Capability}: trace metadata is unchanged). */
    default com.gatf.selenium.context.ContextOps contextOps() { return null; }

    // --- H2 (Δ146): styled DOM snapshot (default unsupported) ---
    /**
     * A styled snapshot of the current document (DOM_SNAPSHOT_RICH), or null. {@code targets} are opaque element
     * handles (WebElement, or null) to mark with the matching {@code marks} value as {@code data-gatf-target}; a
     * stale handle is dropped, never fatal. Must not throw and must not mutate the page.
     */
    default RichSnapshot captureRichSnapshot(java.util.List<Object> targets, java.util.List<String> marks) { return null; }

    /**
     * Δ146a: the lite per-action snapshot (DOM_SNAPSHOT): the sanitizing in-page serializer without stylesheets —
     * passwords masked, scripts / handlers / javascript: URLs removed, targets marked — never raw outerHTML.
     * Null when unsupported. Must not throw and must not mutate the page.
     */
    default RichSnapshot captureLiteSnapshot(java.util.List<Object> targets, java.util.List<String> marks) { return null; }

    // --- G10: print-to-PDF (default unsupported) ---
    /** Current page as PDF bytes, or null (PRINT_PDF). */
    default byte[] printPdf() { return null; }

    // --- Δ212: the session features SeleniumTest.initBrowser and upload drove over raw CDP (default unsupported) ---
    /** Whether this transport can serve the session feature (see {@link ParityMatrix}). */
    default boolean supportsSession(SessionFeature f) { return false; }
    /** {@code logconsole}: print the browser's log entries as {@code Browser Console Log [level]: text}. */
    default boolean logConsole(java.util.function.Consumer<String> out) { return false; }
    /** {@code lognw}: print each request and response line. */
    default boolean logNetwork(java.util.function.Consumer<String> out) { return false; }
    /** Report top-level tabs opened and closed. */
    default boolean trackTabs(TabListener l) { return false; }
    /** Bypass the browser cache for this session. */
    default boolean disableCache() { return false; }
    /** Ignore TLS certificate errors for this session (true when already in effect). */
    default boolean ignoreCertErrors() { return false; }
    /** netapix: report responses to the tap and hand it the matching one's body. */
    default boolean captureResponses(ResponseTap tap) { return false; }
    /** netapix: a step starts ({@code open}) or ends waiting for its response (BiDi keeps bodies only meanwhile). */
    default void responseCaptureWindow(boolean open) { }
    /** {@code upload}: set {@code files} on a file input ({@code element} is its WebElement). */
    default boolean setFileInput(Object element, java.util.List<String> files) { return false; }

    @Override
    void close();
}
