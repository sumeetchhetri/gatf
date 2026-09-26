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

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.NetworkListener;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.schedule.RunLauncher;
import com.gatf.schedule.ScheduleService;
import com.gatf.schedule.WebhookVerifier;

/**
 * Δ197 (R2/R0): the real Grizzly handlers for {@code /schedules} and {@code /trigger} on an ephemeral port, with a fake
 * run launcher (no browser, no executor). Signed webhook → 202 and a history entry; unsigned, wrong, stale or replayed →
 * 401; an overlapping fire → 409 SKIPPED; the console routes keep the login while the trigger relies on its signature.
 */
class GatfScheduleTriggerIT {

    static final String SECRET = "it-webhook-secret-7f3a9c1e5b";
    @TempDir static Path ROOT;
    static HttpServer server;
    static String base;
    static ScheduleService svc;
    static final List<String> ran = new CopyOnWriteArrayList<>();
    static volatile CountDownLatch gate = new CountDownLatch(0);
    static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    static void start() throws Exception {
        GatfConfigToolUtil.authSrc = null;
        Files.write(ROOT.resolve("hook.secret"), (SECRET + "\n").getBytes(StandardCharsets.UTF_8));
        Files.write(ROOT.resolve(ScheduleService.FILE), ("{\"schedules\": ["
                + "{\"id\": \"deploy\", \"triggers\": {\"webhook\": {\"secret\": \"file:hook.secret\"}}},"
                + "{\"id\": \"nightly\", \"cron\": \"0 3 * * *\", \"timezone\": \"Asia/Kolkata\"}]}").getBytes(StandardCharsets.UTF_8));
        GatfConfigToolUtil mojo = new GatfConfigToolUtil();
        mojo.setRootDir(ROOT.toString());
        RunLauncher fake = (spec, run) -> {
            ran.add(spec.id + ":" + run.trigger);
            gate.await(20, TimeUnit.SECONDS);
            return RunLauncher.Outcome.passed();
        };
        svc = ScheduleService.start(ROOT.toFile(), fake, System.out::println);
        server = new HttpServer();
        NetworkListener nl = new NetworkListener("test", "127.0.0.1", 0);
        server.addListener(nl);
        server.getServerConfiguration().addHttpHandler(new GatfScheduleHandler(mojo, svc), "/schedules");
        server.getServerConfiguration().addHttpHandler(new GatfTriggerHandler(svc), "/trigger");
        server.start();
        base = "http://127.0.0.1:" + nl.getPort();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.shutdownNow();
        if (svc != null) svc.stop();
        GatfConfigToolUtil.authSrc = null;
    }

    @BeforeEach
    void reset() {
        GatfConfigToolUtil.authSrc = null;
        gate = new CountDownLatch(0);
    }

    static HttpResponse<String> post(String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .POST(BodyPublishers.ofString(body));
        if (headers.length > 0) b.headers(headers);
        return CLIENT.send(b.build(), BodyHandlers.ofString());
    }

