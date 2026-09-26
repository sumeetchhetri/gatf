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
package com.gatf.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ197: regression tests for the blind verifier's findings (round 1). */
class VerifierFindingsTest {

    static final byte[] KEY = "0123456789abcdef-secret".getBytes(StandardCharsets.UTF_8);

    @Test
    void githubReplayWithAFreshDeliveryIdIsStillAReplay() {
        WebhookVerifier v = new WebhookVerifier();
        byte[] body = "{\"ref\":\"main\"}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = new HashMap<>();
        h.put(WebhookVerifier.H_GITHUB_SIGNATURE, WebhookVerifier.signGithub(KEY, body));
        h.put(WebhookVerifier.H_GITHUB_DELIVERY, "d-1");
        assertThat(v.verify(KEY, true, h::get, body, 1_000)).isEqualTo(WebhookVerifier.Verdict.OK);
        h.put(WebhookVerifier.H_GITHUB_DELIVERY, "d-2");   // the delivery id is not signed
        assertThat(v.verify(KEY, true, h::get, body, 1_000 + 3600)).isEqualTo(WebhookVerifier.Verdict.REPLAY);
        h.put(WebhookVerifier.H_GITHUB_DELIVERY, "d-3");
        assertThat(v.verify(KEY, true, h::get, body, 1_000 + WebhookVerifier.GITHUB_MEMORY_SECONDS + 1)).isEqualTo(WebhookVerifier.Verdict.OK);
    }

