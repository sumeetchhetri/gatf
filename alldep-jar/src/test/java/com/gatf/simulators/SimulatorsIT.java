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
package com.gatf.simulators;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * Δ187: the two built-in simulators ({@code mailSimulator}, {@code htttpServerSimulator}) that back
 * the seleasy {@code mail} / {@code http} steps. Regression for the Δ187 fixes in
 * {@link EmbHttpServer}: the captured body was always empty, a from/to-only check never matched,
 * and a request arriving while a check waited was blocked until the wait timed out.
 */
class SimulatorsIT {

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    static HttpResponse<String> post(int port, String from, String to, String body) throws Exception {
        try (HttpClient c = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            return c.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                    .header("from", from).header("to", to).timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    static EmbHttpServer http(int port) throws Exception {
        EmbHttpServer s = new EmbHttpServer();
        s.start(new Object[] {port, "{\"Content-Type\":\"application/json\",\"X-Sim\":\"1\"}", "{\"ok\":true}"});
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {   // the server starts on its own thread
            try (java.net.Socket probe = new java.net.Socket("127.0.0.1", port)) {
                return s;
            } catch (IOException notYet) {
                Thread.sleep(50);
            }
        }
        throw new AssertionError("http simulator did not start on " + port);
    }

    @Test
    void httpSimulatorAnswersWithTheConfiguredResponseAndRecordsTheRequest() throws Exception {
        int port = freePort();
        EmbHttpServer s = http(port);
        try {
            HttpResponse<String> r = post(port, "shop", "+15550100", "Your code is 4711");
            assertThat(r.statusCode()).isEqualTo(200);
            assertThat(r.body()).isEqualTo("{\"ok\":true}");
            assertThat(r.headers().firstValue("X-Sim")).contains("1");
            assertThat(s.isEventReceived(new Object[] {"shop", "+15550100", "Your code is (.*)", 2000})).isTrue();
        } finally {
            s.stop();
        }
    }

    @Test
    void httpSimulatorChecksSenderRecipientAndBody() throws Exception {
        int port = freePort();
        EmbHttpServer s = http(port);
        try {
            post(port, "shop", "a", "hello");
            assertThat(s.isEventReceived(new Object[] {"other", "a", "", 1000})).as("wrong sender").isFalse();
            post(port, "shop", "a", "hello");
            assertThat(s.isEventReceived(new Object[] {"shop", "a", "bye.*", 1000})).as("body mismatch").isFalse();
            post(port, "shop", "a", "hello");
            assertThat(s.isEventReceived(new Object[] {"SHOP", "A", "", 1000})).as("from/to only, case-insensitive").isTrue();
            post(port, "shop", "a", "a[b");
            assertThat(s.isEventReceived(new Object[] {"shop", "a", "a[b", 1000})).as("an invalid regex compares literally").isTrue();
            assertThat(s.isEventReceived(new Object[] {"shop", "a", "", 200})).as("nothing pending").isFalse();
        } finally {
            s.stop();
        }
    }

    @Test
    void aRequestArrivingDuringTheWaitIsSeenBeforeTheTimeout() throws Exception {
        int port = freePort();
        EmbHttpServer s = http(port);
        try {
            CompletableFuture<Void> later = CompletableFuture.runAsync(() -> {
                try {
                    Thread.sleep(300);
                    post(port, "x", "y", "late");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            long t0 = System.nanoTime();
            assertThat(s.isEventReceived(new Object[] {"x", "y", "late", 8000})).isTrue();
            assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(6));
            later.get();
        } finally {
            s.stop();
        }
    }

    /** A bare SMTP client, independent of jakarta.mail (Δ194 removed the jakarta.activation clash that used to break its sender). */
    static void smtpSend(int port, String from, String to, String subject, String body) throws IOException {
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = sock.getOutputStream();
            expect(in, "220");
            for (String[] step : new String[][] {{"HELO test", "250"}, {"MAIL FROM:<" + from + ">", "250"},
                    {"RCPT TO:<" + to + ">", "250"}, {"DATA", "354"}}) {
                out.write((step[0] + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                expect(in, step[1]);
            }
            String msg = "From: " + from + "\r\nTo: " + to + "\r\nSubject: " + subject + "\r\n\r\n" + body + "\r\n.\r\n";
            out.write(msg.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            expect(in, "250");
            out.write("QUIT\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }

    static void expect(BufferedReader in, String code) throws IOException {
        String line;
        do {
            line = in.readLine();
            assertThat(line).as("SMTP reply").isNotNull();
        } while (line.length() > 3 && line.charAt(3) == '-');   // multi-line replies
        assertThat(line).startsWith(code);
    }

    @Test
    void mailSimulatorMatchesSenderRecipientSubjectAndBody() throws Exception {
        int smtp = freePort();
        int imap = freePort();
        EmailGateway g = new EmailGateway();
        g.start(new Object[] {"tester", "pw", false, smtp, imap});
        try {
            smtpSend(smtp, "noreply@shop.example.com", "new@example.com", "Welcome", "Confirm your address abc");
            assertThat(g.isEventReceived(new Object[] {"noreply@shop.example.com", "new@example.com", "Welcome",
                    "Confirm your address (.*)", 5000})).isTrue();
            smtpSend(smtp, "noreply@shop.example.com", "new@example.com", "Bill", "Pay now");
            assertThat(g.isEventReceived(new Object[] {"noreply@shop.example.com", "new@example.com", "Welcome",
                    "", 2000})).as("subject mismatch").isFalse();
            assertThat(g.isEventReceived(new Object[] {"someone@else", "new@example.com", "", "", 500})).isFalse();
        } finally {
            g.stop();
        }
    }
}
