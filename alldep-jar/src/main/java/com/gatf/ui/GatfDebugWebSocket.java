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

import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.selenium.gatfjdb.GatfSelDebugger;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfWebSocket;
import com.gatf.ui.http.GatfWebSocketHandler;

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
public class GatfDebugWebSocket implements GatfWebSocketHandler {

    private final Map<GatfWebSocket, Thread> pushers = new ConcurrentHashMap<GatfWebSocket, Thread>();

    /**
     * Δ188: the same Host/Origin and token rules as every ui/* endpoint (blocks cross-site WebSocket hijacking), checked
     * on the handshake. A refused upgrade answers 403, so the client gets no socket and falls back to SSE, which is
     * guarded too. (Δ220: the server adapter calls this for every /gatfjdb handshake.)
     */
    @Override
    public boolean accept(GatfRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.endsWith("/gatfjdb")) return false;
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
    public void onClose(GatfWebSocket socket) {
        Thread t = pushers.remove(socket);
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public void onMessage(final GatfWebSocket socket, final String text) {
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

    private void pushLoop(GatfWebSocket socket, String sessionId) {
        int lp = Integer.MIN_VALUE, ln = Integer.MIN_VALUE, lv = Integer.MIN_VALUE;
        boolean lr = true, lo = false, lq = false, first = true;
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
                boolean q = s.isPaused();   // 6.0.0: stopped right now
                boolean changed = first || p != lp || n != ln || v != lv || r != lr || o != lo || q != lq
                        || (t == null ? lt != null : !t.equals(lt));
                if (changed) {
                    socket.send(frame(r, p, n, v, t, s.getTraceUrl(), o, q));
                    lp = p; ln = n; lv = v; lr = r; lt = t; lo = o; lq = q; first = false;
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

    private static String frame(boolean r, int p, int n, int v, String t, String z, boolean o, boolean q) {
        Map<String, Object> out = new HashMap<String, Object>();
        out.put("s", Boolean.TRUE);
        out.put("r", r);
        out.put("p", p);
        out.put("n", n);
        out.put("v", v);
        out.put("t", t);
        if (z != null) out.put("z", z);   // Δ163o: the session's kept trace.zip (after it ended)
        out.put("o", o);   // Δ163o: the debuggee has really paused at least once
        out.put("q", q);   // 6.0.0: stopped right now; while false the shown line is the last pause, and the script runs
        try {
            return WorkflowContextHandler.OM.writeValueAsString(out);
        } catch (Exception e) {
            return "{\"s\":true,\"r\":" + r + ",\"p\":" + p + ",\"n\":" + n + ",\"v\":" + v + "}";
        }
    }
}
