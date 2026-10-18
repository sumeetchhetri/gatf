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

import org.openqa.selenium.WebDriver;
import com.gatf.selenium.cdp.CdpClient;
import com.gatf.selenium.cdp.CdpClients;

/**
 * Selects the transport for a driver by {@code protocol} (D-2). {@code cdp} (default) builds a
 * {@link CdpTransport} over the session's {@link CdpClient} (Δ214); {@code bidi} builds the
 * {@link BiDiTransport} skeleton. A driver with no CDP falls back to the inert BiDi
 * transport so tracing degrades quietly instead of failing. Δ212: {@code auto} resolves per session
 * ({@link BrowserProtocol#resolve}), and "has CDP" means {@link #cdpUsable}.
 *
 * Compiled in CI (references Selenium types).
 *
 * @author Sumeet Chhetri
 */
public final class Transports {
    private Transports() {}

    public static BrowserControl create(WebDriver driver, TraceConfig cfg) {
        String p = cfg.getProtocol();
        if (BrowserProtocol.AUTO.equals(p)) {   // Δ212: resolve against what this session has
            p = BrowserProtocol.resolve(p, cdpUsable(driver), BidiRaw.available(driver));
        }
        if ("bidi".equals(p) || BrowserProtocol.NONE.equals(p)) return new BiDiTransport(driver, cfg);
        if ("hybrid".equals(p)) {
            // G10: BiDi for everything it can serve; CDP only for the Chromium-only domains (CPU/coverage/screencast)
            BiDiTransport bidi = new BiDiTransport(driver, cfg);
            CdpClient c = cdpUsable(driver) ? CdpClients.get(driver) : null;   // Δ214: GATF's own CDP client, any Chrome version
            return c != null ? new HybridTransport(bidi, new CdpTransport(driver, c, cfg)) : bidi;   // e.g. Firefox: CPU/coverage simply unsupported
        }
        CdpClient c = cdpUsable(driver) ? CdpClients.get(driver) : null;
        if (c != null) return new CdpTransport(driver, c, cfg);
        return new BiDiTransport(driver, cfg);
    }

    /**
     * Δ212: the transport for the session features ({@link SessionFeature}) of a session whose effective protocol is
     * {@code effective} ({@link BrowserProtocol#resolve}); null for {@code none}.
     */
    public static BrowserControl session(WebDriver driver, String effective) {
        if (effective == null || BrowserProtocol.NONE.equals(effective)) return null;
        return create(driver, new TraceConfig().setProtocol(effective));
    }

    /**
     * Δ214: the session advertises a CDP endpoint (Chromium: {@code se:cdp} or {@code debuggerAddress}), its CDP
     * connection opens, and CDP is not switched off with {@code -Dgatf.cdp.disable=true}. No CDP version check: GATF
     * speaks CDP by method name ({@link CdpClient}). Prints one warning when the connection fails.
     */
    public static boolean cdpUsable(WebDriver driver) {
        if (BrowserProtocol.cdpDisabled() || !CdpClients.available(driver)) return false;
        return CdpClients.get(driver) != null;
    }

    /**
     * H3 (Δ153): the per-test context operations over {@code protocol} (cdp / bidi, as ContextMatrix decided), or
     * null when the session cannot serve them. Neither transport opens a DevTools session for this.
     */
    public static com.gatf.selenium.context.ContextOps contextOps(WebDriver driver, String protocol) {
        TraceConfig cfg = new TraceConfig();
        BrowserControl bc = "bidi".equals(protocol) ? new BiDiTransport(driver, cfg)
                : "cdp".equals(protocol) ? new CdpTransport(driver, null, cfg) : null;
        return bc == null ? null : bc.contextOps();
    }

    /** H3 (Δ153): whether the driver sends raw CDP (local Chromium). */
    public static boolean hasCdp(WebDriver driver) {
        return driver instanceof org.openqa.selenium.chromium.HasCdp;
    }

    /**
     * Print the current page to PDF without tracing and without pinning a CDP version (D-2). In order:
     * <ol>
     *  <li>raw CDP {@code Page.printToPDF} (Chromium, incl. an augmented Grid driver);</li>
     *  <li>BiDi {@code browsingContext.print} when a live BiDi socket exists (Firefox; Chromium with webSocketUrl);</li>
     *  <li>the W3C classic print command.</li>
     * </ol>
     * Both transports' printPdf() already fall back to W3C print. Neither constructor opens a DevTools session.
     * Returns null when none of the three is available.
     */
    public static byte[] printPdf(WebDriver driver) {
        TraceConfig cfg = new TraceConfig();
        byte[] pdf = null;
        if (driver instanceof org.openqa.selenium.chromium.HasCdp) {
            pdf = new CdpTransport(driver, null, cfg).printPdf();
        }
        if ((pdf == null || pdf.length == 0) && (BidiRaw.available(driver) || driver instanceof org.openqa.selenium.PrintsPage)) {
            pdf = new BiDiTransport(driver, cfg).printPdf();
        }
        return pdf == null || pdf.length == 0 ? null : pdf;
    }
}
