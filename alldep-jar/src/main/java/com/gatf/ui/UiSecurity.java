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
package com.gatf.ui;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Δ188: the web console's request rules, as pure code (no Grizzly types) so every rule is unit-testable.
 * {@link UiGuard} applies them to Grizzly requests; every {@code ui/*} handler goes through it.
 *
 * <p>The rules, in order:
 * <ol>
 * <li><b>Host</b> (anti DNS-rebinding): when the server is bound to a loopback address, the {@code Host} header must name
 * a loopback host ({@code localhost}, {@code 127.x}, {@code [::1]}) or a host listed in {@code GATF_UI_ALLOWED_HOSTS}.</li>
 * <li><b>Origin</b> (anti CSRF / drive-by): a browser request from another origin is refused, on every method. A request
 * is cross-origin when its {@code Origin} (or, without one, its {@code Referer}) differs from the {@code Host}, when the
 * {@code Origin} is {@code null}, or when it has no {@code Origin} but {@code Sec-Fetch-Site} says {@code cross-site} /
 * {@code same-site}. Origins in {@code GATF_UI_CORS_ORIGINS} are allowed. Non-browser clients (curl, CI, the VS Code
 * extension) send none of these headers and pass.</li>
 * <li><b>CORS</b>: no wildcard. {@code Access-Control-Allow-Origin} is sent only to an allow-listed origin.</li>
 * <li><b>Auth</b> stays where it was ({@code auth.props} users, or the access token, see {@link GatfConfigToolUtil});
 * {@link UiGuard} checks it after the rules above.</li>
 * </ol>
 * Machine endpoints (webhooks) skip the browser rules and authenticate with {@link #verifyHmacSha256}.
 */
public final class UiSecurity {

    /** Header a non-browser client may use instead of the {@code token} query parameter. */
    public static final String TOKEN_HEADER = "X-Gatf-Token";

    private UiSecurity() {
    }

    /** What the server allows. Immutable; built once at start-up from the bind address and the environment. */
    public static final class Policy {
        final boolean enforceHost;
        final Set<String> extraHosts;
        final Set<String> corsOrigins;
        final boolean corsAny;
        final boolean corsHeaders;
        /** Also accept any IP-literal Host (anonymous mode off loopback: DNS rebinding needs a name, not an IP). */
        final boolean ipLiteralHosts;

        public Policy(boolean enforceHost, Set<String> extraHosts, Set<String> corsOrigins, boolean corsHeaders) {
            this(enforceHost, extraHosts, corsOrigins, corsHeaders, false);
        }

        Policy(boolean enforceHost, Set<String> extraHosts, Set<String> corsOrigins, boolean corsHeaders, boolean ipLiteralHosts) {
            this.ipLiteralHosts = ipLiteralHosts;
            this.enforceHost = enforceHost;
            this.extraHosts = lower(extraHosts);
            Set<String> o = new LinkedHashSet<>();
            boolean any = false;
            for (String s : corsOrigins == null ? Collections.<String>emptySet() : corsOrigins) {
                if (s == null || s.trim().isEmpty()) continue;
                if (s.trim().equals("*")) { any = true; continue; }
                String n = normOrigin(s.trim());
                if (n != null) o.add(n);
            }
            this.corsOrigins = Collections.unmodifiableSet(o);
            this.corsAny = any;
            this.corsHeaders = corsHeaders;
        }

        /** The default when nothing configured it: loopback-only Host, no cross-origin callers. */
        public static Policy loopbackDefault() {
            return new Policy(true, null, null, true);
        }

        /**
         * Builds the policy for a server bound to {@code bindHost}: the Host rule applies when the bind address is
         * loopback. {@code allowedHosts} and {@code corsOrigins} are comma lists (env {@code GATF_UI_ALLOWED_HOSTS},
         * {@code GATF_UI_CORS_ORIGINS}); {@code corsEnabled} is the legacy {@code cors.enabled} switch ("false" sends no
         * CORS headers at all).
         */
        public static Policy forBind(String bindHost, String allowedHosts, String corsOrigins, String corsEnabled) {
            return new Policy(isLoopbackHost(bindHost), split(allowedHosts), split(corsOrigins),
                    !"false".equalsIgnoreCase(corsEnabled == null ? "" : corsEnabled.trim()));
        }

        public boolean corsAllowsAnyOrigin() {
            return corsAny;
        }

        /**
         * This policy with the Host rule on, accepting loopback names, allow-listed hosts and IP literals. For anonymous
         * mode on a non-loopback bind (no token): a rebinding attack needs a DNS name, so IP-literal Hosts are safe.
         */
        public Policy withHostRuleForIpLiterals() {
            Set<String> o = new LinkedHashSet<>(corsOrigins);
            if (corsAny) o.add("*");
            return new Policy(true, extraHosts, o, corsHeaders, true);
        }
    }

    /** The outcome for one request: {@code status} 0 = allowed; otherwise the HTTP status to answer with. */
    public static final class Decision {
        public final int status;
        public final String reason;
        /** Value for {@code Access-Control-Allow-Origin}, or null to send no CORS headers. */
        public final String allowOrigin;

        Decision(int status, String reason, String allowOrigin) {
            this.status = status;
            this.reason = reason;
            this.allowOrigin = allowOrigin;
        }

        public boolean allowed() {
            return status == 0;
        }
    }

    /**
     * Applies the Host and Origin rules. Header arguments are the raw values (null when absent).
     */
    public static Decision check(Policy p, String method, String host, String origin, String referer, String secFetchSite) {
        if (p == null) p = Policy.loopbackDefault();
        String h = normHost(host);
        if (h == null) {
            return new Decision(400, "Missing or invalid Host header", null);
        }
        if (p.enforceHost && !hostAllowed(p, h)) {
            return new Decision(403, "Host '" + host + "' is not allowed (DNS-rebinding guard); add it to GATF_UI_ALLOWED_HOSTS", null);
        }

        String allowOrigin = null;
        if (origin != null) {
            String o = origin.trim();
            String no = o.equalsIgnoreCase("null") ? null : normOrigin(o);
            boolean listed = no != null && (p.corsAny || p.corsOrigins.contains(no));
            boolean same = no != null && sameHost(no, h);
            if (!same && !listed) {
                return new Decision(403, "Cross-origin request from '" + o + "' refused; add the origin to GATF_UI_CORS_ORIGINS to allow it", null);
            }
            if (listed && !same && p.corsHeaders) {
                allowOrigin = p.corsAny ? "*" : no;
            }
        } else {
            String site = secFetchSite == null ? "" : secFetchSite.trim().toLowerCase(Locale.ROOT);
            if (site.equals("cross-site") || site.equals("same-site")) {
                return new Decision(403, "Cross-site request refused (Sec-Fetch-Site: " + site + ")", null);
            }
            if (referer != null && !referer.trim().isEmpty()) {
                String nr = normOrigin(referer.trim());
                boolean ok = nr != null && (sameHost(nr, h) || p.corsAny || p.corsOrigins.contains(nr));
                if (!ok) {
                    return new Decision(403, "Cross-origin request refused (Referer)", null);
                }
            }
        }
        return new Decision(0, null, allowOrigin);
    }

    /** True for a state-changing method (the ones CSRF matters most for; the Origin rule covers every method). */
    public static boolean isUnsafeMethod(String method) {
        if (method == null) return true;
        String m = method.toUpperCase(Locale.ROOT);
        return !(m.equals("GET") || m.equals("HEAD") || m.equals("OPTIONS"));
    }

    /** True when {@code host} (an address or name, brackets allowed) is a loopback host. Null/blank counts as loopback. */
    public static boolean isLoopbackHost(String host) {
        if (host == null) return true;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty()) return true;
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.equals("localhost") || h.endsWith(".localhost")) return true;
        if (h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) return true;
        if (h.matches("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")) return true;
        return false;
    }

    /** Constant-time string comparison (null-safe; null never equals). */
    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** A fresh 256-bit random token, URL-safe. */
    public static String newToken() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /**
     * Verifies a webhook signature: {@code signature} is {@code sha256=<hex>} (GitHub style) or bare hex of
     * HMAC-SHA256({@code secret}, {@code body}). Constant time; false on any null/blank/malformed input.
     * Machine endpoints (Δ197 schedule webhooks) call this instead of the session-token check.
     */
    public static boolean verifyHmacSha256(byte[] secret, byte[] body, String signature) {
        if (secret == null || secret.length == 0 || body == null || signature == null) return false;
        String s = signature.trim();
        if (s.regionMatches(true, 0, "sha256=", 0, 7)) s = s.substring(7);
        if (s.length() != 64 || !s.matches("[0-9a-fA-F]+")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] want = mac.doFinal(body);
            byte[] got = new byte[32];
            for (int i = 0; i < 32; i++) {
                got[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
            }
            return MessageDigest.isEqual(want, got);
        } catch (Exception e) {
            return false;
        }
    }

    /** {@code sha256=<hex>} of HMAC-SHA256(secret, body); for senders and tests. */
    public static String signHmacSha256(byte[] secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] d = mac.doFinal(body);
            StringBuilder sb = new StringBuilder("sha256=");
            for (byte x : d) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- helpers ----

    private static boolean hostAllowed(Policy p, String normHost) {
        String name = hostName(normHost);
        return isLoopbackHost(name) || p.extraHosts.contains(name) || p.extraHosts.contains(normHost)
                || (p.ipLiteralHosts && isIpLiteral(name));
    }

    /** Same host:port between a normalised origin (scheme://host:port) and a normalised Host header (host:port). */
    private static boolean sameHost(String normOrigin, String normHost) {
        int i = normOrigin.indexOf("://");
        String hp = i < 0 ? normOrigin : normOrigin.substring(i + 3);
        if (hp.equals(normHost)) return true;
        // Host without a port means the scheme default; compare with the origin's explicit default port.
        String scheme = i < 0 ? "http" : normOrigin.substring(0, i);
        String def = scheme.equals("https") ? ":443" : ":80";
        return hp.equals(normHost + def) || (hp + def).equals(normHost);
    }

    static boolean isIpLiteral(String name) {
        String n = name;
        if (n.startsWith("[") && n.endsWith("]")) return n.length() > 2 && n.substring(1, n.length() - 1).matches("[0-9a-f:.]+");
        return n.matches("(\\d{1,3}\\.){3}\\d{1,3}");
    }

    /** Lower-cased {@code host[:port]} from a Host header, or null when malformed (the port, if any, must be 1-5 digits). */
    static String normHost(String host) {
        if (host == null) return null;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || !h.matches("[a-z0-9._\\-\\[\\]:]+")) return null;
        String namePart;
        if (h.startsWith("[")) {
            int e = h.indexOf(']');
            if (e < 0) return null;
            String rest = h.substring(e + 1);
            if (!rest.isEmpty() && !rest.matches(":\\d{1,5}")) return null;
            namePart = h.substring(0, e + 1);
        } else {
            if (h.indexOf('[') >= 0 || h.indexOf(']') >= 0) return null;
            int c = h.indexOf(':');
            if (c >= 0 && (c != h.lastIndexOf(':') || !h.substring(c).matches(":\\d{1,5}"))) return null;   // bare IPv6 / bad port
            namePart = c >= 0 ? h.substring(0, c) : h;
        }
        if (namePart.isEmpty() || namePart.equals("[]")) return null;
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(']') < colon && h.indexOf(':') == colon) {
            // host:port; strip a trailing dot on the name part too
            String n = h.substring(0, colon);
            if (n.endsWith(".")) n = n.substring(0, n.length() - 1);
            h = n + h.substring(colon);
        }
        return h;
    }

    private static String hostName(String normHost) {
        if (normHost.startsWith("[")) {
            int e = normHost.indexOf(']');
            return e < 0 ? normHost : normHost.substring(0, e + 1);
        }
        int c = normHost.lastIndexOf(':');
        return c > 0 && normHost.indexOf(':') == c ? normHost.substring(0, c) : normHost;
    }

    /** {@code scheme://host[:port]} (lower case, no path) from an Origin or URL, or null when not http(s). */
    static String normOrigin(String s) {
        try {
            URI u = new URI(s.trim());
            String scheme = u.getScheme() == null ? null : u.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
            String host = u.getHost();
            if (host == null) return null;
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
            return scheme + "://" + host + (u.getPort() >= 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return null;
        }
    }

    private static Set<String> split(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null) return out;
        for (String s : csv.split(",")) {
            if (!s.trim().isEmpty()) out.add(s.trim());
        }
        return out;
    }

    private static Set<String> lower(Set<String> in) {
        Set<String> out = new LinkedHashSet<>();
        if (in != null) for (String s : in) if (s != null && !s.trim().isEmpty()) out.add(s.trim().toLowerCase(Locale.ROOT));
        return Collections.unmodifiableSet(out);
    }
}
