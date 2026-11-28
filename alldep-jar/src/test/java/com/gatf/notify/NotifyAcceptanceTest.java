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
package com.gatf.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.schedule.RunLauncher;
import com.gatf.schedule.RunRecord;
import com.gatf.schedule.ScheduleHistory;
import com.gatf.schedule.ScheduleSpec;
import com.gatf.schedule.Scheduler;
import com.gatf.secret.SecretFixture;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetup;
import com.sun.net.httpserver.HttpServer;

import jakarta.mail.internet.MimeMessage;

/**
 * Δ198 accept: a failing then passing scheduled run sends "failed" then "recovered" to a fixture webhook and a fixture
 * SMTP server (GreenMail, as {@code EmailGateway} runs it), with no secret in either. The scheduler, the listener
 * registration, the HTTP and SMTP clients are all real; only the suite run is faked.
 */
class NotifyAcceptanceTest {

    static final ObjectMapper OM = new ObjectMapper();

    @TempDir
    Path root;

    HttpServer hook;
    GreenMail smtp;
    final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    final List<String> headerDumps = Collections.synchronizedList(new ArrayList<>());
    final AtomicReference<String> auth = new AtomicReference<>();
    final List<String> log = Collections.synchronizedList(new ArrayList<>());

    String hookPath, smtpPassword, hookToken;
    NotifyListener listener;

    @BeforeEach
    void fixtures() throws Exception {
        long n = System.nanoTime();
        hookPath = "/hooks/T0SECRET" + n;
        smtpPassword = "smtp-pass-" + n + "-xyz";
        hookToken = "hook-token-" + n + "-abc";
        hook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hook.createContext("/", ex -> {
            try (InputStream in = ex.getRequestBody()) {
                bodies.add(ex.getRequestURI().getPath() + " " + new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            StringBuilder h = new StringBuilder();
            ex.getRequestHeaders().forEach((k, v) -> {
                if (!"Authorization".equalsIgnoreCase(k)) h.append(k).append('=').append(v).append(';');
            });
            headerDumps.add(h.toString());
            ex.sendResponseHeaders(hookPath.equals(ex.getRequestURI().getPath()) ? 204 : 404, -1);
            ex.close();
        });
        hook.start();
        smtp = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));
        smtp.setUser("bot@example.com", "bot@example.com", smtpPassword);
        smtp.start();

        Files.createDirectories(root.resolve("secrets"));
        Files.writeString(root.resolve("secrets/hook.url"), "http://127.0.0.1:" + hook.getAddress().getPort() + hookPath + "\n");
        Files.writeString(root.resolve("secrets/smtp.pw"), smtpPassword);
        Files.writeString(root.resolve("secrets/hook.token"), hookToken);
        int dead;
        try (ServerSocket s = new ServerSocket(0)) {
            dead = s.getLocalPort();   // closed: connection refused
        }
        Files.writeString(root.resolve("secrets/dead.url"), "http://127.0.0.1:" + dead + "/nobody-home-" + n);
        Files.writeString(root.resolve(NotifyConfig.FILE), "{\n"
                + "  \"baseUrl\": \"https://gatf.example.com\", \"timeoutSeconds\": 5, \"retries\": 1,\n"
                + "  \"notifiers\": [\n"
                + "    {\"id\": \"dead\", \"type\": \"slack\", \"url\": \"${secret:file:secrets/dead.url}\", \"on\": [\"always\"]},\n"
                + "    {\"id\": \"hook\", \"type\": \"webhook\", \"url\": \"${secret:file:secrets/hook.url}\", \"on\": [\"fail\", \"recover\"],\n"
                + "     \"headers\": {\"Authorization\": \"Bearer ${secret:file:secrets/hook.token}\"}, \"schedules\": [\"nightly\"]},\n"
                + "    {\"id\": \"mail\", \"type\": \"email\", \"on\": [\"fail\", \"recover\"],\n"
                + "     \"smtp\": {\"host\": \"127.0.0.1\", \"port\": " + smtp.getSmtp().getPort() + ", \"security\": \"none\",\n"
                + "              \"username\": \"bot@example.com\", \"password\": \"${secret:file:secrets/smtp.pw}\"},\n"
                + "     \"from\": \"bot@example.com\", \"to\": [\"qa@example.com\"], \"attachResults\": true},\n"
                + "    {\"id\": \"other\", \"type\": \"webhook\", \"url\": \"${secret:file:secrets/hook.url}\", \"schedules\": [\"another\"]}\n"
                + "  ]\n}\n");
    }

    @AfterEach
    void stop() {
        if (listener != null) listener.shutdown();
        if (hook != null) hook.stop(0);
        if (smtp != null) smtp.stop();
        // Δ240f: the hook and dead URLs were resolved as secrets; left registered they mask "//127.0.0.1:" in every
        // later test's text (MailStepsTest's IMAP errors)
        SecretFixture.clear();
    }

