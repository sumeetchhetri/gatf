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

import org.junit.jupiter.api.Test;

/** Δ166: bounded inbox (every wait times out), bounded + masked transcript, secret masking. */
class InboxTranscriptTest {

    private static Inbox.Message m(String d) {
        return new Inbox.Message(null, d, null);
    }

    @Test
    void awaitConsumesUpToTheMatchAndTimesOut() throws Exception {
        Inbox in = new Inbox(10);
        in.add(m("a"));
        in.add(m("b"));
        in.add(m("c"));
        Inbox.Result r = in.await(x -> x.data.equals("b"), 1000);
        assertThat(r.message.data).isEqualTo("b");
        assertThat(r.skipped).isEqualTo(1);
        assertThat(in.pending()).isEqualTo(1);
        long t0 = System.nanoTime();
        r = in.await(x -> x.data.equals("zzz"), 150);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(r.timedOut).isTrue();
        assertThat(r.skipped).isEqualTo(1);
        assertThat(ms).isBetween(120L, 3000L);
        assertThat(in.await(x -> true, 0).timedOut).isTrue();   // within 0: only what is already there
    }

    @Test
    void aMessageArrivingDuringTheWaitIsSeen() throws Exception {
        Inbox in = new Inbox(10);
        new Thread(() -> {
            try { Thread.sleep(100); } catch (InterruptedException e) { }
            in.add(m("late"));
        }).start();
        assertThat(in.await(x -> x.data.equals("late"), 3000).message).isNotNull();
    }

    @Test
    void boundedQueueDropsOldest() throws Exception {
        Inbox in = new Inbox(3);
        for (int i = 0; i < 10; i++) in.add(m("m" + i));
        assertThat(in.pending()).isEqualTo(3);
        assertThat(in.dropped()).isEqualTo(7);
        assertThat(in.await(x -> true, 0).message.data).isEqualTo("m7");
        assertThatThrownBy(() -> new Inbox(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theInboxAlsoKeepsATotalCharacterBudget() throws Exception {
        // verifier M1: per-message caps alone allowed max x 4M chars per connection
        Inbox in = new Inbox(1000, 100);
        for (int i = 0; i < 10; i++) in.add(m("x".repeat(30) + i));
        assertThat(in.pendingChars()).isLessThanOrEqualTo(100);
        assertThat(in.pending()).isEqualTo(3);
        assertThat(in.dropped()).isEqualTo(7);
        in.add(m("y".repeat(500)));                     // larger than the budget: kept alone
        assertThat(in.pending()).isEqualTo(1);
        assertThat(in.await(x -> true, 0).message.data).hasSize(500);
        assertThat(in.pendingChars()).isZero();
        assertThatThrownBy(() -> new Inbox(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maskingIsLinearAndCoversMoreShapes() {
        String huge = "{\"accessToken\":\"" + "a".repeat(2_000_000) + "\",\"x\":1}";
        long t0 = System.nanoTime();
        assertThat(SecretMask.text(huge)).isEqualTo("{\"accessToken\":\"****\",\"x\":1}");
        assertThat((System.nanoTime() - t0) / 1_000_000).isLessThan(5000);
        assertThat(SecretMask.text("{\"password\": 12345, \"jwt\":\"e.y.j\", \"nested\":{\"token\":true}}"))
                .isEqualTo("{\"password\": ****, \"jwt\":\"****\", \"nested\":{\"token\":****}}");
        assertThat(SecretMask.text("{\"token\":\"cut-off-in-the-midd")).isEqualTo("{\"token\":\"****\"");   // truncated text
        assertThat(SecretMask.text("auth: Bearer abc.def.ghijk and Basic dXNlcjpwYXNz")).isEqualTo("auth: Bearer **** and Basic ****");
        assertThat(SecretMask.text("Basic plan")).isEqualTo("Basic plan");
        for (String h : new String[] {"X-Subscription-Key", "Ocp-Apim-Subscription-Key", "X-Access-Key", "X-Auth", "Proxy-Authorization", "X-Session-Id"}) {
            assertThat(SecretMask.isSecretName(h)).as(h).isTrue();
        }
        assertThat(SecretMask.header("X-Note", "Bearer abcdefghij")).isEqualTo("Bearer ****");
        assertThat(SecretMask.redact("invalid header value: \"s3cr3t-v\"", java.util.List.of("s3cr3t-v"))).doesNotContain("s3cr3t");
    }

    @Test
    void endStopsWaitingAtOnceAndFirstEndWins() throws Exception {
        Inbox in = new Inbox(3);
        in.add(m("x"));
        in.closed(4001, "kicked");
        in.failed(new RuntimeException("later"));
        Inbox.Result r = in.await(x -> false, 10_000);
        assertThat(r.ended).isTrue();
        assertThat(r.skipped).isEqualTo(1);
        assertThat(in.closeCode()).isEqualTo(4001);
        assertThat(in.failure()).isNull();
        assertThat(in.state()).isEqualTo("closed 4001 kicked");
        assertThat(in.awaitEnd(0)).isTrue();
        assertThat(new Inbox().awaitEnd(50)).isFalse();
    }

    @Test
    void transcriptIsBoundedTruncatedAndMasked() {
        Transcript t = new Transcript("ws chat", 3, 20);
        t.sent("one");
        t.received("{\"password\":\"hunter2\",\"x\":1}");
        t.info("three");
        t.received("four\nlines");
        assertThat(t.size()).isEqualTo(3);
        assertThat(t.dropped()).isEqualTo(1);
        String r = t.render();
        assertThat(r).startsWith("--- transcript ws chat ---\n(1 earlier entries dropped)\n");
        assertThat(r).doesNotContain("hunter2").doesNotContain("> one");
        assertThat(r).contains("< {\"password\":\"****\",\"… (5 more chars)").contains("* three").contains("< four\\nlines");
        assertThatThrownBy(() -> new Transcript("x", 0, 100)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void secretMasking() {
        assertThat(SecretMask.isSecretName("Authorization")).isTrue();
        assertThat(SecretMask.isSecretName("X-Api-Key")).isTrue();
        assertThat(SecretMask.isSecretName("access_token")).isTrue();
        assertThat(SecretMask.isSecretName("Cookie")).isTrue();
        assertThat(SecretMask.isSecretName("Accept")).isFalse();
        assertThat(SecretMask.isSecretName("room")).isFalse();
        assertThat(SecretMask.header("Authorization", "Bearer abc")).isEqualTo("****");
        assertThat(SecretMask.header("X-Room", "lobby")).isEqualTo("lobby");
        assertThat(SecretMask.url("wss://bob:pw@h.example/chat?room=1&access_token=abc&sig=zz#f"))
                .isEqualTo("wss://****@h.example/chat?room=1&access_token=****&sig=****#f");
        assertThat(SecretMask.url("http://h/x?q=1")).isEqualTo("http://h/x?q=1");
        assertThat(SecretMask.text("{\"apiKey\": \"k1\", \"refresh_token\":\"r\\\"x\", \"name\":\"n\"}"))
                .isEqualTo("{\"apiKey\": \"****\", \"refresh_token\":\"****\", \"name\":\"n\"}");
        assertThat(SecretMask.text("plain")).isEqualTo("plain");
    }
}
