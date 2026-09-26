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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Δ166: a WebSocket connection on the JDK {@link HttpClient} (no extra dependency). Text messages (reassembled from
 * fragments, bounded) go to the inbox and the transcript; binary messages are noted in the transcript only.
 */
public final class WsConnection extends StreamConnection {

    /** Longest text message kept whole; longer ones are truncated. */
    public static final int MAX_MESSAGE_CHARS = 4 << 20;

    private volatile WebSocket ws;

    private WsConnection(String name, int maxMessages) {
        super("ws", name, maxMessages);
    }

    /** {@code http(s)://} maps to {@code ws(s)://}; ws/wss are kept; anything else is rejected. */
    public static URI wsUri(String url) {
        String u = url == null ? "" : url.trim();
        String l = u.toLowerCase(java.util.Locale.ROOT);
        if (l.startsWith("http://")) u = "ws://" + u.substring(7);
        else if (l.startsWith("https://")) u = "wss://" + u.substring(8);
        else if (!l.startsWith("ws://") && !l.startsWith("wss://")) {
            throw new IllegalArgumentException("a WebSocket URL must start with ws://, wss://, http:// or https:// (" + SecretMask.url(u) + ")");
        }
        try {
            return URI.create(u);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid WebSocket URL " + SecretMask.url(u));
        }
    }

