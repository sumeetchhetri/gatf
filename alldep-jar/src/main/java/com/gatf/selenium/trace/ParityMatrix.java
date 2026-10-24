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

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Δ212: the feature × protocol parity matrix. For every CDP-backed feature (trace {@link Capability} and
 * {@link SessionFeature}) it says which side serves it under {@code cdp}, {@code hybrid} (= {@code auto} when the
 * session has both) and {@code bidi} (= {@code auto} when the session has no CDP endpoint or CDP is switched off). The hybrid column
 * is computed by the real {@link HybridTransport} routing, so the table cannot drift from the code; the per-side facts
 * are Chromium's ({@link #chromiumCdp()} / {@link #chromiumBidi()}, measured with tools/bidi-probe on Chrome 153).
 *
 * The rule D-3 was ratified on: on Chromium, hybrid serves every feature cdp serves, at full fidelity ({@link #REDUCED}
 * lists where BiDi serves less than CDP; such a feature must stay on CDP in hybrid). In BiDi-only the CDP-only
 * features are listed as unavailable, with one warning per run, never a failure.
 */
public final class ParityMatrix {

    private ParityMatrix() {}

    public enum Side { CDP, BIDI, NONE }

    /** Where BiDi serves a feature with less than CDP (shown in the table and the BiDi-only warning). */
    public static final Map<String, String> REDUCED;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(Capability.CONSOLE.name(), "page console and JS errors only: no browser-side Log entries (failed loads, interventions)");
        m.put(Capability.METRICS.name(), "page-JS subset (JS heap, nodes, resources), not CDP's Performance metrics");
        m.put(Capability.DOM_SNAPSHOT_RICH.name(), "script serializer: closed shadow roots are not captured");
        m.put(SessionFeature.CONSOLE_LOG.name(), "page console and JS errors only: no browser-side Log entries");
        REDUCED = Collections.unmodifiableMap(m);
    }

    /** Human names for the table. */
    static final Map<String, String> LABELS;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("NETWORK", "Trace: network (HAR)");
        m.put("CONSOLE", "Trace: console");
        m.put("DOM_SNAPSHOT", "Trace: DOM snapshot");
        m.put("SCREENSHOT", "Trace: screenshots");
        m.put("RESPONSE_BODY", "Trace: response bodies");
        m.put("SCREENCAST", "Trace: video (screencast)");
        m.put("METRICS", "Trace: performance / memory metrics");
        m.put("CPU_PROFILE", "Trace: CPU profile");
        m.put("COVERAGE", "Trace: JS + CSS coverage");
        m.put("COVERAGE_CSS", "Trace: CSS coverage");   // Δ216: degrades apart from JS coverage (no row of its own)
        m.put("PRINT_PDF", "Print to PDF");
        m.put("ROUTE", "`route` network mocking");
        m.put("DOM_SNAPSHOT_RICH", "Trace: styled DOM snapshot");
        m.put("CONSOLE_LOG", "`logconsole` output");
        m.put("NETWORK_LOG", "`lognw` output");
        m.put("TAB_TRACKING", "New-tab tracking");
        m.put("CACHE_DISABLED", "Browser cache disabled");
        m.put("INSECURE_CERTS", "TLS certificate errors ignored");
        m.put("RESPONSE_CAPTURE", "netapix response capture");
        m.put("FILE_UPLOAD", "`upload` (file inputs)");
        LABELS = Collections.unmodifiableMap(m);
    }

    /** One feature's row. */
    public static final class Row {
        public final String feature;
        public final Side cdp, hybrid, bidi;

        Row(String feature, Side cdp, Side hybrid, Side bidi) {
            this.feature = feature;
            this.cdp = cdp;
            this.hybrid = hybrid;
            this.bidi = bidi;
        }

        /** Served at CDP's fidelity under {@code s}? */
        public boolean full(Side s) {
            return s == Side.CDP || (s == Side.BIDI && !REDUCED.containsKey(feature));
        }
    }

    /** A transport that only declares what it serves (the per-side facts). */
    static final class Declared implements BrowserControl {
        final Set<Capability> caps;
        final Set<SessionFeature> session;

        Declared(Set<Capability> caps, Set<SessionFeature> session) {
            this.caps = caps;
            this.session = session;
        }

        @Override public boolean supports(Capability c) { return caps.contains(c); }
        @Override public boolean supportsSession(SessionFeature f) { return session.contains(f); }
        @Override public void enableNetwork(NetworkListener listener) { }
        @Override public void disableNetwork() { }
        @Override public void enableConsole(ConsoleListener listener) { }
        @Override public void disableConsole() { }
        @Override public String captureDomSnapshot() { return null; }
        @Override public byte[] captureScreenshot() { return null; }
        @Override public byte[] fetchBody(String requestId) { return null; }
        @Override public void close() { }
    }

    /** Chromium over CDP (Δ214: GATF's own CdpClient, any Chrome version): everything. */
    public static BrowserControl chromiumCdp() {
        return new Declared(EnumSet.allOf(Capability.class), EnumSet.allOf(SessionFeature.class));
    }

    /**
     * Chromium over WebDriver BiDi ({@code webSocketUrl: true}, {@code acceptInsecureCerts: true}), as BiDiTransport
     * serves it by default (tools/bidi-probe, Chrome 153): no CPU profile or coverage (no BiDi command), no screencast
     * (browsingContext.startScreencast is not implemented; the polled approximation is opt-in, -Dgatf.trace.videoPollFps).
     */
    public static BrowserControl chromiumBidi() {
        return new Declared(EnumSet.of(Capability.NETWORK, Capability.CONSOLE, Capability.DOM_SNAPSHOT, Capability.SCREENSHOT,
                Capability.RESPONSE_BODY, Capability.METRICS, Capability.PRINT_PDF, Capability.ROUTE, Capability.DOM_SNAPSHOT_RICH),
                EnumSet.allOf(SessionFeature.class));
    }

    /** The matrix for two sides (the hybrid column through the real {@link HybridTransport}). */
    public static List<Row> rows(BrowserControl cdp, BrowserControl bidi) {
        HybridTransport h = new HybridTransport(bidi, cdp);
        List<Row> rows = new ArrayList<>();
        for (Capability c : Capability.values()) {
            Side hs = !h.supports(c) ? Side.NONE : h.route(c) == cdp ? Side.CDP : Side.BIDI;
            rows.add(new Row(c.name(), cdp.supports(c) ? Side.CDP : Side.NONE, hs, bidi.supports(c) ? Side.BIDI : Side.NONE));
        }
        for (SessionFeature f : SessionFeature.values()) {
            Side hs = !h.supportsSession(f) ? Side.NONE : h.routeSession(f) == cdp ? Side.CDP : Side.BIDI;
            rows.add(new Row(f.name(), cdp.supportsSession(f) ? Side.CDP : Side.NONE, hs, bidi.supportsSession(f) ? Side.BIDI : Side.NONE));
        }
        return rows;
    }

    /** Chromium's matrix. */
    public static List<Row> chromium() {
        return rows(chromiumCdp(), chromiumBidi());
    }

    /** Features cdp serves that hybrid does not serve at full fidelity (must be empty: zero feature loss). */
    public static List<String> hybridGaps(List<Row> rows) {
        List<String> gaps = new ArrayList<>();
        for (Row r : rows) if (r.cdp != Side.NONE && !r.full(r.hybrid)) gaps.add(r.feature);
        return gaps;
    }

    /** Features cdp serves that BiDi-only cannot serve. */
    public static List<String> unavailableInBidi(List<Row> rows) {
        List<String> out = new ArrayList<>();
        for (Row r : rows) if (r.cdp != Side.NONE && r.bidi == Side.NONE) out.add(r.feature);
        return out;
    }

    /** Features BiDi-only serves with less than CDP. */
    public static List<String> reducedInBidi(List<Row> rows) {
        List<String> out = new ArrayList<>();
        for (Row r : rows) if (r.bidi == Side.BIDI && REDUCED.containsKey(r.feature)) out.add(r.feature);
        return out;
    }

    /** The one-per-run warning for a BiDi-only Chromium session, or null when nothing is missing. */
    public static String bidiOnlyWarning(String why, List<Row> rows) {
        List<String> un = unavailableInBidi(rows), red = reducedInBidi(rows);
        if (un.isEmpty() && red.isEmpty()) return null;
        return "[gatf] WARNING: " + why + ": this session runs on WebDriver BiDi only. Unavailable: "
                + (un.isEmpty() ? "none" : String.join(", ", un)) + ". Reduced: " + (red.isEmpty() ? "none" : String.join(", ", red))
                + ". These are skipped, never failed (docs/how-to/cdp-bidi-hybrid.md).";
    }

    private static final Map<Object, Boolean> WARNED = Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());

    /** Log {@code message} once per {@code runKey} (the run's context object); false when already logged or null. */
    public static boolean warnOnce(Object runKey, String message, Consumer<String> log) {
        if (message == null) return false;
        Object k = runKey == null ? ParityMatrix.class : runKey;
        if (WARNED.putIfAbsent(k, Boolean.TRUE) != null) return false;
        log.accept(message);
        return true;
    }

    // --- Δ214: per-feature degrade. A Chrome that answers -32601 (method not found) or a changed event shape turns that
    // one CDP feature off for the rest of the run, with one warning; the hybrid side then serves it where BiDi can. ---

    private static final Map<String, String> DEGRADED = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Turn {@code feature} (a {@link Capability} or {@link SessionFeature} name) off over CDP for this run because
     * {@code method} failed ({@code why}). Logs one warning per feature; false when it was already off.
     */
    public static boolean degrade(String feature, String method, String why, Consumer<String> log) {
        String note = method + ": " + why;
        if (DEGRADED.putIfAbsent(feature, note) != null) return false;
        if (log != null) log.accept(degradedWarning(feature, note));
        return true;
    }

    /** Is {@code feature} off over CDP for this run? */
    public static boolean degraded(String feature) {
        return DEGRADED.containsKey(feature);
    }

    /** The CDP features turned off in this run, with the failed method and reason (feature → note). */
    public static Map<String, String> degraded() {
        return Collections.unmodifiableMap(new java.util.TreeMap<>(DEGRADED));
    }

    /** Forget the degraded features (a new run, tests). */
    public static void resetDegraded() {
        DEGRADED.clear();
    }

    /** The one warning for a degraded feature. */
    public static String degradedWarning(String feature, String note) {
        String label = LABELS.containsKey(feature) ? LABELS.get(feature) : feature;
        return "[gatf] WARNING: this browser's CDP changed (" + note + "); " + label.replace("`", "")
                + " is off over CDP for this run (WebDriver BiDi serves it where it can). The test is not failed for it"
                + " (docs/how-to/cdp-bidi-hybrid.md, Browser versions).";
    }

    private static String cell(Row r, Side s) {
        if (s == Side.NONE) return "unavailable";
        if (s == Side.CDP) return "CDP";
        String note = REDUCED.get(r.feature);
        return note == null ? "BiDi" : "BiDi (reduced: " + note + ")";
    }

    /** The Markdown table for docs/how-to/cdp-bidi-hybrid.md (checked by TransportParityTest). */
    public static String markdown(List<Row> rows) {
        StringBuilder b = new StringBuilder();
        b.append("| Feature | `cdp` | `hybrid`, and `auto` with CDP + BiDi | `bidi`, and `auto` with no usable CDP |\n");
        b.append("|---|---|---|---|\n");
        for (Row r : rows) {
            String label = LABELS.containsKey(r.feature) ? LABELS.get(r.feature) : r.feature;
            b.append("| ").append(label).append(" | ").append(cell(r, r.cdp)).append(" | ").append(cell(r, r.hybrid))
                    .append(" | ").append(cell(r, r.bidi)).append(" |\n");
        }
        return b.toString();
    }

    /** Prints the Chromium table (paste it between the markers of docs/how-to/cdp-bidi-hybrid.md). */
    public static void main(String[] args) {
        System.out.print(markdown(chromium()));
    }
}
