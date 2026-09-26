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

import java.net.http.HttpClient;
import java.util.List;
import java.util.Locale;

/**
 * Δ166: one open WebSocket or SSE connection, with its bounded {@link Inbox} and {@link Transcript}.
 */
public abstract class StreamConnection {

    public static final long DEFAULT_TIMEOUT_MS = 10_000L;

    protected final String kind;
    protected final String name;
    protected final Inbox inbox;
    protected final Transcript transcript;

    protected StreamConnection(String kind, String name, int maxMessages) {
        this.kind = kind;
        this.name = name;
        this.inbox = new Inbox(maxMessages);
        this.transcript = new Transcript(kind + " " + name);
    }

    public String kind() {
        return kind;
    }

    public String name() {
        return name;
    }

    public Inbox inbox() {
        return inbox;
    }

    public Transcript transcript() {
        return transcript;
    }

    /**
     * Wait at most {@code withinMs} for a message (of SSE event type {@code eventType}, when given) that the matcher
     * accepts. Earlier non-matching messages are consumed. Throws {@link StreamExpectationError} with the transcript
     * on a timeout or when the connection ends first.
     */
    public Inbox.Message expect(MessageMatcher matcher, String eventType, long withinMs) {
        String what = kind + " expect " + name + (eventType == null ? "" : " event " + eventType) + " " + matcher.describe();
        Inbox.Result r;
        try {
            r = inbox.await(m -> (eventType == null || eventType.equals(m.event)) && matcher.matches(m.data), withinMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StreamExpectationError(what + ": interrupted", transcript, e);
        }
        if (r.message != null) {
            transcript.info("matched " + matcher.mode().name().toLowerCase(Locale.ROOT) + (r.skipped > 0 ? " (" + r.skipped + " skipped)" : ""));
            return r.message;
        }
        String why = r.timedOut ? "no matching message within " + withinMs + "ms"
                : "connection " + inbox.state() + " before a matching message";
        transcript.info("expect failed: " + why);
        throw new StreamExpectationError(what + ": " + why + skippedNote(r.skipped) + droppedNote(), transcript);
    }

    /** Wait at most {@code withinMs} for the peer to close; {@code code} (when given) must match the close code. */
    public void expectClose(Integer code, long withinMs) {
        String what = kind + " expectclose " + name + (code == null ? "" : " " + code);
        boolean ended;
        try {
            ended = inbox.awaitEnd(withinMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StreamExpectationError(what + ": interrupted", transcript, e);
        }
        if (!ended) throw new StreamExpectationError(what + ": still open after " + withinMs + "ms", transcript);
        if (inbox.failure() != null) throw new StreamExpectationError(what + ": connection " + inbox.state(), transcript);
        if (code != null && !code.equals(inbox.closeCode())) {
            throw new StreamExpectationError(what + ": closed with code " + inbox.closeCode() + ", expected " + code, transcript);
        }
    }

    /** Send one text message (WebSocket only). */
    public abstract void send(String text, long timeoutMs);

    /** Close from our side; waits at most {@code timeoutMs} for the peer's close, then aborts. */
    public abstract void close(Integer code, String reason, long timeoutMs);

    /** Drop the connection at once (script end, replaced connection). Never throws. */
    public abstract void abort();

    private static final java.util.Set<String> RESTRICTED = new java.util.HashSet<String>(java.util.Arrays.asList(
            "accept-encoding", "connection", "content-length", "expect", "host", "upgrade", "sec-websocket-accept", "sec-websocket-extensions",
            "sec-websocket-key", "sec-websocket-protocol", "sec-websocket-version"));

    /**
     * Headers the JDK client sets itself on a handshake / request, and Accept-Encoding (compressed streams are not
     * decoded); they are skipped (and noted) rather than failing.
     */
    static boolean restricted(String name) {
        return name == null || RESTRICTED.contains(name.trim().toLowerCase(Locale.ROOT));
    }

    /** Why a header is skipped, for the transcript. */
    static String skipNote(String name) {
        return "header " + name + " skipped (" + ("accept-encoding".equalsIgnoreCase(name.trim()) ? "compressed streams are not decoded" : "set by the client") + ")";
    }

    /**
     * Check headers before use: a value with control characters (CR/LF …) fails the step with a message that never
     * holds the value. Returns the values to redact from any error text (every header value of 3+ chars).
     */
    static java.util.List<String> checkHeaders(String what, java.util.List<String[]> headers, Transcript t) {
        java.util.List<String> secrets = new java.util.ArrayList<String>();
        if (headers == null) return secrets;
        for (String[] h : headers) {
            String v = h[1] == null ? "" : h[1];
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                if ((c < 0x20 && c != '\t') || c == 0x7f) {
                    throw new StreamExpectationError(what + ": header " + h[0] + " has a control character (CR, LF, …) in its value", t);
                }
            }
            if (v.length() >= 3) secrets.add(v);
        }
        return secrets;
    }

    private static String skippedNote(int skipped) {
        return skipped > 0 ? " (" + skipped + " other messages skipped)" : "";
    }

    private String droppedNote() {
        long d = inbox.dropped();
        return d > 0 ? " (" + d + " oldest messages dropped: buffer full)" : "";
    }

    /** Open a connection of {@code kind} ("ws" or "sse"). */
    public static StreamConnection open(HttpClient client, String kind, String name, String url, List<String[]> headers,
            List<String> protocols, List<String> events, long timeoutMs, int maxMessages) {
        if ("ws".equals(kind)) return WsConnection.open(client, name, url, headers, protocols, timeoutMs, maxMessages);
        if ("sse".equals(kind)) return SseConnection.open(client, name, url, headers, events, timeoutMs, maxMessages);
        throw new IllegalArgumentException("unknown stream kind " + kind);
    }
}
