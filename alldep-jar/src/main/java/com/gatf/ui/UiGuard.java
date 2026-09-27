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

import java.nio.charset.StandardCharsets;

import org.glassfish.grizzly.http.Method;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.grizzly.http.server.Response;

/**
 * Δ188: the one guard every {@code ui/*} endpoint calls first. See {@code docs/security.md} ("Adding an endpoint").
 *
 * <pre>
 *   // browser / console endpoints (session token + Host + Origin rules):
 *   if (!UiGuard.guard(mojo, request, response)) return;
 *   // machine endpoints (webhooks; no browser rules, HMAC instead of the session token):
 *   if (!UiGuard.guardWebhook(request, response, secret, body, request.getHeader("X-Gatf-Signature"))) return;
 * </pre>
 *
 * A refused request has its status (400/401/403) and a short plain-text reason already written.
 */
public final class UiGuard {

    private static volatile UiSecurity.Policy policy = UiSecurity.Policy.loopbackDefault();

    private UiGuard() {
    }

    /** Set once at server start ({@link GatfConfigToolUtil#execute}). Tests may set their own. */
    public static void setPolicy(UiSecurity.Policy p) {
        policy = p == null ? UiSecurity.Policy.loopbackDefault() : p;
    }

    public static UiSecurity.Policy getPolicy() {
        return policy;
    }

    /**
     * Host + Origin rules, then authentication, then CORS headers for an allow-listed origin. Answers a CORS
     * preflight ({@code OPTIONS}) itself. Returns true when the handler may go on.
     */
    public static boolean guard(GatfConfigToolMojoInt mojo, Request request, Response response) {
        if (!browserRules(request, response)) return false;
        UiSecurity.Decision d = decide(request);
        if (Method.OPTIONS.equals(request.getMethod())) {
            // preflight: only reached for a same-origin or allow-listed origin; no auth (browsers send no token here)
            response.setStatus(204);
            return false;
        }
        if (mojo != null && !mojo.isAuthenticated(request)) {
            response.setStatus(401);
            return false;
        }
        return d.allowed();
    }

    /**
     * Re-registers every handler of {@code cfg} behind {@link #wrap}, so no endpoint (including ones other cards add
     * later in {@code execute()}) skips the Host/Origin rules. Call once, after the last {@code addHttpHandler} and
     * before {@code server.start()}. Handlers already wrapped are left alone.
     */
    public static void guardAll(org.glassfish.grizzly.http.server.ServerConfiguration cfg) {
        java.util.Map<org.glassfish.grizzly.http.server.HttpHandler, org.glassfish.grizzly.http.server.HttpHandlerRegistration[]> m =
                new java.util.LinkedHashMap<>(cfg.getHttpHandlersWithMapping());
        for (java.util.Map.Entry<org.glassfish.grizzly.http.server.HttpHandler, org.glassfish.grizzly.http.server.HttpHandlerRegistration[]> e : m.entrySet()) {
            if (e.getKey() instanceof Wrapped) continue;
            boolean navigable = false;
            for (org.glassfish.grizzly.http.server.HttpHandlerRegistration r : e.getValue()) {
                String path = r.getContextPath() == null ? "" : r.getContextPath();
                if (path.isEmpty() || path.equals("/") || path.equals("/app")) navigable = true;
                // Δ197a (wave-1 merge): webhooks authenticate by their own HMAC signature (refused unsigned) and come
                // from CI with no browser Origin and no console token, so they get the Host rule only, like the pages.
                if (path.equals("/trigger")) navigable = true;
            }
            cfg.removeHttpHandler(e.getKey());
            cfg.addHttpHandler(wrap(e.getKey(), navigable), e.getValue());
        }
    }

