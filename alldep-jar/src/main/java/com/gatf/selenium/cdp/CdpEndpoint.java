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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ214: where a session's browser-level DevTools websocket is, from its capabilities alone (pure, no Selenium types).
 * <ul>
 *  <li><b>Grid:</b> {@code se:cdp}, with the D-1 host rewrite: when it names an address only the Grid's network can
 *      reach (a private / loopback IP or a container name, see {@link #internal}), the scheme, host and port become those
 *      of the Grid URL GATF connected to, and a path prefix of that URL (a Grid behind a reverse proxy) is kept.
 *      {@code -Dgatf.cdp.rewrite=false} uses {@code se:cdp} as is.</li>
 *  <li><b>Local:</b> {@code goog:chromeOptions.debuggerAddress} / {@code ms:edgeOptions.debuggerAddress}, then
 *      {@code GET http://<address>/json/version} → {@code webSocketDebuggerUrl}.</li>
 * </ul>
 * Only Chromium sessions (Chrome, Chromium, Edge) have one; Firefox and Safari never do.
 *
 * @author Sumeet Chhetri
 */
public final class CdpEndpoint {

    private static final ObjectMapper OM = new ObjectMapper();

    /** The websocket (Grid) or the {@code /json/version} URL (local). */
    public final URI uri;
    /** True when {@link #uri} is a {@code /json/version} URL still to resolve. */
    public final boolean local;
    /** Headers for the websocket handshake (Grid basic auth from the Grid URL's user info). */
    public final Map<String, String> headers;

    private CdpEndpoint(URI uri, boolean local, Map<String, String> headers) {
        this.uri = uri;
        this.local = local;
        this.headers = headers;
    }

    /** Δ216: this endpoint with other handshake headers (ClientConfig auth, {@link CdpAuth#apply}). */
    CdpEndpoint withHeaders(Map<String, String> h) {
        return h == headers ? this : new CdpEndpoint(uri, local, h);
    }

    /** True for Chrome, Chromium and Edge sessions (by browserName or their vendor options). */
    public static boolean chromium(Map<String, ?> caps) {
        if (caps == null) return false;
        String b = String.valueOf(caps.get("browserName")).toLowerCase(Locale.ROOT);
        return b.contains("chrome") || b.contains("chromium") || b.contains("edge")
                || caps.containsKey("goog:chromeOptions") || caps.containsKey("ms:edgeOptions");
    }

    /**
     * The endpoint for a session with these capabilities, or null when it has none (not Chromium, or no
     * {@code se:cdp} / {@code debuggerAddress}). {@code remote} is the Grid URL the session was created on (null for a
     * local driver).
     */
    public static CdpEndpoint of(Map<String, ?> caps, URI remote) {
        if (!chromium(caps)) return null;
        Object se = caps.get("se:cdp");
        if (se != null && !String.valueOf(se).trim().isEmpty()) {
            URI u = URI.create(String.valueOf(se).trim());
            boolean rewrite = !"false".equalsIgnoreCase(System.getProperty("gatf.cdp.rewrite", "true").trim());
            return new CdpEndpoint(rewrite ? rewrite(u, remote) : u, false, headers(remote));
        }
        String addr = debuggerAddress(caps);
        if (addr == null) return null;
        return new CdpEndpoint(URI.create("http://" + addr + "/json/version"), true, new LinkedHashMap<String, String>());
    }

    @SuppressWarnings("unchecked")
    static String debuggerAddress(Map<String, ?> caps) {
        for (String k : new String[] { "goog:chromeOptions", "ms:edgeOptions" }) {
            Object o = caps.get(k);
            if (o instanceof Map) {
                Object a = ((Map<String, Object>) o).get("debuggerAddress");
                if (a != null && !String.valueOf(a).trim().isEmpty()) return String.valueOf(a).trim();
            }
        }
        return null;
    }

    /**
     * D-1: {@code se:cdp} with the Grid URL's scheme (http → ws, https → wss), host and port. A path prefix on the
     * Grid URL (other than Selenium's legacy {@code /wd/hub}) is put in front of the {@code se:cdp} path unless it is
     * already there. Unchanged when {@code remote} is null.
     */
    public static URI rewrite(URI seCdp, URI remote) {
        String rhost = host(remote);
        if (rhost == null || !internal(host(seCdp)) || rhost.equalsIgnoreCase(String.valueOf(host(seCdp)))) {
            return seCdp;   // already reachable (a cloud's own CDP host is kept), or nothing to swap in
        }
        String scheme = "https".equalsIgnoreCase(remote.getScheme()) ? "wss" : "ws";
        String prefix = remote.getRawPath() == null ? "" : remote.getRawPath();
        while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
        if (prefix.endsWith("/wd/hub")) prefix = prefix.substring(0, prefix.length() - "/wd/hub".length());
        String path = seCdp.getRawPath() == null ? "" : seCdp.getRawPath();
        if (!prefix.isEmpty() && !path.startsWith(prefix + "/")) path = prefix + path;
        StringBuilder b = new StringBuilder(scheme).append("://").append(rhost.contains(":") && !rhost.startsWith("[") ? "[" + rhost + "]" : rhost);
        int port = port(remote);
        if (port > 0) b.append(':').append(port);
        b.append(path);
        if (seCdp.getRawQuery() != null) b.append('?').append(seCdp.getRawQuery());
        return URI.create(b.toString());
    }

    /** The host of {@code u}, also for names {@link URI#getHost()} rejects (docker-compose {@code selenium_hub}). */
    static String host(URI u) {
        if (u == null) return null;
        if (u.getHost() != null) return u.getHost();
        String a = u.getRawAuthority();
        if (a == null) return null;
        a = a.substring(a.lastIndexOf('@') + 1);
        if (a.startsWith("[")) return a.substring(0, a.indexOf(']') + 1);
        int c = a.lastIndexOf(':');
        return c >= 0 ? a.substring(0, c) : a;
    }

    static int port(URI u) {
        if (u.getHost() != null) return u.getPort();
        String a = u.getRawAuthority();
        a = a.substring(a.lastIndexOf('@') + 1);
        int c = a.lastIndexOf(':');
        try {
            return c > a.lastIndexOf(']') ? Integer.parseInt(a.substring(c + 1)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * D-1: an address only the Grid's own network can reach: a private, loopback or link-local IP, or a single-label
     * name (a container name such as {@code selenium-hub}). A public name such as a cloud's CDP host is kept.
     */
    static boolean internal(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
        if (h.contains(":")) {   // IPv6
            String l = h.toLowerCase(Locale.ROOT);
            return l.equals("::1") || l.startsWith("fc") || l.startsWith("fd") || l.startsWith("fe80");
        }
        if (h.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
            String[] p = h.split("\\.");
            int a = Integer.parseInt(p[0]), b = Integer.parseInt(p[1]);
            return a == 10 || a == 127 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168) || (a == 169 && b == 254);
        }
        return !h.contains(".");
    }

    /** Basic auth for the Grid from the user info of its URL (empty when there is none). */
    public static Map<String, String> headers(URI remote) {
        Map<String, String> h = new LinkedHashMap<>();
        String raw = remote == null ? null : remote.getRawUserInfo();
        if (raw == null && remote != null && remote.getRawAuthority() != null && remote.getRawAuthority().contains("@")) {
            raw = remote.getRawAuthority().substring(0, remote.getRawAuthority().lastIndexOf('@'));   // a host URI rejects
        }
        if (raw != null && !raw.isEmpty()) {
            String ui = java.net.URLDecoder.decode(raw, StandardCharsets.UTF_8);
            h.put("Authorization", "Basic " + Base64.getEncoder().encodeToString(ui.getBytes(StandardCharsets.UTF_8)));
        }
        return h;
    }

    /**
     * The websocket to connect to: {@link #uri} for the Grid; for a local browser the {@code webSocketDebuggerUrl} of
     * {@code /json/version}, read with {@code httpGet}.
     */
    public URI websocket(Function<URI, String> httpGet) {
        if (!local) return uri;
        String body = httpGet.apply(uri);
        try {
            JsonNode n = OM.readTree(body);
            JsonNode w = n == null ? null : n.get("webSocketDebuggerUrl");
            if (w == null || w.asText().isEmpty()) throw new IllegalStateException("no webSocketDebuggerUrl in " + uri);
            return URI.create(w.asText());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read " + uri + " (" + e.getMessage() + ")", e);
        }
    }

    @Override
    public String toString() {
        return (local ? "local " : "grid ") + CdpClient.safe(uri);
    }
}
