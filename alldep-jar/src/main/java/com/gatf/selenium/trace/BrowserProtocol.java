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

import java.util.Locale;

/**
 * Δ212 (decision D-3, ratified as configurable): the one setting that decides how GATF drives a browser session,
 * {@code browserProtocol: cdp | bidi | hybrid | auto} (config, or {@code -Dgatf.browserProtocol}, which wins), default
 * {@code auto}. Pure: no Selenium types, so every rule here is unit-tested.
 *
 * <ul>
 *  <li>{@code auto}: hybrid when the session has both a usable CDP and a BiDi socket; BiDi only when the session has no
 *      CDP endpoint, its CDP connection fails (Δ214), or CDP is switched off ({@code -Dgatf.cdp.disable=true}); CDP only when there is no BiDi socket.</li>
 *  <li>{@code hybrid}: as auto (it is what auto picks when both exist).</li>
 *  <li>{@code bidi}: BiDi only; CDP only as a last resort when the session has no BiDi socket (warned).</li>
 *  <li>{@code cdp}: the pre-Δ212 behaviour: no {@code webSocketUrl} asked for, CDP for everything.</li>
 * </ul>
 *
 * Overrides, highest first: {@code -Dgatf.routeProtocol} (route only); {@code traceProtocol: bidi|hybrid} (trace and
 * route); then {@code browserProtocol}. {@code traceProtocol: cdp} is the old default value, so it follows
 * {@code browserProtocol} unless that is {@code cdp}; the way to force CDP everywhere is {@code browserProtocol: cdp}.
 */
public final class BrowserProtocol {

    public static final String CDP = "cdp";
    public static final String BIDI = "bidi";
    public static final String HYBRID = "hybrid";
    public static final String AUTO = "auto";
    /** Neither a usable CDP nor a BiDi socket: no session feature, no trace. */
    public static final String NONE = "none";

    /** System property that overrides the config's {@code browserProtocol}. */
    public static final String PROP = "gatf.browserProtocol";
    /** System property that makes CDP unusable, as a session without a CDP endpoint is; for tests and e2e. */
    public static final String CDP_DISABLE_PROP = "gatf.cdp.disable";

    private BrowserProtocol() {}

    /** cdp | bidi | hybrid | auto, or null for null, blank or an unknown value. */
    public static String normalize(String v) {
        if (v == null) return null;
        String s = v.trim().toLowerCase(Locale.ROOT);
        switch (s) {
            case CDP: case BIDI: case HYBRID: case AUTO: return s;
            default: return null;
        }
    }

    /** The configured mode: {@code -Dgatf.browserProtocol}, else the config's {@code browserProtocol}, else auto. */
    public static String configured(String sysProp, String cfgValue) {
        String s = normalize(sysProp);
        if (s != null) return s;
        String c = normalize(cfgValue);
        return c != null ? c : AUTO;
    }

    /** -Dgatf.cdp.disable=true: treat CDP as unusable. */
    public static boolean cdpDisabled() {
        return Boolean.getBoolean(CDP_DISABLE_PROP);
    }

    /**
     * The protocol a live session is driven with: cdp, bidi, hybrid or none. {@code cdp}: the driver has a usable CDP
     * binding; {@code bidi}: it has a live BiDi socket.
     */
    public static String resolve(String mode, boolean cdp, boolean bidi) {
        String m = normalize(mode);
        if (m == null) m = AUTO;
        switch (m) {
            case CDP:  return cdp ? CDP : bidi ? BIDI : NONE;    // Δ211: no usable CDP -> the BiDi socket, as before
            case BIDI: return bidi ? BIDI : cdp ? CDP : NONE;    // no socket on this session: CDP rather than nothing
            default:   return cdp && bidi ? HYBRID : bidi ? BIDI : cdp ? CDP : NONE;   // auto, hybrid
        }
    }

    /** Chrome and Edge: the Chromium browsers whose drivers speak both CDP and BiDi. */
    public static boolean chromium(String browserName) {
        return "chrome".equals(browserName) || "edge".equals(browserName);
    }

    /**
     * Ask a new session for a BiDi socket ({@code webSocketUrl: true}) and {@code acceptInsecureCerts: true} (the BiDi
     * side of CDP's {@code Security.setIgnoreCertificateErrors})? Chrome, Edge and Firefox sessions do, unless the mode is
     * cdp, so the session features have a BiDi side (Firefox has no other). A session that refuses it is retried once
     * without it ({@link SocketFallback}). Safari and the rest keep their pre-Δ212 rules.
     */
    public static boolean wantsBidiSocket(String mode, String browserName) {
        String m = normalize(mode);
        boolean bidiCapable = chromium(browserName) || "firefox".equalsIgnoreCase(browserName);   // safaridriver has no BiDi
        return bidiCapable && !CDP.equals(m == null ? AUTO : m);
    }

    /**
     * The trace transport: an explicit {@code traceProtocol} (cdp, bidi or hybrid) wins; unset (or auto) follows the
     * session's effective protocol (CDP when there is none).
     */
    public static String traceProtocol(String traceProtocol, String effective) {
        String tp = normalize(traceProtocol);
        if (CDP.equals(tp) || BIDI.equals(tp) || HYBRID.equals(tp)) return tp;
        return effective == null || NONE.equals(effective) ? CDP : effective;
    }

    /** The route transport: {@code -Dgatf.routeProtocol}, else as {@link #traceProtocol}. */
    public static String routeProtocol(String sysRouteProtocol, String traceProtocol, String effective) {
        String r = normalize(sysRouteProtocol);
        if (r != null && !AUTO.equals(r)) return r;
        return traceProtocol(traceProtocol, effective);
    }

    /** Does this effective protocol drive CDP (its DevTools session must exist)? */
    public static boolean usesCdp(String effective) {
        return CDP.equals(effective) || HYBRID.equals(effective);
    }
}
