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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Δ166 R2: the seleasy step run time ({@link StreamSteps}) against in-process WebSocket and SSE fixtures, on the
 * JDK HttpClient. Accept: a chat-style WS fixture and an SSE fixture each pass a send→expect flow, and a timeout
 * fails with the transcript shown.
 */
class StreamFixturesTest {

    static WsFixture ws;
    static SseFixture sse;
    final Object owner = new Object();

    @BeforeAll
    static void start() throws Exception {
        ws = new WsFixture();
        sse = new SseFixture();
        HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        StreamSteps.useClient(() -> c);
    }

    @AfterAll
    static void stop() throws Exception {
        StreamSteps.useClient(null);
        ws.close();
        sse.close();
    }

    @AfterEach
    void cleanup() {
        StreamSteps.closeAll(owner);
    }

    private String run(String kind, String verb, String... kv) {
        return StreamSteps.run(owner, kind, verb, kv);
    }

    @Test
    void wsChatSendExpectFlow() {
        run("ws", "connect", "name", "chat", "url", ws.url("/chat"));
        run("ws", "send", "name", "chat", "text", "{\"type\":\"join\",\"room\":\"lobby\"}");
        String got = run("ws", "expect", "name", "chat", "mode", "json", "pattern", "{\"type\":\"joined\",\"room\":\"lobby\"}", "within", "5000");
        assertThat(got).contains("\"users\":2");
        run("ws", "send", "name", "chat", "text", "hello");
        run("ws", "expect", "name", "chat", "mode", "regex", "pattern", "^echo: hel+o$", "within", "5000");
        String closed = run("ws", "close", "name", "chat", "code", "1000", "reason", "done");
        assertThat(closed).contains("closed 1000");
        assertThat(ws.clientCloseCode.get()).isEqualTo(1000);
        assertThat(StreamSteps.open(owner)).isEmpty();
    }

