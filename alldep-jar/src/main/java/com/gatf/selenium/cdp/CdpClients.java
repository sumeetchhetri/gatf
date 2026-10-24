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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.openqa.selenium.HasCapabilities;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.remote.CommandExecutor;
import org.openqa.selenium.remote.HttpCommandExecutor;
import org.openqa.selenium.remote.RemoteWebDriver;

/**
 * Δ214: one {@link CdpClient} per browser session, attached to the session's first tab, shared by everything that
 * speaks CDP for that session (session features, trace, route), as Selenium's per-driver DevTools was. Opened on
 * first use; {@link #fresh} replaces it (initBrowser), {@link #close} ends it (script end).
 *
 * @author Sumeet Chhetri
 */
public final class CdpClients {

    private CdpClients() {}

    private static final Map<String, CdpClient> CLIENTS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> WARNED = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> FAILED = new ConcurrentHashMap<>();   // sessions whose CDP connection failed

    /** {@code -Dgatf.cdp.disable=true}: no CDP at all (Δ212). */
    public static boolean disabled() {
        return com.gatf.selenium.trace.BrowserProtocol.cdpDisabled();
    }

    /** The session's CDP endpoint, or null (not Chromium, no se:cdp / debuggerAddress, or CDP switched off). */
    public static CdpEndpoint endpoint(WebDriver d) {
        if (disabled() || !(d instanceof HasCapabilities)) return null;
        try {
            URI remote = remoteUrl(d);
            CdpEndpoint ep = CdpEndpoint.of(((HasCapabilities) d).getCapabilities().asMap(), remote);
            // Δ216: ClientConfig credentials (device clouds) on the Grid handshake; URL user info still wins
            return ep == null || ep.local ? ep : ep.withHeaders(CdpAuth.apply(sessionId(d), ep.headers, ep.uri, remote));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True when the session advertises a CDP endpoint (no connection is made). */
    public static boolean available(WebDriver d) {
        return endpoint(d) != null;
    }

    /** The open client for this session, opening and attaching it first if needed; null when there is no CDP. */
    public static CdpClient get(WebDriver d) {
        String sid = sessionId(d);
        if (sid == null) return null;
        CdpClient c = CLIENTS.get(sid);
        if (c != null && c.isOpen()) return c;
        if (FAILED.containsKey(sid)) return null;   // verifier M2: one attempt per session (fresh() tries again)
        synchronized (CLIENTS) {
            c = CLIENTS.get(sid);
            if (c != null && c.isOpen()) return c;
            if (FAILED.containsKey(sid)) return null;
            if (c != null) {   // the browser closed it: say so once, listeners do not carry over
                CLIENTS.remove(sid);
                System.out.println("[gatf] CDP connection for this session was closed by the browser (" + c + "); reconnecting, earlier CDP listeners end");
            }
            CdpEndpoint ep = endpoint(d);
            if (ep == null) return null;
            try {
                c = connect(ep);
                String handle = null;
                try { handle = d.getWindowHandle(); } catch (RuntimeException e) { /* attach picks the first page */ }
                c.attach(handle);
            } catch (RuntimeException e) {
                if (c != null) c.close();
                FAILED.put(sid, Boolean.TRUE);
                if (WARNED.putIfAbsent(sid, Boolean.TRUE) == null) {
                    System.out.println("[gatf] WARNING: cannot open the CDP connection for this session (" + ep + ": " + e.getMessage()
                            + "); continuing without CDP");
                }
                return null;
            }
            CLIENTS.put(sid, c);
            return c;
        }
    }

    /** True when this session's CDP connection was tried and failed (no new attempt until {@link #fresh}). */
    public static boolean failed(WebDriver d) {
        String sid = sessionId(d);
        return sid != null && FAILED.containsKey(sid);
    }

    /** True when this session's client is open (no connection is made). */
    public static boolean isOpen(WebDriver d) {
        String sid = sessionId(d);
        CdpClient c = sid == null ? null : CLIENTS.get(sid);
        return c != null && c.isOpen();
    }

    /** Close this session's client (its listeners go with it) and open a new one: Selenium's createSession + clearListeners. */
    public static CdpClient fresh(WebDriver d) {
        drop(sessionId(d));   // Δ216: not close(): the session goes on, so its ClientConfig auth stays
        String sid = sessionId(d);
        if (sid != null) FAILED.remove(sid);
        return get(d);
    }

    /** Close and forget this session's client. */
    public static void close(WebDriver d) {
        String sid = sessionId(d);
        if (sid == null) return;
        drop(sid);
        CdpAuth.forget(sid);   // Δ216: the script ended this session
    }

    private static void drop(String sid) {
        if (sid == null) return;
        CdpClient c = CLIENTS.remove(sid);
        FAILED.remove(sid);
        WARNED.remove(sid);
        if (c != null) c.close();
    }

    /** A new browser-level client (no page attached) for this session; the caller closes it. */
    public static CdpClient browser(WebDriver d) {
        CdpEndpoint ep = endpoint(d);
        if (ep == null) throw new IllegalStateException("no browser-level CDP endpoint (se:cdp / debuggerAddress)");
        return connect(ep);
    }

    private static CdpClient connect(CdpEndpoint ep) {
        Duration t = CdpClient.defaultTimeout();
        return CdpClient.open(ep.websocket(u -> httpGet(u, t)), ep.headers, t);
    }

    static String httpGet(URI u, Duration timeout) {
        try {
            HttpClient h = HttpClient.newBuilder().connectTimeout(timeout).proxy(HttpClient.Builder.NO_PROXY).build();   // a local browser
            HttpResponse<String> r = h.send(HttpRequest.newBuilder(u).timeout(timeout).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) throw new IllegalStateException(u + " answered " + r.statusCode());
            return r.body();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("cannot read " + u + " (" + e.getMessage() + ")", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted reading " + u, e);
        }
    }

    /** The Grid URL a remote session was created on; null for a local driver (its executor talks to a local driver service). */
    static URI remoteUrl(WebDriver d) {
        if (!(d instanceof RemoteWebDriver)) return null;
        try {
            CommandExecutor ex = unwrap(((RemoteWebDriver) d).getCommandExecutor());
            if (ex instanceof org.openqa.selenium.remote.service.DriverCommandExecutor) return null;
            if (ex instanceof HttpCommandExecutor) {
                java.net.URL u = ((HttpCommandExecutor) ex).getAddressOfRemoteServer();
                return u == null ? null : u.toURI();
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    /**
     * Verifier BLOCKER: Selenium 4.54 wraps a RemoteWebDriver's executor in {@code TracedCommandExecutor} (tracing is
     * on by default), which is not an HttpCommandExecutor. Its {@code delegate} is, read reflectively (private field).
     */
    static CommandExecutor unwrap(CommandExecutor ex) {
        for (int i = 0; i < 4 && ex != null && !(ex instanceof HttpCommandExecutor); i++) {
            CommandExecutor inner = null;
            for (Class<?> k = ex.getClass(); k != null && inner == null; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (!CommandExecutor.class.isAssignableFrom(f.getType())) continue;
                    try {
                        f.setAccessible(true);
                        inner = (CommandExecutor) f.get(ex);
                    } catch (Exception | LinkageError e) {
                        inner = null;
                    }
                    if (inner != null) break;
                }
            }
            if (inner == null || inner == ex) return ex;
            ex = inner;
        }
        return ex;
    }

    private static String sessionId(WebDriver d) {
        try {
            return d instanceof RemoteWebDriver && ((RemoteWebDriver) d).getSessionId() != null ? ((RemoteWebDriver) d).getSessionId().toString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
