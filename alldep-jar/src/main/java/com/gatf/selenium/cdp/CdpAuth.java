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
package com.gatf.selenium.cdp;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Δ216: CDP handshake auth for sessions whose provider authenticates through Selenium's {@code ClientConfig}
 * ({@code authenticateAs}) rather than the Grid URL's user info (device clouds, {@code CloudDrivers} /
 * {@code AppiumDrivers}). Selenium keeps those credentials inside its HTTP client, out of reach, so the code that
 * builds the ClientConfig also registers them here by WebDriver session id, and {@link CdpClients} adds them to the
 * CDP websocket handshake as HTTP Basic auth.
 *
 * Pure (no Selenium types). Only the encoded header is kept, bounded to 512 sessions (oldest dropped); nothing here
 * prints it. The header goes only to the Grid URL's own host, or to a host under one of the device clouds' own domains
 * ({@link #CLOUD_DOMAINS}, plus {@code -Dgatf.cdp.authDomains=a.example,b.example}) when the Grid URL is under that
 * domain too, never to another host {@code se:cdp} names; and never in clear text ({@code ws://}) when the Grid URL is
 * {@code https}. A Grid URL with user info keeps winning ({@link CdpEndpoint#headers}).
 * Verifier round: no "same last two labels" rule (it took {@code evil.co.uk} for {@code hub.vendor.co.uk}).
 *
 * @author Sumeet Chhetri
 */
public final class CdpAuth {

    private CdpAuth() {}

    private static final Map<String, String> BY_SESSION = Collections.synchronizedMap(new LinkedHashMap<String, String>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) { return size() > 512; }
    });

    /** Remember {@code user} / {@code key} for this session's CDP handshake; a null or empty user or session is ignored. */
    public static void register(String sessionId, String user, String key) {
        if (sessionId == null || sessionId.isEmpty() || user == null || user.isEmpty()) return;
        String pair = user + ":" + (key == null ? "" : key);
        BY_SESSION.put(sessionId, "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
    }

    /** Forget this session's credentials. */
    public static void forget(String sessionId) {
        if (sessionId != null) BY_SESSION.remove(sessionId);
    }

    /** True when credentials are registered for this session. */
    public static boolean has(String sessionId) {
        return sessionId != null && BY_SESSION.containsKey(sessionId);
    }

    /** The device clouds GATF presets (CloudPresets): their hub and CDP hosts live under these domains. */
    static final String[] CLOUD_DOMAINS = { "browserstack.com", "saucelabs.com", "lambdatest.com" };

    /**
     * {@code headers} plus this session's registered Basic auth, when {@code headers} has no Authorization yet (URL
     * user info wins), {@code ws} may get it ({@link #sameSite}) and the handshake is not downgraded from https to
     * ws. Returns {@code headers} itself otherwise.
     */
    public static Map<String, String> apply(String sessionId, Map<String, String> headers, URI ws, URI remote) {
        String auth = sessionId == null ? null : BY_SESSION.get(sessionId);
        if (auth == null || headers.containsKey("Authorization") || ws == null || remote == null) return headers;
        if ("https".equalsIgnoreCase(remote.getScheme()) && !"wss".equalsIgnoreCase(ws.getScheme())) return headers;   // no clear text
        if (!sameSite(CdpEndpoint.host(ws), CdpEndpoint.host(remote))) return headers;
        Map<String, String> h = new LinkedHashMap<>(headers);
        h.put("Authorization", auth);
        return h;
    }

    /**
     * The CDP host {@code a} may get the Grid {@code b}'s credentials: the same host, or both under the same device-cloud
     * domain ({@link #CLOUD_DOMAINS}, {@code -Dgatf.cdp.authDomains}), e.g. {@code cdp.browserstack.com} next to
     * {@code hub-cloud.browserstack.com}.
     */
    static boolean sameSite(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        a = trim(a.toLowerCase(Locale.ROOT));
        b = trim(b.toLowerCase(Locale.ROOT));
        if (a.equals(b)) return true;
        for (String d : domains()) {
            if (under(a, d) && under(b, d)) return true;
        }
        return false;
    }

    private static String trim(String h) {
        while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        return h;
    }

    private static boolean under(String h, String domain) {
        return h.equals(domain) || h.endsWith("." + domain);
    }

    private static java.util.List<String> domains() {
        java.util.List<String> l = new java.util.ArrayList<>(java.util.Arrays.asList(CLOUD_DOMAINS));
        String extra = System.getProperty("gatf.cdp.authDomains", "");
        for (String d : extra.split(",")) {
            d = trim(d.trim().toLowerCase(Locale.ROOT));
            if (d.startsWith(".")) d = d.substring(1);
            if (d.contains(".")) l.add(d);   // a whole TLD ("com", "uk") is never a cloud's domain
        }
        return l;
    }

    /** Tests. */
    static void clear() {
        BY_SESSION.clear();
    }
}