    @Test
    void failingThenPassingRunSendsFailedThenRecoveredWithNoSecret() throws Exception {
        Deque<RunLauncher.Outcome> outcomes = new ArrayDeque<>();
        // the failure message leaks the SMTP password, as a badly written test might: it must be masked everywhere
        outcomes.add(RunLauncher.Outcome.failed("2 testcases have failed; login used " + smtpPassword));
        outcomes.add(RunLauncher.Outcome.passed());
        File out = root.resolve("out").toFile();
        out.mkdirs();
        RunLauncher fake = (spec, run) -> {
            RunLauncher.Outcome o = outcomes.poll();
            boolean bad = o.status == RunRecord.Status.FAILED;   // each run writes its CI results, as the CLI reporters do
            Files.writeString(new File(out, "gatf-results.json").toPath(), "{\"summary\":{\"env\":\"staging\"},\"tests\":["
                    + "{\"suite\":\"orders.xml\",\"name\":\"t1\",\"title\":\"create order\",\"status\":\"" + (bad ? "failed" : "passed")
                    + "\",\"error\":" + (bad ? "\"expected 201 but was 500 for " + smtpPassword + "\"" : "null") + "},"
                    + "{\"suite\":\"orders.xml\",\"name\":\"t2\",\"title\":\"list orders\",\"status\":\"passed\",\"error\":null}]}");
            return o;
        };
        ScheduleSpec spec = new ScheduleSpec();
        spec.id = "nightly";
        spec.cron = "@daily";
        Scheduler s = new Scheduler(List.of(spec), root.toFile(), Clock.systemUTC(), fake, new ScheduleHistory(50), Runnable::run,
                (repo, ref) -> Optional.empty(), k -> null, log::add);
        listener = NotifyService.attach(s, root.toFile(), run -> RunDetails.fromOutDir(out, run.startedAt, null), log::add);
        assertThat(listener).isNotNull();
        assertThat(NotifyService.active()).isTrue();

        RunRecord first = s.fire("nightly", RunRecord.Trigger.MANUAL, "");
        RunRecord second = s.fire("nightly", RunRecord.Trigger.MANUAL, "");
        assertThat(listener.drain(30_000)).isTrue();

        // the runs themselves are unaffected by the dead notifier
        assertThat(s.history().list("nightly", 5)).extracting(r -> r.status)
                .containsExactly(RunRecord.Status.PASSED, RunRecord.Status.FAILED);

        // webhook: failed, then recovered, with the bearer token from the secret ref
        assertThat(bodies).hasSize(2);
        JsonNode failed = OM.readTree(bodies.get(0).substring(bodies.get(0).indexOf(' ') + 1));
        JsonNode recovered = OM.readTree(bodies.get(1).substring(bodies.get(1).indexOf(' ') + 1));
        assertThat(failed.get("event").asText()).isEqualTo("failed");
        assertThat(failed.get("runId").asText()).isEqualTo(first.id);
        assertThat(failed.get("failedTests").get(0).get("name").asText()).isEqualTo("orders.xml › create order");
        assertThat(failed.get("profile").asText()).isEqualTo("staging");
        assertThat(failed.get("links").get("report").asText()).isEqualTo("https://gatf.example.com/app/#/reports");
        assertThat(failed.get("message").asText()).contains("2 testcases have failed").contains("***");
        assertThat(recovered.get("event").asText()).isEqualTo("recovered");
        assertThat(recovered.get("runId").asText()).isEqualTo(second.id);
        assertThat(recovered.get("failedCount").asInt()).isZero();
        assertThat(auth.get()).isEqualTo("Bearer " + hookToken);

        // SMTP: failed, then recovered
        assertThat(smtp.waitForIncomingEmail(10_000, 2)).isTrue();
        MimeMessage[] mails = smtp.getReceivedMessages();
        assertThat(mails).hasSize(2);
        assertThat(mails[0].getSubject()).isEqualTo("[GATF] nightly failed");
        assertThat(mails[1].getSubject()).isEqualTo("[GATF] nightly recovered");
        String mail0 = GreenMailUtil.getWholeMessage(mails[0]) + decoded(mails[0]);
        String mail1 = GreenMailUtil.getWholeMessage(mails[1]) + decoded(mails[1]);
        assertThat(mail0).contains("filename=gatf-results.json");   // the run's results, attached (masked)
        assertThat(decoded(mails[0])).contains("orders.xml › create order: expected 201 but was 500 for ***")
                .contains("\"error\":\"expected 201 but was 500 for ***\"");
        // each mail carries its own run's results, even though the second run overwrote the file before the first mail left
        assertThat(decoded(mails[1])).contains("\"title\":\"create order\",\"status\":\"passed\"").doesNotContain("expected 201");

        // no secret in either receiver, nor in the log or the history
        List<String> everything = new ArrayList<>();
        for (String b : bodies) everything.add(b.substring(b.indexOf(' ') + 1));   // the path is the request target, not content
        everything.addAll(headerDumps);
        everything.add(mail0);
        everything.add(mail1);
        everything.addAll(log);
        for (RunRecord r : s.history().list("nightly", 5)) everything.add(OM.writeValueAsString(r));
        for (String t : everything) {
            assertThat(t).doesNotContain(smtpPassword).doesNotContain(hookToken).doesNotContain("T0SECRET").doesNotContain("nobody-home");
            assertThat(t).doesNotContain(java.util.Base64.getEncoder().encodeToString(smtpPassword.getBytes(StandardCharsets.UTF_8)));
        }
        for (String b : bodies) assertThat(b).startsWith(hookPath + " ");   // delivered to the URL from the secret ref

        // the dead notifier was retried (bounded) and given up, without a URL in the log
        assertThat(log).anyMatch(l -> l.contains("notifier dead: gave up on run " + first.id + " after 2 attempt(s)"));
        assertThat(log).anyMatch(l -> l.contains("notifier hook: sent 'failed'"));
        assertThat(log).anyMatch(l -> l.contains("notifier mail: sent 'recovered'"));
        assertThat(log).noneMatch(l -> l.contains("notifier other:"));
    }

