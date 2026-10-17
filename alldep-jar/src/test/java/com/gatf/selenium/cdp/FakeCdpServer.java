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

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ214: an in-process fake of Chrome's DevTools websocket (RFC 6455 text frames, no extensions) for CdpClientTest and
 * the CdpTransport port tests. It answers the Target.* calls a client makes on attach, any method scripted with
 * {@link #on}, -32601 for the rest, and serves {@code GET /json/version}. Every received message is recorded.
 */
public final class FakeCdpServer implements AutoCloseable {

    private static final ObjectMapper OM = new ObjectMapper();
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** A scripted answer: (params, sessionId) → a result map, an {@link Error}, or {@link #NO_ANSWER}. */
    public interface Responder extends BiFunction<Map<String, Object>, String, Object> {}

    /** An error answer. */
    public static final class Error {
        final int code;
        final String message;
        public Error(int code, String message) { this.code = code; this.message = message; }
    }

    /** Never answer (timeout tests). */
    public static final Object NO_ANSWER = new Object();

    private final ServerSocket server;
    private final Map<String, Responder> responders = new ConcurrentHashMap<>();
    public final List<Map<String, Object>> received = new CopyOnWriteArrayList<>();
    public final List<Map<String, String>> handshakes = new CopyOnWriteArrayList<>();
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private volatile OutputStream out;
    private final Object writeLock = new Object();

    public FakeCdpServer() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        on("Target.attachToTarget", (p, s) -> "T1".equals(p.get("targetId")) || "T2".equals(p.get("targetId"))
                ? map("sessionId", "S-" + p.get("targetId")) : new Error(-32602, "No target with given id found"));
        on("Target.setAutoAttach", (p, s) -> map());
        on("Target.getTargets", (p, s) -> map("targetInfos", List.of(map("targetId", "W1", "type", "service_worker"),
                map("targetId", "T1", "type", "page", "url", "about:blank"))));
        Thread t = new Thread(this::acceptLoop, "fake-cdp-accept");
        t.setDaemon(true);
        t.start();
    }

    /** ws://127.0.0.1:port/devtools/browser/fake */
    public URI uri() {
        return URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/devtools/browser/fake");
    }

    public int port() { return server.getLocalPort(); }

    public FakeCdpServer on(String method, Responder r) {
        responders.put(method, r);
        return this;
    }

    /** The received messages with this method. */
    public List<Map<String, Object>> calls(String method) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (Map<String, Object> m : received) if (method.equals(m.get("method"))) l.add(m);
        return l;
    }

    /** Send an event (sessionId null: browser level). */
    public void emit(String method, Map<String, Object> params, String sessionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("method", method);
        m.put("params", params);
        if (sessionId != null) m.put("sessionId", sessionId);
        sendJson(m);
    }

    /** Send raw text as one frame. */
    public void sendText(String text) {
        OutputStream o = out;
        if (o == null) throw new IllegalStateException("no client");
        try {
            synchronized (writeLock) { writeFrame(o, 1, text.getBytes(StandardCharsets.UTF_8)); }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Close every client socket without a close frame. */
    public void drop() {
        for (Socket s : sockets) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    @Override
    public void close() throws IOException {
        drop();
        server.close();
    }

    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    // --- server ---

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                sockets.add(s);
                Thread t = new Thread(() -> serve(s), "fake-cdp-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            OutputStream o = s.getOutputStream();
            Map<String, String> h = readHeaders(in);
            String first = h.get(":request");
            if (first != null && first.startsWith("GET /json/version")) {
                byte[] body = ("{\"Browser\":\"Chrome/999.0.0.0\",\"webSocketDebuggerUrl\":\"" + uri() + "\"}").getBytes(StandardCharsets.UTF_8);
                o.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                o.write(body);
                o.flush();
                s.close();
                return;
            }
            handshakes.add(Collections.unmodifiableMap(h));
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((h.get("sec-websocket-key") + GUID).getBytes(StandardCharsets.US_ASCII)));
            o.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            o.flush();
            out = o;
            DataInputStream d = new DataInputStream(in);
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            while (true) {
                int b0 = d.readUnsignedByte(), b1 = d.readUnsignedByte();
                boolean fin = (b0 & 0x80) != 0;
                int op = b0 & 0x0f;
                long len = b1 & 0x7f;
                if (len == 126) len = d.readUnsignedShort();
                else if (len == 127) len = d.readLong();
                byte[] mask = new byte[4];
                if ((b1 & 0x80) != 0) d.readFully(mask);
                byte[] p = new byte[(int) len];
                d.readFully(p);
                for (int i = 0; i < p.length; i++) p[i] ^= mask[i % 4];
                if (op == 8) {   // close: answer and end
                    synchronized (writeLock) { writeFrame(o, 8, new byte[] { 3, (byte) 0xe8 }); }
                    s.close();
                    return;
                }
                if (op == 9) {
                    synchronized (writeLock) { writeFrame(o, 10, p); }
                    continue;
                }
                if (op == 1 || op == 0) {
                    msg.write(p);
                    if (fin) {
                        handle(msg.toString(StandardCharsets.UTF_8));
                        msg.reset();
                    }
                }
            }
        } catch (Exception e) {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private void handle(String text) throws IOException {
        Map<String, Object> m = OM.readValue(text, new TypeReference<Map<String, Object>>() {});
        received.add(m);
        String method = String.valueOf(m.get("method"));
        @SuppressWarnings("unchecked")
        Map<String, Object> params = m.get("params") instanceof Map ? (Map<String, Object>) m.get("params") : map();
        String sid = m.get("sessionId") == null ? null : String.valueOf(m.get("sessionId"));
        Responder r = responders.get(method);
        Object a = r == null ? new Error(-32601, "'" + method + "' wasn't found") : r.apply(params, sid);
        if (a == NO_ANSWER) return;
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("id", m.get("id"));
        if (a instanceof Error) reply.put("error", map("code", ((Error) a).code, "message", ((Error) a).message));
        else reply.put("result", a == null ? map() : a);
        if (sid != null) reply.put("sessionId", sid);
        sendJson(reply);
    }

    private void sendJson(Map<String, Object> m) {
        try {
            sendText(OM.writeValueAsString(m));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeFrame(OutputStream raw, int op, byte[] p) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(p.length + 10);   // one write per frame
        o.write(0x80 | op);
        if (p.length < 126) {
            o.write(p.length);
        } else if (p.length < 65536) {
            o.write(126);
            o.write(p.length >>> 8);
            o.write(p.length & 0xff);
        } else {
            o.write(127);
            long l = p.length;
            for (int i = 7; i >= 0; i--) o.write((int) (l >>> (8 * i)) & 0xff);
        }
        o.write(p);
        o.writeTo(raw);
        raw.flush();
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) != -1) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) break;
        }
        Map<String, String> h = new LinkedHashMap<>();
        String[] lines = b.toString(StandardCharsets.US_ASCII).split("\r\n");
        h.put(":request", lines.length > 0 ? lines[0] : "");
        for (int i = 1; i < lines.length; i++) {
            int k = lines[i].indexOf(':');
            if (k > 0) h.put(lines[i].substring(0, k).trim().toLowerCase(java.util.Locale.ROOT), lines[i].substring(k + 1).trim());
        }
        return h;
    }
}