    @Test
    void wsTimeoutFailsWithTheTranscript() {
        run("ws", "connect", "name", "chat", "url", ws.url("/chat"));
        run("ws", "send", "name", "chat", "text", "silent");
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> run("ws", "expect", "name", "chat", "mode", "text", "pattern", "never", "within", "300"))
                .isInstanceOf(StreamExpectationError.class)
                .hasMessageContaining("ws expect chat text never: no matching message within 300ms")
                .hasMessageContaining("--- transcript ws chat ---")
                .hasMessageContaining("> silent")
                .hasMessageContaining("* expect failed");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(5000);
    }

    @Test
    void wsServerCloseCodes() {
        run("ws", "connect", "name", "a", "url", ws.url("/chat"));
        run("ws", "send", "name", "a", "text", "bye");
        run("ws", "expectclose", "name", "a", "code", "4001", "within", "5000");
        assertThat(StreamSteps.open(owner)).isEmpty();   // ended: forgotten

        run("ws", "connect", "name", "b", "url", ws.url("/chat"));
        run("ws", "send", "name", "b", "text", "bye");
        assertThatThrownBy(() -> run("ws", "expectclose", "name", "b", "code", "4002", "within", "5000"))
                .hasMessageContaining("closed with code 4001, expected 4002")
                .hasMessageContaining("closed by peer 4001 kicked");

        run("ws", "connect", "name", "c", "url", ws.url("/chat"));
        assertThatThrownBy(() -> run("ws", "expectclose", "name", "c", "within", "200")).hasMessageContaining("still open after 200ms");
    }

    @Test
    void anExpectAfterThePeerClosedFailsAtOnce() {
        run("ws", "connect", "name", "chat", "url", ws.url("/chat"));
        run("ws", "send", "name", "chat", "text", "bye");
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> run("ws", "expect", "name", "chat", "pattern", "x", "within", "20000"))
                .hasMessageContaining("connection closed 4001 kicked before a matching message");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(10_000);
        assertThatThrownBy(() -> run("ws", "send", "name", "chat", "text", "more")).hasMessageContaining("connection closed 4001");
    }

    @Test
    void wsSubprotocolHeadersAndMasking() {
        run("ws", "connect", "name", "chat", "url", ws.httpUrl("/chat?access_token=t0k3n"), "protocol", "chat.v1",
                "header", "Authorization: Bearer s3cret", "header", "X-Room: lobby", "header", "Upgrade: nope");
        assertThat(ws.lastHeaders.get("authorization")).isEqualTo("Bearer s3cret");
        assertThat(ws.lastHeaders.get("x-room")).isEqualTo("lobby");
        run("ws", "send", "name", "chat", "text", "whoami");
        run("ws", "expect", "name", "chat", "mode", "json", "pattern", "{\"authorization\":\"Bearer s3cret\"}");   // matching sees the real value
        String t = StreamSteps.transcript(owner, "ws", "chat");
        assertThat(t).contains("subprotocol chat.v1").contains("Authorization: ****").contains("X-Room: lobby")
                .contains("header Upgrade skipped").contains("ws://127.0.0.1:").contains("access_token=****");
        assertThat(t).doesNotContain("s3cret").doesNotContain("t0k3n");
    }

    @Test
    void aLongSecretFieldIsMaskedWithoutBreakingTheConnection() {
        // verifier B1: the masking regex overflowed the stack on a ~2K+ char secret value and failed the connection
        run("ws", "connect", "name", "big", "url", ws.url("/chat"));
        run("ws", "send", "name", "big", "text", "bigtoken 200000");
        run("ws", "expect", "name", "big", "mode", "json", "pattern", "{\"type\":\"hello\"}", "within", "10000");
        String t = StreamSteps.transcript(owner, "ws", "big");
        assertThat(t).contains("< {\"token\":\"****\",\"type\":\"hello\"}").doesNotContain("aaaa");
        run("ws", "send", "name", "big", "text", "{\"password\":\"" + "p".repeat(100000) + "\"}");   // sent side too
        assertThat(StreamSteps.transcript(owner, "ws", "big")).contains("> {\"password\":\"****\"}");
    }

    @Test
    void aHeaderValueWithControlCharactersFailsWithoutShowingIt() {
        // verifier M2: the JDK's "invalid header value" message carried the secret into the transcript and error
        Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> run("ws", "connect", "name", "x", "url", ws.url("/chat"),
                "header", "Authorization: Bearer TOPSECRET\r\nX-Evil: 1"));
        assertThat(e).isInstanceOf(StreamExpectationError.class).hasMessageContaining("header Authorization has a control character");
        assertThat(e.getMessage()).doesNotContain("TOPSECRET");
        e = org.assertj.core.api.Assertions.catchThrowable(() -> run("sse", "subscribe", "name", "x", "url", sse.url("/events"),
                "header", "X-Token: TOP\rSECRET"));
        assertThat(e.getMessage()).contains("control character").doesNotContain("TOPSECRET");
        assertThat(ws.lastHeaders.get("x-evil")).isNull();
    }

    @Test
    void acceptEncodingIsNotSentOnAStream() {
        // verifier M3: gzip-compressed event streams are not decoded, so never ask for them
        run("sse", "subscribe", "name", "e", "url", sse.url("/enc"), "header", "Accept-Encoding: gzip");
        run("sse", "expect", "name", "e", "pattern", "accept-encoding=null");
        assertThat(StreamSteps.transcript(owner, "sse", "e")).contains("header Accept-Encoding skipped (compressed streams are not decoded)");
    }

    @Test
    void wsBufferIsBounded() throws Exception {
        run("ws", "connect", "name", "f", "url", ws.url("/chat"), "max", "10");
        run("ws", "send", "name", "f", "text", "flood 50");
        long deadline = System.currentTimeMillis() + 5000;   // let all 50 arrive unconsumed
        while (!StreamSteps.transcript(owner, "ws", "f").contains("< m49") && System.currentTimeMillis() < deadline) Thread.sleep(10);
        assertThatThrownBy(() -> run("ws", "expect", "name", "f", "mode", "regex", "pattern", "^m0$", "within", "100"))
                .hasMessageContaining("10 other messages skipped")
                .hasMessageContaining("40 oldest messages dropped: buffer full");
    }

    @Test
    void wsHandshakeAndNameErrors() {
        assertThatThrownBy(() -> run("ws", "connect", "name", "r", "url", ws.url("/reject"), "timeout", "3000"))
                .hasMessageContaining("handshake rejected with HTTP 403");
        assertThatThrownBy(() -> run("ws", "send", "name", "nobody", "text", "x")).hasMessageContaining("no open ws connection named 'nobody'");
        assertThatThrownBy(() -> run("ws", "connect", "name", "x", "url", "ftp://h")).hasMessageContaining("URL must start with");
    }

    @Test
    void reconnectingANameReplacesItAndCloseAllDropsEverything() throws Exception {
        int before = ws.disconnects.get();
        run("ws", "connect", "name", "chat", "url", ws.url("/chat"));
        run("ws", "connect", "name", "chat", "url", ws.url("/chat"));
        run("sse", "subscribe", "name", "chat", "url", sse.url("/events"));   // another kind: another connection
        assertThat(StreamSteps.open(owner)).containsExactlyInAnyOrder("ws chat", "sse chat");
        StreamSteps.closeAll(owner);
        assertThat(StreamSteps.open(owner)).isEmpty();
        long deadline = System.currentTimeMillis() + 5000;
        while (ws.disconnects.get() < before + 2 && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertThat(ws.disconnects.get()).isGreaterThanOrEqualTo(before + 2);
        StreamSteps.closeAll(new Object());   // unknown owner: no-op
    }

    @Test
    void connectionsPerScriptAreCapped() {
        for (int i = 0; i < StreamSteps.MAX_CONNECTIONS; i++) run("sse", "subscribe", "name", "s" + i, "url", sse.url("/events?end=1"));
        assertThatThrownBy(() -> run("sse", "subscribe", "name", "one-too-many", "url", sse.url("/events?end=1")))
                .hasMessageContaining("more than " + StreamSteps.MAX_CONNECTIONS + " open connections");
    }

    @Test
    void sseSubscribeFilterAndExpect() throws Exception {
        run("sse", "subscribe", "name", "feed", "url", sse.url("/events"), "events", "price", "events", "status");
        assertThat(run("sse", "expect", "name", "feed", "mode", "text", "pattern", "ready")).contains("[status] ready");
        run("sse", "expect", "name", "feed", "event", "price", "mode", "json", "pattern", "{\"symbol\":\"ACME\",\"price\":12.5}", "within", "5000");
        long deadline = System.currentTimeMillis() + 5000;   // the unsubscribed event follows the price event
        while (!StreamSteps.transcript(owner, "sse", "feed").contains("skipped [message]") && System.currentTimeMillis() < deadline) Thread.sleep(10);
        String t = StreamSteps.transcript(owner, "sse", "feed");
        assertThat(t).contains("skipped [message] (not subscribed)").contains("< [price] {\"symbol\":\"ACME\",\\n\"price\":12.5}");
        run("sse", "close", "name", "feed");
        assertThat(StreamSteps.open(owner)).isEmpty();
    }

    @Test
    void sseTimeoutFailsWithTheTranscript() {
        run("sse", "subscribe", "name", "feed", "url", sse.url("/events"));
        assertThatThrownBy(() -> run("sse", "expect", "name", "feed", "event", "price", "mode", "text", "pattern", "NOPE", "within", "400"))
                .isInstanceOf(StreamExpectationError.class)
                .hasMessageContaining("sse expect feed event price text NOPE: no matching message within 400ms")
                .hasMessageContaining("< [status] ready")
                .hasMessageContaining("< [message] plain message");
    }

    @Test
    void sseEndOfStreamAndBadResponses() {
        run("sse", "subscribe", "name", "short", "url", sse.url("/events?end=1"));
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> run("sse", "expect", "name", "short", "pattern", "never", "within", "20000"))
                .hasMessageContaining("connection closed end of stream before a matching message");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(10_000);
        assertThatThrownBy(() -> run("sse", "subscribe", "name", "p", "url", sse.url("/plain")))
                .hasMessageContaining("expected HTTP 200 text/event-stream, got HTTP 200 text/plain")
                .hasMessageContaining("not an event stream");
        assertThatThrownBy(() -> run("sse", "subscribe", "name", "n", "url", sse.url("/missing")))
                .hasMessageContaining("got HTTP 404");
    }

    @Test
    void sseHeadersReachTheServerAndAreMasked() {
        run("sse", "subscribe", "name", "w", "url", sse.url("/whoami"), "header", "Authorization: Bearer s3cret");
        run("sse", "expect", "name", "w", "event", "who", "mode", "json", "pattern", "{\"authorization\":\"Bearer s3cret\"}");
        assertThat(StreamSteps.transcript(owner, "sse", "w")).doesNotContain("s3cret");
    }

    @Test
    void connectTimeoutIsBounded() throws Exception {
        // a server that accepts the TCP connection but never answers the handshake
        try (java.net.ServerSocket mute = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            ArrayList<java.net.Socket> held = new ArrayList<java.net.Socket>();
            Thread t = new Thread(() -> {
                try { while (true) held.add(mute.accept()); } catch (Exception e) { }
            });
            t.setDaemon(true);
            t.start();
            long t0 = System.nanoTime();
            assertThatThrownBy(() -> run("ws", "connect", "name", "m", "url", "ws://127.0.0.1:" + mute.getLocalPort() + "/", "timeout", "500"))
                    .isInstanceOf(StreamExpectationError.class);
            assertThatThrownBy(() -> run("sse", "subscribe", "name", "m", "url", "http://127.0.0.1:" + mute.getLocalPort() + "/", "timeout", "500"))
                    .hasMessageContaining("no response within 500ms");
            assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(8000);
            for (java.net.Socket s : Collections.synchronizedList(held)) s.close();
        }
    }
}
