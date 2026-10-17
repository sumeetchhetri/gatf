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
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ214: a small, version-neutral Chrome DevTools Protocol client over the browser's DevTools websocket. Commands and
 * events are plain method names with JSON maps, so no {@code selenium-devtools-vNN} binding is needed and a newer
 * Chrome needs no GATF release; a method Chrome dropped answers {@link CdpException#methodNotFound()}.
 *
 * <ul>
 *  <li>{@link #open} connects to a browser-level endpoint ({@code se:cdp}, or {@code webSocketDebuggerUrl} from
 *      {@code /json/version}; see {@link CdpEndpoint}).</li>
 *  <li>{@link #attach} attaches to a page in flat mode ({@code Target.attachToTarget}, {@code flatten: true}). From then
 *      on {@link #send} and {@link #on} use that page's session, as Selenium's DevTools did. The page session
 *      auto-attaches its own children (iframes, workers), and the browser session auto-attaches new targets (tabs,
 *      {@code Target.setAutoAttach}), which {@link #targets()} lists and {@link #sendTo} / {@link #onAny} reach.</li>
 *  <li>Events are dispatched in arrival order on one daemon thread per client, never on the socket thread, so a
 *      listener may send commands (netapix answers {@code Fetch.requestPaused} that way).</li>
 * </ul>
 *
 * Transport: the JDK {@code java.net.http.WebSocket}. It has no message-size limit (screencast frames, response bodies
 * and CPU profiles are large), takes the JVM proxy settings ({@code ProxySelector.getDefault()}, so the
 * {@code http(s).proxyHost} / {@code http.nonProxyHosts} properties apply as they did to Selenium's JDK client), and
 * keeps this class free of Selenium types, so it is tested against an in-process fake server. Grid basic auth comes
 * in as a header ({@link CdpEndpoint#headers}).
 *
 * @author Sumeet Chhetri
 */
public final class CdpClient implements AutoCloseable {

    /** Default command timeout: Selenium's DevTools default (10 s); {@code -Dgatf.cdp.timeoutMs} overrides it. */
    public static Duration defaultTimeout() {
        try {
            long ms = Long.parseLong(System.getProperty("gatf.cdp.timeoutMs", "10000").trim());
            return Duration.ofMillis(ms > 0 ? ms : 10000);
        } catch (NumberFormatException e) {
            return Duration.ofSeconds(10);
        }
    }

    private static final ObjectMapper OM = new ObjectMapper();
    private static final boolean DEBUG = Boolean.getBoolean("gatf.cdp.debug");
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<Map<String, Object>>() {};

    private final URI uri;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, List<Consumer<Map<String, Object>>>> listeners = new ConcurrentHashMap<>();
    private final Map<String, List<BiConsumer<String, Map<String, Object>>>> anyListeners = new ConcurrentHashMap<>();
    private final Map<String, String> targets = new ConcurrentHashMap<>();   // followed targetId -> sessionId
    private final ExecutorService events;
    private final Object sendLock = new Object();
    private volatile WebSocket ws;
    private volatile HttpClient http;
    private volatile boolean closed;
    private volatile String sessionId;   // the attached page session (null: browser level)
    private volatile String targetId;
    private volatile String attaching;   // the page being attached (its attachedToTarget event can beat the answer)

    private static final class Pending {
        final String method;
        final CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
        Pending(String method) { this.method = method; }
    }

    private CdpClient(URI uri) {
        this.uri = uri;
        this.events = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "gatf-cdp-events");
            t.setDaemon(true);
            return t;
        });
    }

    /** Open a connection to a browser-level (or page-level) DevTools websocket. */
    public static CdpClient open(URI ws, Map<String, String> headers, Duration connectTimeout) {
        CdpClient c = new CdpClient(ws);
        HttpClient.Builder hb = HttpClient.newBuilder().connectTimeout(connectTimeout);
        if (java.net.ProxySelector.getDefault() != null) hb.proxy(java.net.ProxySelector.getDefault());   // the JVM proxy settings
        HttpClient http = hb.build();
        c.http = http;
        WebSocket.Builder b = http.newWebSocketBuilder().connectTimeout(connectTimeout);
        if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
        try {
            c.ws = b.buildAsync(ws, c.new Reader()).get(connectTimeout.toMillis() + 1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            c.shutdown("interrupted");
            throw new CdpException("connect", CdpException.CLOSED, "interrupted while connecting to " + safe(ws));
        } catch (ExecutionException | TimeoutException e) {
            c.shutdown("connect failed");
            Throwable t = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            throw new CdpException("connect", CdpException.CLOSED, "cannot open " + safe(ws) + " (" + t + ")");
        }
        return c;
    }

    /**
     * Attach to the page {@code target} in flat mode and make it this client's session; when {@code target} is not a
     * page target id (or null), the first {@code page} target. Then auto-attach the page's children (as Selenium did)
     * and follow new tabs from the browser session. Returns this.
     */
    public CdpClient attach(String target) {
        String t = target;
        attaching = target;
        Map<String, Object> r = null;
        if (t != null) {
            try {
                r = sendTo(null, "Target.attachToTarget", params("targetId", t, "flatten", true), defaultTimeout());
            } catch (CdpException notAPage) {
                if (notAPage.closed() || notAPage.timedOut()) throw notAPage;
                r = null;
            }
        }
        if (r == null) {
            t = firstPage();
            attaching = t;
            if (t == null) throw new CdpException("Target.attachToTarget", -32000, "no page target to attach to");
            r = sendTo(null, "Target.attachToTarget", params("targetId", t, "flatten", true), defaultTimeout());
        }
        this.targetId = t;
        this.sessionId = String.valueOf(r.get("sessionId"));
        try {   // the page's own children (OOPIF iframes, workers): what Selenium's DevTools.createSession did
            sendTo(sessionId, "Target.setAutoAttach", params("autoAttach", true, "waitForDebuggerOnStart", false, "flatten", true), defaultTimeout());
        } catch (CdpException ignored) { /* an older or newer Chrome without it: nothing is lost for the page itself */ }
        if (Boolean.parseBoolean(System.getProperty("gatf.cdp.followTabs", "true"))) try {   // follow new targets (tabs) from the browser session
            sendTo(null, "Target.setAutoAttach", params("autoAttach", true, "waitForDebuggerOnStart", false, "flatten", true), defaultTimeout());
        } catch (CdpException ignored) { /* Grid / Chrome refused: tabs are simply not followed */ }
        return this;
    }

    @SuppressWarnings("unchecked")
    private String firstPage() {
        Map<String, Object> r = sendTo(null, "Target.getTargets", new LinkedHashMap<String, Object>(), defaultTimeout());
        Object infos = r.get("targetInfos");
        if (!(infos instanceof List)) return null;
        for (Object o : (List<Object>) infos) {
            if (o instanceof Map && "page".equals(((Map<String, Object>) o).get("type"))) return String.valueOf(((Map<String, Object>) o).get("targetId"));
        }
        return null;
    }

    /** The attached page's session id, or null for a browser-level client. */
    public String sessionId() { return sessionId; }

    /** The attached page's target id, or null. */
    public String targetId() { return targetId; }

    /** The followed targets (tabs and the page's children) other than the attached page: target id → session id. */
    public Map<String, String> targets() {
        Map<String, String> m = new LinkedHashMap<>(targets);
        if (targetId != null) m.remove(targetId);
        return Collections.unmodifiableMap(m);
    }

    public boolean isOpen() { return !closed && ws != null && !ws.isOutputClosed() && !ws.isInputClosed(); }

    /** Send on the attached page session (browser level before {@link #attach}), with the default timeout. */
    public Map<String, Object> send(String method, Map<String, ?> params) {
        return sendTo(sessionId, method, params, defaultTimeout());
    }

    public Map<String, Object> send(String method, Map<String, ?> params, Duration timeout) {
        return sendTo(sessionId, method, params, timeout);
    }

    /** Send on {@code session} (null: the browser session). Returns the result map (never null). */
    public Map<String, Object> sendTo(String session, String method, Map<String, ?> params, Duration timeout) {
        if (closed || ws == null) throw new CdpException(method, CdpException.CLOSED, "the CDP connection is closed");
        long id = ids.incrementAndGet();
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("id", id);
        msg.put("method", method);
        msg.put("params", params == null ? Collections.emptyMap() : params);
        if (session != null) msg.put("sessionId", session);
        Pending p = new Pending(method);
        pending.put(id, p);
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            if (closed) throw new CdpException(method, CdpException.CLOSED, "the CDP connection is closed");   // closed meanwhile
            String text = OM.writeValueAsString(msg);
            synchronized (sendLock) {   // one text message at a time on the JDK socket
                try {
                    ws.sendText(text, true).get(remaining(deadline), TimeUnit.MILLISECONDS);
                } catch (IllegalStateException | TimeoutException e) {   // an earlier send still pending, or this one stuck
                    throw new CdpException(method, CdpException.TIMEOUT, "could not send within " + timeout.toMillis() + " ms (" + e + ")");
                }
            }
            return p.f.get(remaining(deadline), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new CdpException(method, CdpException.TIMEOUT, "no answer within " + timeout.toMillis() + " ms");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof CdpException) throw (CdpException) c;
            throw new CdpException(method, CdpException.CLOSED, String.valueOf(c));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CdpException(method, CdpException.CLOSED, "interrupted");
        } catch (java.io.IOException e) {
            throw new CdpException(method, -32602, "cannot encode the params (" + e.getMessage() + ")");
        } finally {
            pending.remove(id);
        }
    }

    private static long remaining(long deadline) {
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
    }

    /** Listen to {@code event} on the attached page session. Returns the call that removes this listener. */
    public Runnable on(String event, Consumer<Map<String, Object>> l) {
        List<Consumer<Map<String, Object>>> ls = listeners.computeIfAbsent(event, k -> new CopyOnWriteArrayList<>());
        ls.add(l);
        return () -> ls.remove(l);
    }

    /** Listen to {@code event} on every session (session id, or null for the browser session, and params). */
    public Runnable onAny(String event, BiConsumer<String, Map<String, Object>> l) {
        List<BiConsumer<String, Map<String, Object>>> ls = anyListeners.computeIfAbsent(event, k -> new CopyOnWriteArrayList<>());
        ls.add(l);
        return () -> ls.remove(l);
    }

    /** Drop every listener (Selenium's {@code DevTools.clearListeners}). */
    public void clearListeners() {
        listeners.clear();
        anyListeners.clear();
    }

    @Override
    public void close() {
        if (closed) return;
        WebSocket w = ws;
        closed = true;   // no new sends; pending ones fail in shutdown
        if (w != null) {
            try { w.sendClose(WebSocket.NORMAL_CLOSURE, "").get(2, TimeUnit.SECONDS); } catch (Exception ignored) { }
            try { w.abort(); } catch (Exception ignored) { }
        }
        shutdown("closed by GATF");
    }

    private void shutdown(String why) {
        closed = true;
        for (Pending p : new ArrayList<>(pending.values())) {
            p.f.completeExceptionally(new CdpException(p.method, CdpException.CLOSED, "the CDP connection closed (" + why + ")"));
        }
        pending.clear();
        events.shutdown();
        HttpClient h = http;
        http = null;
        if (h != null) {
            try { h.shutdownNow(); } catch (RuntimeException | LinkageError ignored) { /* its selector thread ends with it */ }
        }
    }

    // --- incoming messages ---

    @SuppressWarnings("unchecked")
    void handle(String text) {
        Map<String, Object> m;
        try {
            m = OM.readValue(text, MAP);
        } catch (Exception e) {
            return;   // not JSON: ignore, as Chrome never sends it
        }
        Object id = m.get("id");
        if (id instanceof Number) {
            Pending p = pending.get(((Number) id).longValue());
            if (p == null) return;
            Object err = m.get("error");
            if (err instanceof Map) {
                Map<String, Object> e = (Map<String, Object>) err;
                int code = e.get("code") instanceof Number ? ((Number) e.get("code")).intValue() : -32000;
                String msg = String.valueOf(e.get("message")) + (e.get("data") != null ? ": " + e.get("data") : "");
                p.f.completeExceptionally(new CdpException(p.method, code, msg));
            } else {
                Object r = m.get("result");
                p.f.complete(r instanceof Map ? (Map<String, Object>) r : new LinkedHashMap<String, Object>());
            }
            return;
        }
        Object method = m.get("method");
        if (!(method instanceof String)) return;
        final String ev = (String) method;
        final String sid = m.get("sessionId") == null ? null : String.valueOf(m.get("sessionId"));
        final Map<String, Object> params = m.get("params") instanceof Map ? (Map<String, Object>) m.get("params") : new LinkedHashMap<String, Object>();
        track(ev, params);
        if (closed) return;
        try {
            events.execute(() -> dispatch(ev, sid, params));
        } catch (java.util.concurrent.RejectedExecutionException ignored) { /* closing */ }
    }

    @SuppressWarnings("unchecked")
    private void track(String ev, Map<String, Object> params) {
        if ("Target.attachedToTarget".equals(ev) && params.get("targetInfo") instanceof Map) {
            Map<String, Object> info = (Map<String, Object>) params.get("targetInfo");
            if (info.get("targetId") != null && params.get("sessionId") != null) {
                targets.put(String.valueOf(info.get("targetId")), String.valueOf(params.get("sessionId")));
            }
        } else if ("Target.detachedFromTarget".equals(ev)) {
            Object s = params.get("sessionId");
            if (s != null) targets.values().removeIf(v -> v.equals(String.valueOf(s)));
        }
    }

    private void dispatch(String ev, String sid, Map<String, Object> params) {
        if ("Target.attachedToTarget".equals(ev) && sid == null && params.get("sessionId") != null) {
            if (DEBUG) System.out.println("[gatf-cdp] attached " + params);
            follow(String.valueOf(params.get("sessionId")), params.get("targetInfo"));
        }
        String mine = sessionId;
        if (sid == null ? mine == null : sid.equals(mine)) {
            List<Consumer<Map<String, Object>>> ls = listeners.get(ev);
            if (ls != null) for (Consumer<Map<String, Object>> l : ls) {
                try { l.accept(params); } catch (RuntimeException | LinkageError | AssertionError | StackOverflowError ignored) { /* one listener never stops the others */ }
            }
        }
        List<BiConsumer<String, Map<String, Object>>> as = anyListeners.get(ev);
        if (as != null) for (BiConsumer<String, Map<String, Object>> l : as) {
            try { l.accept(sid, params); } catch (RuntimeException | LinkageError | AssertionError | StackOverflowError ignored) { }
        }
    }

    /**
     * A target the browser session auto-attached. Without a resume, a tab opened by the page (window.open) never
     * finished loading on Chrome 153 while GATF was attached to it (the click that opened it timed out), even with
     * {@code waitForDebuggerOnStart: false}; so every followed target is resumed. Only other tabs are kept: browser UI
     * and worker targets are detached again. GATF's own page (attached explicitly; flat mode reports that attach as an
     * event too) is left alone.
     */
    @SuppressWarnings("unchecked")
    private void follow(String session, Object info) {
        Map<String, Object> ti = info instanceof Map ? (Map<String, Object>) info : Collections.<String, Object>emptyMap();
        String tid = String.valueOf(ti.get("targetId"));
        if (tid.equals(attaching) || tid.equals(targetId) || session.equals(sessionId)) return;   // GATF's own page: never touched
        try { sendTo(session, "Runtime.runIfWaitingForDebugger", null, defaultTimeout()); } catch (CdpException ignored) { }
        if (!"page".equals(ti.get("type"))) {
            targets.values().removeIf(v -> v.equals(session));
            try { sendTo(null, "Target.detachFromTarget", params("sessionId", session), defaultTimeout()); } catch (CdpException ignored) { }
        }
    }

    private final class Reader implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String s = buf.toString();
                buf.setLength(0);
                handle(s);
            }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int status, String reason) {
            shutdown("the browser closed it: " + status + (reason == null || reason.isEmpty() ? "" : " " + reason));
            return null;
        }

        @Override
        public void onError(WebSocket w, Throwable error) {
            shutdown(String.valueOf(error));
        }
    }

    /** A params map from key/value pairs. */
    public static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    /** The URI without user info or query (never print a credential). */
    static String safe(URI u) {
        if (u == null) return "null";
        return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "") + (u.getRawPath() == null ? "" : u.getRawPath());
    }

    @Override
    public String toString() {
        return "CdpClient[" + safe(uri) + (sessionId != null ? ", session " + sessionId : "") + (closed ? ", closed" : "") + "]";
    }
}