    static HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).GET().build(), BodyHandlers.ofString());
    }

    static String[] signed(String body, long ts) {
        return new String[] { WebhookVerifier.H_TIMESTAMP, Long.toString(ts), WebhookVerifier.H_SIGNATURE,
                WebhookVerifier.sign(SECRET.getBytes(StandardCharsets.UTF_8), Long.toString(ts), body.getBytes(StandardCharsets.UTF_8)) };
    }

    static long now() {
        return System.currentTimeMillis() / 1000;
    }

    static JsonNode json(HttpResponse<String> r) throws Exception {
        return WorkflowContextHandler.OM.readTree(r.body());
    }

    static void awaitIdle() throws Exception {
        long until = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < until) {
            JsonNode s = json(get("/schedules"));
            boolean busy = false;
            for (JsonNode n : s.get("schedules")) busy |= n.get("running").asBoolean() || n.get("queued").asInt() > 0;
            if (!busy) return;
            Thread.sleep(20);
        }
        throw new AssertionError("scheduled runs did not finish");
    }

    @Test
    void listingShowsSchedulesAndNoSecret() throws Exception {
        HttpResponse<String> r = get("/schedules");
        assertThat(r.statusCode()).isEqualTo(200);
        JsonNode j = json(r);
        assertThat(j.get("enabled").asBoolean()).isTrue();
        assertThat(j.get("schedules")).hasSize(2);
        assertThat(j.get("schedules").get(1).get("nextFire").asText()).endsWith("+05:30");
        assertThat(r.body()).doesNotContain(SECRET);
    }

    @Test
    void signedWebhookStartsARunThatAppearsInHistory() throws Exception {
        String body = "{\"commit\":\"abc123\"}";
        HttpResponse<String> r = post("/trigger/deploy", body, signed(body, now()));
        assertThat(r.statusCode()).isEqualTo(202);
        String runId = json(r).get("runId").asText();
        awaitIdle();
        JsonNode h = json(get("/schedules/history?id=deploy&limit=5"));
        boolean found = false;
        for (JsonNode n : h.get("runs")) {
            if (n.get("id").asText().equals(runId)) {
                found = true;
                assertThat(n.get("status").asText()).isEqualTo("PASSED");
                assertThat(n.get("trigger").asText()).isEqualTo("WEBHOOK");
                assertThat(n.get("durationMs").isNumber()).isTrue();
            }
        }
        assertThat(found).isTrue();
        assertThat(ran).contains("deploy:WEBHOOK");
    }

    @Test
    void unsignedWrongStaleReplayedAndUnknownAreAll401() throws Exception {
        String body = "{}";
        assertThat(post("/trigger/deploy", body).statusCode()).isEqualTo(401);
        String[] h = signed(body, now());
        String[] wrong = h.clone();
        wrong[3] = WebhookVerifier.sign("not-the-secret-at-all-xx".getBytes(StandardCharsets.UTF_8), h[1], body.getBytes(StandardCharsets.UTF_8));
        assertThat(post("/trigger/deploy", body, wrong).statusCode()).isEqualTo(401);
        assertThat(post("/trigger/deploy", body, signed(body, now() - 3600)).statusCode()).isEqualTo(401);
        assertThat(post("/trigger/nightly", body, signed(body, now())).statusCode()).isEqualTo(401);   // no webhook on it
        assertThat(post("/trigger/ghost", body, signed(body, now())).statusCode()).isEqualTo(401);
        HttpResponse<String> first = post("/trigger/deploy", body, h);
        assertThat(first.statusCode()).isEqualTo(202);
        awaitIdle();
        HttpResponse<String> replay = post("/trigger/deploy", body, h);
        assertThat(replay.statusCode()).isEqualTo(401);
        assertThat(replay.body()).doesNotContain("deploy").doesNotContain(SECRET);
    }

    @Test
    void overlappingFireIsSkippedWith409() throws Exception {
        gate = new CountDownLatch(1);
        try {
            String b1 = "{\"n\":1}", b2 = "{\"n\":2}";
            assertThat(post("/trigger/deploy", b1, signed(b1, now())).statusCode()).isEqualTo(202);
            HttpResponse<String> second = post("/trigger/deploy", b2, signed(b2, now()));
            assertThat(second.statusCode()).isEqualTo(409);
            assertThat(json(second).get("status").asText()).isEqualTo("SKIPPED");
            assertThat(json(second).get("message").asText()).contains("overlap");
            HttpResponse<String> manual = post("/schedules/run?id=deploy", "");
            assertThat(manual.statusCode()).isEqualTo(409);
        } finally {
            gate.countDown();
        }
        awaitIdle();
    }

    @Test
    void methodsSizesAndUnknownRoutes() throws Exception {
        assertThat(get("/trigger/deploy").statusCode()).isEqualTo(405);
        String big = "x".repeat((1 << 20) + 1);
        assertThat(post("/trigger/deploy", big, signed(big, now())).statusCode()).isEqualTo(413);
        assertThat(get("/schedules/run?id=deploy").statusCode()).isEqualTo(405);
        assertThat(post("/schedules/run?id=ghost", "").statusCode()).isEqualTo(404);
        assertThat(post("/schedules", "").statusCode()).isEqualTo(405);
        assertThat(get("/schedules/history?limit=x").statusCode()).isEqualTo(400);
        assertThat(get("/schedules/nope").statusCode()).isEqualTo(404);
        HttpResponse<String> manual = post("/schedules/run?id=nightly", "");
        assertThat(manual.statusCode()).isEqualTo(202);
        assertThat(json(manual).get("run").get("trigger").asText()).isEqualTo("MANUAL");
        awaitIdle();
    }

    @Test
    void consoleRoutesNeedTheLoginButTheTriggerUsesItsSignature() throws Exception {
        Properties users = new Properties();
        users.put("admin", "pw");
        GatfConfigToolUtil.authSrc = users;
        assertThat(get("/schedules").statusCode()).isEqualTo(401);
        assertThat(post("/schedules/run?id=deploy", "").statusCode()).isEqualTo(401);
        String body = "{\"auth\":true}";
        HttpResponse<String> r = post("/trigger/deploy", body, signed(body, now()));
        assertThat(r.statusCode()).isEqualTo(202);
        assertThat(r.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
        GatfConfigToolUtil.authSrc = null;
        awaitIdle();
    }
}