    /**
     * A handler that applies the browser rules before {@code inner}. {@code navigable} handlers (the console's static
     * pages and the root redirect) get the Host rule only, so a link to the console from another site still opens it;
     * every other handler gets Host + Origin and answers CORS preflights.
     */
    public static org.glassfish.grizzly.http.server.HttpHandler wrap(final org.glassfish.grizzly.http.server.HttpHandler inner, final boolean navigable) {
        return new Wrapped(inner, navigable);
    }

    static final class Wrapped extends org.glassfish.grizzly.http.server.HttpHandler {
        final org.glassfish.grizzly.http.server.HttpHandler inner;
        final boolean navigable;

        Wrapped(org.glassfish.grizzly.http.server.HttpHandler inner, boolean navigable) {
            super(inner.getName());
            this.inner = inner;
            this.navigable = navigable;
        }

        @Override
        public void service(Request request, Response response) throws Exception {
            if (navigable) {
                UiSecurity.Decision d = UiSecurity.check(policy, String.valueOf(request.getMethod()),
                        request.getHeader("Host"), null, null, null);
                if (!d.allowed()) {
                    refuse(response, d.status, d.reason);
                    return;
                }
            } else {
                if (!browserRules(request, response)) return;
                if (Method.OPTIONS.equals(request.getMethod())) {
                    response.setStatus(204);
                    return;
                }
            }
            inner.service(request, response);
        }

        @Override
        public void start() {
            inner.start();
        }

        @Override
        public void destroy() {
            inner.destroy();
        }
    }

    /** Host + Origin rules only (no auth): for {@code /login} and the debugger socket. Sets CORS headers when allowed. */
    public static boolean browserRules(Request request, Response response) {
        UiSecurity.Decision d = decide(request);
        if (!d.allowed()) {
            refuse(response, d.status, d.reason);
            return false;
        }
        if (d.allowOrigin != null) {
            response.setHeader("Access-Control-Allow-Origin", d.allowOrigin);
            if (!"*".equals(d.allowOrigin)) response.addHeader("Vary", "Origin");
            response.setHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, PUT");
            response.setHeader("Access-Control-Allow-Headers", "Content-Type, " + UiSecurity.TOKEN_HEADER);
        }
        return true;
    }

    /**
     * Machine endpoints (webhooks): the Host rule only (a CI system posts with no Origin), then an HMAC-SHA256
     * signature over the raw {@code body} with {@code secret}. A missing secret refuses every call (fail closed).
     */
    public static boolean guardWebhook(Request request, Response response, byte[] secret, byte[] body, String signature) {
        UiSecurity.Decision d = UiSecurity.check(policy, String.valueOf(request.getMethod()), request.getHeader("Host"),
                null, null, null);
        if (!d.allowed()) {
            refuse(response, d.status, d.reason);
            return false;
        }
        if (!UiSecurity.verifyHmacSha256(secret, body, signature)) {
            refuse(response, 401, "Missing or invalid webhook signature");
            return false;
        }
        return true;
    }

    /**
     * Reads at most {@code maxBytes} of the request body (for a webhook signature check). Returns null after answering
     * {@code 413} when the body is larger.
     */
    public static byte[] readBodyCapped(Request request, Response response, int maxBytes) throws java.io.IOException {
        java.io.InputStream in = request.getInputStream();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > maxBytes) {
                refuse(response, 413, "Request body larger than " + maxBytes + " bytes");
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static UiSecurity.Decision decide(Request request) {
        return UiSecurity.check(policy, String.valueOf(request.getMethod()), request.getHeader("Host"),
                request.getHeader("Origin"), request.getHeader("Referer"), request.getHeader("Sec-Fetch-Site"));
    }

    private static void refuse(Response response, int status, String reason) {
        try {
            response.setStatus(status);
            byte[] b = (reason == null ? "Refused" : reason).getBytes(StandardCharsets.UTF_8);
            response.setContentType("text/plain; charset=utf-8");
            response.setContentLength(b.length);
            response.getOutputStream().write(b);
        } catch (Exception e) {
            // the status is what matters; the body is best-effort
        }
    }
}
