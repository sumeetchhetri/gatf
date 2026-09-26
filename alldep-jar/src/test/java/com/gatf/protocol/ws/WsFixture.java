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
package com.gatf.protocol.ws;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Δ166 test fixture: a tiny in-process RFC 6455 WebSocket server acting as a chat room (the JDK has no WebSocket
 * server). Text frames:
 * <ul>
 * <li>{@code {"type":"join","room":R}} → a {@code notice} message, then {@code {"type":"joined","room":R,"users":2}};</li>
 * <li>{@code flood N} → N messages {@code m0..m(N-1)};</li>
 * <li>{@code bye} → the server closes with 4001 "kicked";</li>
 * <li>{@code bigtoken N} → {@code {"token":"aaa…(N)","type":"hello"}};</li>
 * <li>{@code silent} → no reply;</li>
 * <li>{@code whoami} → {@code {"authorization":"<the handshake's Authorization header>"}};</li>
 * <li>anything else → {@code echo: <text>}.</li>
 * </ul>
 * Path {@code /reject} answers the handshake with HTTP 403. Offers subprotocol {@code chat.v1} when asked for it.
 */
final class WsFixture implements AutoCloseable {

    private final ServerSocket server;
    final AtomicInteger disconnects = new AtomicInteger();
    final AtomicInteger clientCloseCode = new AtomicInteger(-1);
    volatile Map<String, String> lastHeaders = new HashMap<String, String>();

    WsFixture() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::acceptLoop, "ws-fixture");
        t.setDaemon(true);
        t.start();
    }

    String url(String path) {
        return "ws://127.0.0.1:" + server.getLocalPort() + path;
    }

    String httpUrl(String path) {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Thread t = new Thread(() -> handle(s), "ws-fixture-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();
            String head = readHead(in);
            String[] lines = head.split("\r\n");
            String path = lines[0].split(" ")[1];
            Map<String, String> h = new HashMap<String, String>();
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c > 0) h.put(lines[i].substring(0, c).trim().toLowerCase(Locale.ROOT), lines[i].substring(c + 1).trim());
            }
            lastHeaders = h;
            if (path.startsWith("/reject")) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((h.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            StringBuilder r = new StringBuilder("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n")
                    .append("Sec-WebSocket-Accept: ").append(accept).append("\r\n");
            String proto = h.get("sec-websocket-protocol");
            if (proto != null && proto.contains("chat.v1")) r.append("Sec-WebSocket-Protocol: chat.v1\r\n");
            r.append("\r\n");
            out.write(r.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            ByteArrayOutputStream msg = new ByteArrayOutputStream();
            int msgOp = 0;
            while (true) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = in.read();
                boolean fin = (b0 & 0x80) != 0;
                int op = b0 & 0x0f;
                long len = b1 & 0x7f;
                if (len == 126) len = (in.read() << 8) | in.read();
                else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | in.read();
                }
                byte[] mask = (b1 & 0x80) != 0 ? in.readNBytes(4) : null;
                byte[] p = in.readNBytes((int) len);
                if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i % 4];
                if (op == 8) {
                    int code = p.length >= 2 ? ((p[0] & 0xff) << 8) | (p[1] & 0xff) : 1005;
                    clientCloseCode.set(code);
                    frame(out, 8, p);   // echo the close
                    break;
                } else if (op == 9) {
                    frame(out, 10, p);
                } else if (op == 1 || op == 2 || op == 0) {
                    if (op != 0) msgOp = op;
                    msg.write(p);
                    if (fin) {
                        if (msgOp == 1 && onText(out, new String(msg.toByteArray(), StandardCharsets.UTF_8), h)) break;
                        msg.reset();
                    }
                }
            }
        } catch (Exception e) {
            // connection dropped
        } finally {
            disconnects.incrementAndGet();
        }
    }

    /** Returns true when the server closed the connection. */
    private boolean onText(OutputStream out, String t, Map<String, String> h) throws IOException {
        if (t.contains("\"type\":\"join\"")) {
            String room = t.replaceAll(".*\"room\":\"([^\"]*)\".*", "$1");
            text(out, "{\"type\":\"notice\",\"text\":\"someone is typing\"}");
            text(out, "{\"type\":\"joined\",\"room\":\"" + room + "\",\"users\":2}");
        } else if (t.startsWith("flood ")) {
            int n = Integer.parseInt(t.substring(6).trim());
            for (int i = 0; i < n; i++) text(out, "m" + i);
        } else if (t.equals("bye")) {
            byte[] reason = "kicked".getBytes(StandardCharsets.UTF_8);
            byte[] p = new byte[2 + reason.length];
            p[0] = (byte) (4001 >> 8);
            p[1] = (byte) (4001 & 0xff);
            System.arraycopy(reason, 0, p, 2, reason.length);
            frame(out, 8, p);
            return true;
        } else if (t.startsWith("bigtoken ")) {
            text(out, "{\"token\":\"" + "a".repeat(Integer.parseInt(t.substring(9).trim())) + "\",\"type\":\"hello\"}");
        } else if (t.equals("silent")) {
            // no reply
        } else if (t.equals("whoami")) {
            text(out, "{\"authorization\":\"" + h.get("authorization") + "\"}");
        } else {
            text(out, "echo: " + t);
        }
        return false;
    }

    private static void text(OutputStream out, String s) throws IOException {
        frame(out, 1, s.getBytes(StandardCharsets.UTF_8));
    }

    private static synchronized void frame(OutputStream out, int op, byte[] p) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        f.write(0x80 | op);
        if (p.length < 126) f.write(p.length);
        else if (p.length < 65536) {
            f.write(126);
            f.write(p.length >> 8);
            f.write(p.length & 0xff);
        } else {
            f.write(127);
            for (int i = 7; i >= 0; i--) f.write((int) (((long) p.length >> (8 * i)) & 0xff));
        }
        f.write(p);
        out.write(f.toByteArray());
        out.flush();
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c, state = 0;
        while ((c = in.read()) >= 0) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) break;
        }
        return b.toString(StandardCharsets.US_ASCII);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