    @Test
    void gitTimeoutHoldsAgainstASilentRemote() throws Exception {
        Assumptions.assumeTrue(TriggerPartsTest.gitAvailable(), "git not on PATH");
        long saved = GitRefPoller.TIMEOUT_SECONDS;
        List<Socket> held = new CopyOnWriteArrayList<>();
        try (ServerSocket silent = new ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                try {
                    while (true) held.add(silent.accept());   // accept and never answer
                } catch (IOException closed) {
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            GitRefPoller.TIMEOUT_SECONDS = 2;
            long t0 = System.nanoTime();
            assertThatThrownBy(() -> GitRefPoller.gitLsRemote("http://127.0.0.1:" + silent.getLocalPort() + "/r.git", "main"))
                    .isInstanceOf(IOException.class).hasMessageContaining("timed out");
            assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(15));
            // round 2: no git helper process and no drain thread outlives the timeout
            long until = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < until && (gitChildren() > 0 || drainThreads() > 0)) Thread.sleep(100);
            assertThat(gitChildren()).isZero();
            assertThat(drainThreads()).isZero();
        } finally {
            GitRefPoller.TIMEOUT_SECONDS = saved;
            for (Socket s : held) s.close();
        }
    }

    static long gitChildren() {
        return ProcessHandle.current().descendants().filter(ProcessHandle::isAlive)
                .filter(h -> h.info().command().map(c -> c.contains("git")).orElse(false)).count();
    }

    static long drainThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.isAlive() && t.getName().equals("gatf-git-ls-remote-out")).count();
    }

    @Test
    void corruptHistoryLinesAreSkippedAndFiringStillWorks(@TempDir Path root) throws Exception {
        File f = root.resolve("h.jsonl").toFile();
        Files.write(f.toPath(), "{}\n{\"id\":\"x\"}\nnull\n[]\n".getBytes(StandardCharsets.UTF_8));
        ScheduleHistory h = new ScheduleHistory(f, 50);
        assertThat(h.list(null, 10)).isEmpty();
        SchedulerTest.Rig r = new SchedulerTest.Rig(SchedulerTest.cron("a", "@daily", "UTC"));
        Scheduler s = new Scheduler(List.of(SchedulerTest.cron("a", "@daily", "UTC")), root.toFile(), r.clock, (sp, run) -> RunLauncher.Outcome.passed(),
                h, r.exec, (x, y) -> Optional.empty(), k -> null, r.log::add);
        for (int i = 0; i < 3; i++) {
            assertThat(s.fire("a", RunRecord.Trigger.MANUAL, "").status).isEqualTo(RunRecord.Status.QUEUED);
            r.exec.runAll();
        }
        assertThat(s.status().get(0).get("queued")).isEqualTo(0);
        assertThat(s.status().get(0).get("running")).isEqualTo(false);
    }

    @Test
    void aThrowingLauncherOrListenerNeverLeaksTheInFlightCount() {
        SchedulerTest.Rig r = new SchedulerTest.Rig(SchedulerTest.cron("a", "@daily", "UTC"));
        r.outcomes.add(new RunLauncher.Outcome(RunRecord.Status.FAILED, "throw:boom"));
        r.s.addListener((run, prev) -> {
            throw new Error("listener error");
        });
        r.s.fire("a", RunRecord.Trigger.MANUAL, "");
        r.exec.runAll();
        assertThat(r.s.fire("a", RunRecord.Trigger.MANUAL, "").status).isEqualTo(RunRecord.Status.QUEUED);
    }

    @Test
    void everyHourExpressionsKeepFiringThroughTheFallBackHour() {
        ZoneId ny = ZoneId.of("America/New_York");
        CronExpression c = CronExpression.parse("*/5 * * * *");
        ZonedDateTime t = java.time.LocalDateTime.parse("2026-11-01T01:50:00").atZone(ny);   // first pass, EDT
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            t = c.next(t).get();
            out.add(t.toOffsetDateTime().toString());
        }
        assertThat(out).containsExactly("2026-11-01T01:55-04:00", "2026-11-01T01:00-05:00", "2026-11-01T01:05-05:00", "2026-11-01T01:10-05:00");
        // a fixed hour still fires once
        assertThat(CronExpression.parse("30 1 * * *").next(java.time.LocalDateTime.parse("2026-11-01T01:40:00").atZone(ny)).get()
                .toOffsetDateTime().toString()).isEqualTo("2026-11-02T01:30-05:00");
        // minute-only every hour, e.g. 30 * * * *: both 01:30s
        ZonedDateTime a = CronExpression.parse("30 * * * *").next(java.time.LocalDateTime.parse("2026-11-01T01:00:00").atZone(ny)).get();
        ZonedDateTime b = CronExpression.parse("30 * * * *").next(a).get();
        assertThat(List.of(a.toOffsetDateTime().toString(), b.toOffsetDateTime().toString()))
                .containsExactly("2026-11-01T01:30-04:00", "2026-11-01T01:30-05:00");
    }

    @Test
    void passwordsWithAnAtSignAreFullyMasked() {
        assertThat(ScheduleRedactor.mask("https://bob:p@ss@host/r.git")).isEqualTo("https://***@host/r.git");
        assertThat(ScheduleRedactor.mask("see https://host/a@b")).isEqualTo("see https://host/a@b");
    }

    @Test
    void dropsWaitWhileTheScheduleIsBusyAndNoneIsLost(@TempDir Path root) throws Exception {
        ScheduleSpec s = new ScheduleSpec();
        s.id = "drop";
        s.triggers.fileDrop = new ScheduleSpec.FileDrop();
        s.triggers.fileDrop.dir = "in";
        s.triggers.fileDrop.pollSeconds = 1;
        Path in = Files.createDirectories(root.resolve("in"));
        SchedulerTest.Rig r = new SchedulerTest.Rig(root.toFile(), (a, b) -> Optional.empty(), s);
        Files.write(in.resolve("a"), new byte[] { 1 });
        Files.write(in.resolve("b"), new byte[] { 2 });
        Files.write(in.resolve("c\nFAKE LOG LINE"), new byte[] { 3 });
        for (int i = 0; i < 6; i++) {
            r.s.tick();
            r.clock.advanceSeconds(1);
        }
        assertThat(r.exec.q).hasSize(1);   // one claimed, the others wait in place
        assertThat(r.history.list("drop", 10)).noneMatch(x -> x.status == RunRecord.Status.SKIPPED);
        for (int i = 0; i < 6; i++) {
            r.exec.runAll();
            r.s.tick();
            r.clock.advanceSeconds(1);
        }
        r.exec.runAll();
        assertThat(r.launched).hasSize(3);
        assertThat(in.resolve(FileDropWatcher.PROCESSED).toFile().list()).hasSize(3);
        assertThat(r.history.list("drop", 10)).anyMatch(x -> x.detail.equals("file c?FAKE LOG LINE"));
        assertThat(r.log).noneMatch(l -> l.contains("\n"));
    }

    @Test
    void realTickerFiresACronSlot(@TempDir Path root) throws Exception {
        Files.write(root.resolve(ScheduleService.FILE),
                "{\"schedules\": [{\"id\": \"m\", \"cron\": \"* * * * *\"}]}".getBytes(StandardCharsets.UTF_8));
        // shift the clock so the next minute boundary is ~1.5 s away
        long now = System.currentTimeMillis();
        long toBoundary = 60_000 - (now % 60_000);
        Clock clock = Clock.offset(Clock.systemUTC(), Duration.ofMillis(toBoundary - 1_500));
        List<String> ran = new CopyOnWriteArrayList<>();
        ScheduleService svc = ScheduleService.start(root.toFile(), (sp, run) -> {
            ran.add(sp.id + ":" + run.trigger);
            return RunLauncher.Outcome.passed();
        }, l -> {}, clock);
        try {
            long until = System.currentTimeMillis() + 10_000;
            while (ran.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(50);
            assertThat(ran).contains("m:CRON");
            assertThat(Instant.ofEpochMilli(svc.scheduler().history().list("m", 1).get(0).firedAt)).isNotNull();
        } finally {
            svc.stop();
        }
    }
}