    static WsConnection open(HttpClient client, String name, String url, List<String[]> headers, List<String> protocols,
            long timeoutMs, int maxMessages) {
        WsConnection c = new WsConnection(name, maxMessages);
        URI uri;
        try {
            uri = wsUri(url);
        } catch (IllegalArgumentException e) {
            throw new StreamExpectationError("ws connect " + name + ": " + e.getMessage(), c.transcript);
        }
        List<String> secrets = checkHeaders("ws connect " + name, headers, c.transcript);
        c.secrets = secrets;
        WebSocket.Builder b = client.newWebSocketBuilder().connectTimeout(Duration.ofMillis(Math.max(1, timeoutMs)));
        StringBuilder hs = new StringBuilder();
        if (headers != null) {
            for (String[] h : headers) {
                if (restricted(h[0])) {
                    c.transcript.info(skipNote(h[0]));
                    continue;
                }
                try {
                    b.header(h[0], h[1]);
                    hs.append(hs.length() == 0 ? "" : ", ").append(h[0]).append(": ").append(SecretMask.header(h[0], h[1]));
                } catch (IllegalArgumentException e) {
                    c.transcript.info(skipNote(h[0]));
                }
            }
        }
        if (protocols != null && !protocols.isEmpty()) {
            b.subprotocols(protocols.get(0), protocols.subList(1, protocols.size()).toArray(new String[0]));
        }
        c.transcript.info("connect " + SecretMask.url(uri.toString())
                + (protocols == null || protocols.isEmpty() ? "" : " protocols " + protocols)
                + (hs.length() == 0 ? "" : " headers {" + hs + "}"));
        CompletableFuture<WebSocket> f = b.buildAsync(uri, c.new Listener());
        try {
            c.ws = f.get(Math.max(1, timeoutMs) + 1000L, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            c.transcript.info("connect timed out");
            throw new StreamExpectationError("ws connect " + name + ": no handshake within " + timeoutMs + "ms", c.transcript);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            throw new StreamExpectationError("ws connect " + name + ": interrupted", c.transcript, e);
        } catch (ExecutionException e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            c.transcript.info("connect failed: " + SecretMask.redact(String.valueOf(t), secrets));
            throw new StreamExpectationError("ws connect " + name + " failed: " + describe(t, secrets), c.transcript);
        }
        return c;
    }

    /** Header values used on this connection: redacted from any error text. */
    private List<String> secrets = java.util.Collections.emptyList();

    static String describe(Throwable t, List<String> secrets) {
        String m = t.getMessage();
        if (t instanceof java.net.http.WebSocketHandshakeException) {
            int sc = ((java.net.http.WebSocketHandshakeException) t).getResponse().statusCode();
            return "handshake rejected with HTTP " + sc;
        }
        return t.getClass().getSimpleName() + (m == null ? "" : ": " + SecretMask.redact(SecretMask.url(m), secrets));
    }

    /** The subprotocol the server chose ("" for none). */
    public String subprotocol() {
        WebSocket w = ws;
        return w == null ? "" : w.getSubprotocol();
    }

    @Override
    public void send(String text, long timeoutMs) {
        WebSocket w = ws;
        if (w == null || w.isOutputClosed() || inbox.isEnded()) {
            throw new StreamExpectationError("ws send " + name + ": connection " + inbox.state(), transcript);
        }
        try {
            w.sendText(text, true).get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
            transcript.sent(text);
        } catch (TimeoutException e) {
            transcript.info("send timed out");
            throw new StreamExpectationError("ws send " + name + ": not sent within " + timeoutMs + "ms", transcript);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StreamExpectationError("ws send " + name + ": interrupted", transcript, e);
        } catch (ExecutionException e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            transcript.info("send failed: " + SecretMask.redact(String.valueOf(t), secrets));
            throw new StreamExpectationError("ws send " + name + " failed: " + describe(t, secrets), transcript);
        }
    }

    @Override
    public void close(Integer code, String reason, long timeoutMs) {
        WebSocket w = ws;
        if (w == null) return;
        int c = code == null ? WebSocket.NORMAL_CLOSURE : code;
        String r = truncateUtf8(reason == null ? "" : reason, 123);
        try {
            if (!w.isOutputClosed()) {
                w.sendClose(c, r).get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
                transcript.info("close sent " + c + (r.isEmpty() ? "" : " " + r));
            }
            if (!inbox.awaitEnd(timeoutMs)) {
                transcript.info("no close reply within " + timeoutMs + "ms, aborted");
                w.abort();
                inbox.closed(null, "aborted");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            w.abort();
        } catch (TimeoutException | ExecutionException e) {
            transcript.info("close failed: " + SecretMask.redact(String.valueOf(e), secrets));
            w.abort();
            inbox.closed(null, "aborted");
        }
    }

    @Override
    public void abort() {
        WebSocket w = ws;
        try {
            if (w != null && !inbox.isEnded()) {
                w.abort();
                transcript.info("aborted");
            }
        } catch (Exception e) {
            // never throws
        }
        inbox.closed(null, "aborted");
    }

    static String truncateUtf8(String s, int maxBytes) {
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return s;
        StringBuilder b = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int n = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > maxBytes) break;
            b.appendCodePoint(cp);
            bytes += n;
            i += Character.charCount(cp);
        }
        return b.toString();
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder partial = new StringBuilder();
        private boolean truncated;
        private long binaryBytes;

        @Override
        public void onOpen(WebSocket webSocket) {
            String p = webSocket.getSubprotocol();
            transcript.info("open" + (p == null || p.isEmpty() ? "" : " subprotocol " + p));
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            int room = MAX_MESSAGE_CHARS - partial.length();
            if (data.length() <= room) partial.append(data);
            else {
                if (room > 0) partial.append(data, 0, room);
                truncated = true;
            }
            if (last) {
                String msg = partial.toString();
                partial.setLength(0);
                if (truncated) transcript.info("message truncated to " + MAX_MESSAGE_CHARS + " chars");
                truncated = false;
                transcript.received(msg);
                inbox.add(new Inbox.Message(null, msg, null));
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            binaryBytes += data.remaining();
            if (last) {
                transcript.received("[binary " + binaryBytes + " bytes]");
                binaryBytes = 0;
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            webSocket.request(1);   // the JDK answers with a pong
            return null;
        }

        @Override
        public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            transcript.info("closed by peer " + statusCode + (reason == null || reason.isEmpty() ? "" : " " + reason));
            inbox.closed(statusCode, reason);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            transcript.info("error " + SecretMask.redact(String.valueOf(error), secrets));
            inbox.failed(error);
        }
    }
}
