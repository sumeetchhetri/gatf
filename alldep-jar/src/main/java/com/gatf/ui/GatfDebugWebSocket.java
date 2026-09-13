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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.glassfish.grizzly.http.HttpRequestPacket;
import org.glassfish.grizzly.websockets.DataFrame;
import org.glassfish.grizzly.websockets.ProtocolHandler;
import org.glassfish.grizzly.websockets.SimpleWebSocket;
import org.glassfish.grizzly.websockets.WebSocket;
import org.glassfish.grizzly.websockets.WebSocketApplication;
import org.glassfish.grizzly.websockets.WebSocketListener;

import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.selenium.gatfjdb.GatfSelDebugger;

/**
 * WebSocket push channel for the online seleasy debugger (delta-041).
 *
 * The client connects to <code>/gatfjdb</code> and sends the debug sessionId as its first (text) message;
 * this app then pushes <code>{s,r,p,n,v,t}</code> frames whenever the debugger's line/state changes. Since
 * delta-075 the pusher blocks on {@link GatfSelDebugger#awaitChange} (woken on every state mutation, 1 s
 * safety timeout) instead of fast-polling every 150 ms.
 *
 * This mirrors the SSE stream ({@code GatfReportsHandler} action=debugStream), which stays as an automatic
 * client fallback. Debug COMMANDS still travel over {@code PUT /reports?action=debug} — this channel is
 * push-only, so the existing command dispatch is untouched.
 */
public class GatfDebugWebSocket extends WebSocketApplication {

    /**
     * Servlet-free socket. Grizzly's default createSocket() returns DefaultWebSocket, which needs
     * grizzly-http-servlet + the servlet API (not on GATF's classpath): every /gatfjdb upgrade failed with
     * NoClassDefFoundError HttpServletResponseImpl and the SPA silently fell back to SSE. SimpleWebSocket
     * provides everything this push-only channel uses (send / isConnected / close).
     */
    @Override
    public WebSocket createSocket(ProtocolHandler handler, HttpRequestPacket requestPacket, WebSocketListener... listeners) {
        // Δ188: Grizzly finds a path-registered app through its mapper and never calls isApplicationRequest(), so the
        // Host/Origin/token check has to run here, where every upgrade passes (a refused upgrade answers 403).
        if (!isApplicationRequest(requestPacket)) {
            throw new org.glassfish.grizzly.websockets.HandshakeException(403, "Forbidden");
        }
        return new SimpleWebSocket(handler, listeners);
    }

    private final Map<WebSocket, Thread> pushers = new ConcurrentHashMap<WebSocket, Thread>();

    @Override
    public boolean isApplicationRequest(HttpRequestPacket request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.endsWith("/gatfjdb")) return false;
        // Δ188: the same Host/Origin and token rules as every ui/* endpoint (blocks cross-site WebSocket hijacking).
        // A refused upgrade is not handled here, so the client gets no socket and falls back to SSE, which is guarded too.
        UiSecurity.Decision d = UiSecurity.check(UiGuard.getPolicy(), "GET", request.getHeader("Host"),
                request.getHeader("Origin"), null, request.getHeader("Sec-Fetch-Site"));
        if (!d.allowed()) return false;
        return GatfConfigToolUtil.tokenOk(tokenFrom(request.getQueryString()));
    }

    static String tokenFrom(String query) {
        if (query == null) return null;
        for (String kv : query.split("&")) {
            if (kv.startsWith("token=")) {
                try {
                    return java.net.URLDecoder.decode(kv.substring(6), "UTF-8");
                } catch (Exception e) {
                    return null;
                }
            }
        }
        return null;
    }

    @Override
    public void onClose(WebSocket socket, DataFrame frame) {
        Thread t = pushers.remove(socket);
        if (t != null) {
            t.interrupt();
        }
        super.onClose(socket, frame);
    }

    @Override
    public void onMessage(final WebSocket socket, final String text) {
        // First message = the debug sessionId. Ignore later messages (one pusher per socket).
        final String sessionId = (text == null) ? "" : text.trim();
        Thread t = new Thread(new Runnable() {
            public void run() {
                pushLoop(socket, sessionId);
            }
        }, "gatfjdb-ws-" + sessionId);
        t.setDaemon(true);
        // delta-075: atomic claim (was containsKey-then-put → two quick messages could spawn two pushers)
        if (pushers.putIfAbsent(socket, t) != null) {
            return;
        }
        t.start();
    }

    private void pushLoop(WebSocket socket, String sessionId) {
        int lp = Integer.MIN_VALUE, ln = Integer.MIN_VALUE, lv = Integer.MIN_VALUE;
        boolean lr = true, lo = false, first = true;
        String lt = null;
        long ver = -1;
        try {
            // init (line=0) may race the connect — wait briefly for the session to appear
            GatfSelDebugger d = GatfReportsHandler.dbgSessions.get(sessionId);
            for (int i = 0; d == null && i < 40 && socket.isConnected(); i++) {
                Thread.sleep(50);
                d = GatfReportsHandler.dbgSessions.get(sessionId);
            }
            if (d == null) {
                if (socket.isConnected()) {
                    socket.send("{\"s\":false,\"m\":\"No debug session\"}");
                }
                return;
            }
            while (socket.isConnected() && !Thread.currentThread().isInterrupted()) {
                GatfSelDebugger s = GatfReportsHandler.dbgSessions.get(sessionId);
                if (s == null) {
                    if (socket.isConnected()) {
                        socket.send("{\"s\":true,\"r\":false}");
                    }
                    break;
                }
                boolean r = s.getRunning();
                int p = s.getPrevLine(), n = s.getNextLine(), v = s.getState();
                String t = s.getCurrFile();
                boolean o = s.isPausedOnce();   // Δ163o: the first real pause is usually on the same line as the init one
                boolean changed = first || p != lp || n != ln || v != lv || r != lr || o != lo
                        || (t == null ? lt != null : !t.equals(lt));
                if (changed) {
                    socket.send(frame(r, p, n, v, t, s.getTraceUrl(), o));
                    lp = p; ln = n; lv = v; lr = r; lt = t; lo = o; first = false;
                }
                if (!r) {
                    GatfReportsHandler.dbgSessions.remove(sessionId, s);
                    break;
                }
                ver = s.awaitChange(ver, 1000);
            }
        } catch (InterruptedException ie) {
            // socket closed / teardown — exit quietly
        } catch (Exception e) {
            // send failed / client gone — end the loop (the idle reaper owns session cleanup)
            java.util.logging.Logger.getLogger(GatfDebugWebSocket.class.getName())
                    .fine("gatfjdb ws pusher ended for " + sessionId + ": " + e);
        } finally {
            pushers.remove(socket);
        }
    }

    private static String frame(boolean r, int p, int n, int v, String t, String z, boolean o) {
        Map<String, Object> out = new HashMap<String, Object>();
        out.put("s", Boolean.TRUE);
        out.put("r", r);
        out.put("p", p);
        out.put("n", n);
        out.put("v", v);
        out.put("t", t);
        if (z != null) out.put("z", z);   // Δ163o: the session's kept trace.zip (after it ended)
        out.put("o", o);   // Δ163o: the debuggee has really paused at least once
        try {
            return WorkflowContextHandler.OM.writeValueAsString(out);
        } catch (Exception e) {
            return "{\"s\":true,\"r\":" + r + ",\"p\":" + p + ",\"n\":" + n + ",\"v\":" + v + "}";
        }
    }
}