    @Test
    void noFileMeansNoListenerAndABadFileIsLoggedNotFatal() throws Exception {
        Scheduler s = new Scheduler(List.of(), root.toFile(), Clock.systemUTC(), (spec, run) -> RunLauncher.Outcome.passed(),
                new ScheduleHistory(5), Runnable::run, (repo, ref) -> Optional.empty(), k -> null, log::add);
        assertThat(NotifyService.attach(null, root.toFile(), null, log::add)).isNull();   // schedules off: say so
        assertThat(log).anyMatch(l -> l.contains("no schedules are running"));
        log.clear();
        Files.delete(root.resolve(NotifyConfig.FILE));
        assertThat(NotifyService.attach(s, root.toFile(), null, log::add)).isNull();
        assertThat(log).isEmpty();
        Files.writeString(root.resolve(NotifyConfig.FILE),
                "{\"notifiers\":[{\"id\":\"x\",\"type\":\"slack\",\"url\":\"https://hooks.slack.com/services/LITERAL\"}]}");
        assertThat(NotifyService.attach(s, root.toFile(), null, log::add)).isNull();
        assertThat(log).anyMatch(l -> l.startsWith("[notify] not started:") && l.contains("must be a secret reference"));
    }

    @Test
    void aMissingSecretIsReportedAtStartAndEachSendFailsWithoutRetrying() throws Exception {
        Files.writeString(root.resolve(NotifyConfig.FILE), "{\"retries\": 3, \"notifiers\":[{\"id\":\"x\",\"type\":\"webhook\",\"on\":[\"always\"],"
                + "\"url\":\"${secret:file:secrets/missing.url}\"}]}");
        Scheduler s = new Scheduler(List.of(cronSpec()), root.toFile(), Clock.systemUTC(), (spec, run) -> RunLauncher.Outcome.passed(),
                new ScheduleHistory(5), Runnable::run, (repo, ref) -> Optional.empty(), k -> null, log::add);
        listener = NotifyService.attach(s, root.toFile(), null, log::add);
        assertThat(log).anyMatch(l -> l.contains("notifier x:") && l.contains("cannot read file") && l.contains("it will fail until this is fixed"));
        s.fire("nightly", RunRecord.Trigger.MANUAL, "");
        assertThat(listener.drain(10_000)).isTrue();
        assertThat(log).anyMatch(l -> l.contains("notifier x: gave up on run") && l.contains("after 1 attempt(s)"));
        assertThat(s.history().list("nightly", 1).get(0).status).isEqualTo(RunRecord.Status.PASSED);
    }

    /** Every part of a message, decoded (text bodies and attachments), so a secret cannot hide in base64. */
    static String decoded(jakarta.mail.Part p) throws Exception {
        Object c = p.getContent();
        if (c instanceof jakarta.mail.Multipart) {
            jakarta.mail.Multipart mp = (jakarta.mail.Multipart) c;
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < mp.getCount(); i++) b.append(decoded(mp.getBodyPart(i))).append('\n');
            return b.toString();
        }
        if (c instanceof String) return (String) c;
        try (InputStream in = p.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static ScheduleSpec cronSpec() {
        ScheduleSpec spec = new ScheduleSpec();
        spec.id = "nightly";
        spec.cron = "@daily";
        return spec;
    }
}
