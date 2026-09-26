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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ197: the scheduler with a fake clock and a hand-cranked run executor. Covers the card's accept line: a cron schedule
 * and a signed webhook each start a run that appears in history, an unsigned webhook is refused, and an overlapping fire
 * is skipped and logged.
 */
class SchedulerTest {

    static final String SECRET = "hook-secret-0123456789-abcdef";

    /** A settable clock. */
    static final class FakeClock extends Clock {
        long ms;

        FakeClock(String iso) {
            ms = Instant.parse(iso).toEpochMilli();
        }

        void advanceSeconds(long s) {
            ms += s * 1000;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public long millis() {
            return ms;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(ms);
        }
    }

    /** Runs submitted work only when told to. */
    static final class ManualExecutor implements Executor {
        final Deque<Runnable> q = new ArrayDeque<>();

        @Override
        public void execute(Runnable r) {
            q.add(r);
        }

        void runNext() {
            q.poll().run();
        }

        void runAll() {
            while (!q.isEmpty()) runNext();
        }
    }

    static final class Rig {
        final FakeClock clock = new FakeClock("2026-11-16T09:58:30Z");
        final ManualExecutor exec = new ManualExecutor();
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        final List<String> launched = new ArrayList<>();
        final Deque<RunLauncher.Outcome> outcomes = new ArrayDeque<>();
        final Map<String, String> env = new HashMap<>();
        final ScheduleHistory history = new ScheduleHistory(100);
        Scheduler s;

        Rig(File root, GitRefPoller.LsRemote ls, ScheduleSpec... specs) {
            env.put("HOOK_SECRET", SECRET);
            RunLauncher l = (spec, run) -> {
                launched.add(spec.id + ":" + run.trigger);
                clock.advanceSeconds(42);
                RunLauncher.Outcome o = outcomes.poll();
                if (o == null) return RunLauncher.Outcome.passed();
                if (o.message != null && o.message.startsWith("throw:")) throw new IllegalStateException(o.message.substring(6));
                return o;
            };
            s = new Scheduler(List.of(specs), root, clock, l, history, exec, ls, env::get, log::add);
        }

        Rig(ScheduleSpec... specs) {
            this(new File("."), (r, f) -> Optional.empty(), specs);
        }
    }

    static ScheduleSpec cron(String id, String expr, String tz) {
        ScheduleSpec s = new ScheduleSpec();
        s.id = id;
        s.cron = expr;
        s.timezone = tz;
        return s;
    }

    static ScheduleSpec hook(String id) {
        ScheduleSpec s = new ScheduleSpec();
        s.id = id;
        s.triggers.webhook = new ScheduleSpec.Webhook();
        s.triggers.webhook.secret = "env:HOOK_SECRET";
        return s;
    }

    static Map<String, String> signed(long epochSeconds, byte[] body) {
        Map<String, String> h = new HashMap<>();
        h.put(WebhookVerifier.H_TIMESTAMP, Long.toString(epochSeconds));
        h.put(WebhookVerifier.H_SIGNATURE, WebhookVerifier.sign(SECRET.getBytes(StandardCharsets.UTF_8), Long.toString(epochSeconds), body));
        return h;
    }

    @Test
    void cronScheduleStartsARunThatAppearsInHistory() {
        Rig r = new Rig(cron("nightly", "0 10 * * *", "UTC"));
        r.s.tick();                       // 09:58:30: computes the next slot, nothing due
        assertThat(r.exec.q).isEmpty();
        r.clock.advanceSeconds(60);       // 09:59:30
        r.s.tick();
        assertThat(r.exec.q).isEmpty();
        r.clock.advanceSeconds(31);       // 10:00:01
        r.s.tick();
        assertThat(r.exec.q).hasSize(1);
        r.s.tick();                       // the same slot never fires twice
        assertThat(r.exec.q).hasSize(1);
        RunRecord queued = r.history.list("nightly", 1).get(0);
        assertThat(queued.status).isEqualTo(RunRecord.Status.QUEUED);
        assertThat(queued.trigger).isEqualTo(RunRecord.Trigger.CRON);
        assertThat(queued.detail).contains("0 10 * * *").contains("2026-11-16T10:00Z");
        r.exec.runAll();
        RunRecord done = r.history.list("nightly", 1).get(0);
        assertThat(done.id).isEqualTo(queued.id);
        assertThat(done.status).isEqualTo(RunRecord.Status.PASSED);
        assertThat(done.durationMs).isEqualTo(42_000L);
        assertThat(done.links).containsEntry("reports", "/app/#/reports").containsKey("history");
        assertThat(r.launched).containsExactly("nightly:CRON");
        assertThat(r.s.status().get(0).get("nextFire")).isEqualTo("2026-11-17T10:00Z");
    }

    @Test
    void cronIsReadInTheScheduleTimezone() {
        Rig r = new Rig(cron("ist", "30 15 * * *", "Asia/Kolkata"));   // 15:30 IST = 10:00 UTC
        r.s.tick();
        r.clock.advanceSeconds(91);
        r.s.tick();
        assertThat(r.exec.q).hasSize(1);
        assertThat(r.history.list("ist", 1).get(0).detail).contains("2026-11-16T15:30+05:30");
    }

    @Test
    void missedSlotsCollapseIntoOneFire() {
        Rig r = new Rig(cron("often", "*/5 * * * *", "UTC"));
        r.s.tick();                       // next slot 10:00
        r.clock.advanceSeconds(3600);     // an hour of missed slots (server paused)
        r.s.tick();
        assertThat(r.exec.q).hasSize(1);
        assertThat(r.history.list("often", 1).get(0).detail).contains("late by").contains("collapse");
        r.s.tick();
        assertThat(r.exec.q).hasSize(1);
    }

    @Test
    void signedWebhookStartsARunAndUnsignedIsRefused() {
        Rig r = new Rig(hook("deploy"));
        byte[] body = "{\"sha\":\"abc\"}".getBytes(StandardCharsets.UTF_8);
        long now = r.clock.millis() / 1000;

        Scheduler.WebhookResult unsigned = r.s.webhook("deploy", k -> null, body);
        assertThat(unsigned.run).isNull();
        assertThat(unsigned.verdict).isEqualTo(WebhookVerifier.Verdict.MISSING_SIGNATURE);
        assertThat(r.history.list(null, 10)).isEmpty();
        assertThat(r.log).anyMatch(l -> l.contains("webhook refused") && l.contains("MISSING_SIGNATURE"));

        Map<String, String> h = signed(now, body);
        Scheduler.WebhookResult ok = r.s.webhook("deploy", h::get, body);
        assertThat(ok.run.status).isEqualTo(RunRecord.Status.QUEUED);
        r.exec.runAll();
        RunRecord done = r.history.list("deploy", 1).get(0);
        assertThat(done.trigger).isEqualTo(RunRecord.Trigger.WEBHOOK);
        assertThat(done.status).isEqualTo(RunRecord.Status.PASSED);

        // the same signed call again is a replay
        assertThat(r.s.webhook("deploy", h::get, body).run).isNull();
    }

    @Test
    void unknownScheduleAndScheduleWithoutWebhookLookLikeABadSignature() {
        Rig r = new Rig(hook("deploy"), cron("plain", "@daily", "UTC"));
        byte[] body = new byte[0];
        Map<String, String> h = signed(r.clock.millis() / 1000, body);
        assertThat(r.s.webhook("nope", h::get, body).run).isNull();
        assertThat(r.s.webhook("plain", h::get, body).run).isNull();
        assertThat(r.history.list(null, 10)).isEmpty();
    }

    @Test
    void overlappingFireIsSkippedAndLogged() {
        Rig r = new Rig(cron("busy", "* * * * *", "UTC"));
        r.s.tick();
        r.clock.advanceSeconds(31);       // 09:59:01
        r.s.tick();
        assertThat(r.exec.q).hasSize(1);  // first run queued, not finished
        r.clock.advanceSeconds(60);
        r.s.tick();                       // next slot while the first is in flight
        assertThat(r.exec.q).hasSize(1);
        List<RunRecord> h = r.history.list("busy", 10);
        assertThat(h.get(0).status).isEqualTo(RunRecord.Status.SKIPPED);
        assertThat(h.get(0).message).contains("overlap").contains("SKIP");
        assertThat(r.log).anyMatch(l -> l.contains("busy") && l.contains("fire skipped") && l.contains("overlap"));
        // a manual Run now is subject to the same rule
        assertThat(r.s.fire("busy", RunRecord.Trigger.MANUAL, "x").status).isEqualTo(RunRecord.Status.SKIPPED);
        r.exec.runAll();
        assertThat(r.s.fire("busy", RunRecord.Trigger.MANUAL, "x").status).isEqualTo(RunRecord.Status.QUEUED);
    }

    @Test
    void queuePolicyKeepsOneWaitingRun() {
        ScheduleSpec q = cron("q", "@daily", "UTC");
        q.overlap = ScheduleSpec.OverlapPolicy.QUEUE;
        Rig r = new Rig(q);
        assertThat(r.s.fire("q", RunRecord.Trigger.MANUAL, "1").status).isEqualTo(RunRecord.Status.QUEUED);
        assertThat(r.s.fire("q", RunRecord.Trigger.MANUAL, "2").status).isEqualTo(RunRecord.Status.QUEUED);
        RunRecord third = r.s.fire("q", RunRecord.Trigger.MANUAL, "3");
        assertThat(third.status).isEqualTo(RunRecord.Status.SKIPPED);
        assertThat(third.message).contains("QUEUE");
        r.exec.runNext();
        assertThat(r.s.status().get(0).get("queued")).isEqualTo(1);
        assertThat(r.s.fire("q", RunRecord.Trigger.MANUAL, "4").status).isEqualTo(RunRecord.Status.QUEUED);
        r.exec.runAll();
        assertThat(r.launched).hasSize(3);
    }

    @Test
    void differentSchedulesDoNotBlockEachOther() {
        Rig r = new Rig(cron("a", "@daily", "UTC"), cron("b", "@daily", "UTC"));
        assertThat(r.s.fire("a", RunRecord.Trigger.MANUAL, "").status).isEqualTo(RunRecord.Status.QUEUED);
        assertThat(r.s.fire("b", RunRecord.Trigger.MANUAL, "").status).isEqualTo(RunRecord.Status.QUEUED);
        r.exec.runAll();
        assertThat(r.launched).containsExactly("a:MANUAL", "b:MANUAL");
    }

    @Test
    void listenerSeesFailedThenRecoveredWithThePreviousRun() {
        Rig r = new Rig(cron("flaky", "@daily", "UTC"));
        List<String> events = new ArrayList<>();
        r.s.addListener((run, prev) -> events.add(run.status + "<-" + (prev == null ? "none" : prev.status)));
        r.s.addListener((run, prev) -> {
            throw new RuntimeException("listener boom");
        });
        r.outcomes.add(RunLauncher.Outcome.failed("2 testcases have failed"));
        r.outcomes.add(RunLauncher.Outcome.passed());
        r.outcomes.add(new RunLauncher.Outcome(RunRecord.Status.FAILED, "throw:kaput"));
        for (int i = 0; i < 3; i++) {
            r.s.fire("flaky", RunRecord.Trigger.MANUAL, "");
            r.exec.runAll();
        }
        assertThat(events).containsExactly("FAILED<-none", "PASSED<-FAILED", "ERROR<-PASSED");
        assertThat(r.history.list("flaky", 1).get(0).message).isEqualTo("kaput");
        assertThat(r.log).anyMatch(l -> l.contains("listener") && l.contains("listener boom"));
    }

    @Test
    void skippedFiresNeverReachListeners() {
        Rig r = new Rig(cron("x", "@daily", "UTC"));
        List<RunRecord> seen = new ArrayList<>();
        r.s.addListener((run, prev) -> seen.add(run));
        r.s.fire("x", RunRecord.Trigger.MANUAL, "");
        r.s.fire("x", RunRecord.Trigger.MANUAL, "");   // skipped
        r.exec.runAll();
        assertThat(seen).hasSize(1);
    }

    @Test
    void disabledScheduleNeverFires() {
        ScheduleSpec d = cron("off", "* * * * *", "UTC");
        d.enabled = false;
        Rig r = new Rig(d);
        r.s.tick();
        r.clock.advanceSeconds(120);
        r.s.tick();
        assertThat(r.exec.q).isEmpty();
        assertThat(r.s.fire("off", RunRecord.Trigger.MANUAL, "").message).contains("disabled");
        assertThat(r.s.status().get(0).get("nextFire")).isNull();
        assertThat(r.s.fire("missing", RunRecord.Trigger.MANUAL, "")).isNull();
    }

    @Test
    void secretsNeverReachHistoryLogsOrStatus() throws Exception {
        ScheduleSpec h = hook("deploy");
        h.triggers.gitRef = new ScheduleSpec.GitRef();
        h.triggers.gitRef.repo = "https://bot:" + SECRET + "@git.example.com/app.git";
        h.triggers.gitRef.pollSeconds = 10;
        String[] sha = { "1111111111111111111111111111111111111111" };
        Rig r = new Rig(new File("."), (repo, ref) -> {
            if (sha[0].startsWith("f")) throw new java.io.IOException("auth failed for " + repo);
            return Optional.of(sha[0]);
        }, h);
        r.outcomes.add(RunLauncher.Outcome.failed("login with " + SECRET + " failed"));
        byte[] body = SECRET.getBytes(StandardCharsets.UTF_8);
        Map<String, String> hd = signed(r.clock.millis() / 1000, body);
        hd.put(WebhookVerifier.H_GITHUB_DELIVERY, SECRET);
        r.s.webhook("deploy", hd::get, body);
        r.exec.runAll();
        r.s.pollGitRefs();
        sha[0] = "ffffffffffffffffffffffffffffffffffffffff";
        r.clock.advanceSeconds(11);
        r.s.pollGitRefs();
        String all = new ObjectMapper().writeValueAsString(r.history.list(null, 100)) + new ObjectMapper().writeValueAsString(r.s.status())
                + String.join("\n", r.log);
        assertThat(all).doesNotContain(SECRET).contains("***");
        assertThat(all).doesNotContain("bot:");
    }

    @Test
    void missingWebhookSecretDisablesOnlyTheWebhook() {
        ScheduleSpec h = hook("deploy");
        h.triggers.webhook.secret = "env:NOT_SET_ANYWHERE";
        h.cron = "@daily";
        Rig r = new Rig(h);
        assertThat(r.s.status().get(0).get("triggerError")).asString().contains("NOT_SET_ANYWHERE");
        byte[] body = new byte[0];
        Map<String, String> hd = signed(r.clock.millis() / 1000, body);
        assertThat(r.s.webhook("deploy", hd::get, body).run).isNull();
        assertThat(r.s.fire("deploy", RunRecord.Trigger.MANUAL, "").status).isEqualTo(RunRecord.Status.QUEUED);
    }

    @Test
    void fileDropFiresOnceWhenTheFileIsStable(@TempDir Path root) throws Exception {
        ScheduleSpec s = new ScheduleSpec();
        s.id = "drop";
        s.triggers.fileDrop = new ScheduleSpec.FileDrop();
        s.triggers.fileDrop.dir = "inbox";
        s.triggers.fileDrop.glob = "*.ready";
        s.triggers.fileDrop.pollSeconds = 5;
        Path inbox = Files.createDirectories(root.resolve("inbox"));
        Rig r = new Rig(root.toFile(), (a, b) -> Optional.empty(), s);
        Files.write(inbox.resolve("build-7.ready"), "x".getBytes(StandardCharsets.UTF_8));
        Files.write(inbox.resolve("notes.txt"), "x".getBytes(StandardCharsets.UTF_8));
        r.s.tick();                       // first sighting
        assertThat(r.exec.q).isEmpty();
        r.clock.advanceSeconds(2);
        r.s.tick();                       // poll not due yet
        assertThat(r.exec.q).isEmpty();
        r.clock.advanceSeconds(3);
        r.s.tick();                       // stable: fires and moves the file
        assertThat(r.exec.q).hasSize(1);
        assertThat(r.history.list("drop", 1).get(0).detail).isEqualTo("file build-7.ready");
        assertThat(inbox.resolve(".processed/build-7.ready")).exists();
        assertThat(inbox.resolve("notes.txt")).exists();
        r.exec.runAll();
        r.clock.advanceSeconds(5);
        r.s.tick();
        assertThat(r.exec.q).isEmpty();
    }

    @Test
    void gitRefFiresOnChangeOnlyNotOnFirstSight() {
        ScheduleSpec s = new ScheduleSpec();
        s.id = "git";
        s.triggers.gitRef = new ScheduleSpec.GitRef();
        s.triggers.gitRef.repo = "https://git.example.com/app.git";
        s.triggers.gitRef.pollSeconds = 30;
        String[] sha = { "a".repeat(40) };
        Rig r = new Rig(new File("."), (repo, ref) -> Optional.of(sha[0]), s);
        r.s.pollGitRefs();
        assertThat(r.exec.q).isEmpty();
        sha[0] = "b".repeat(40);
        r.clock.advanceSeconds(10);
        r.s.pollGitRefs();                // not due yet
        assertThat(r.exec.q).isEmpty();
        r.clock.advanceSeconds(20);
        r.s.pollGitRefs();
        assertThat(r.exec.q).hasSize(1);
        assertThat(r.history.list("git", 1).get(0).detail).isEqualTo("main moved to " + "b".repeat(40));
        r.clock.advanceSeconds(30);
        r.s.pollGitRefs();                // unchanged
        assertThat(r.exec.q).hasSize(1);
    }

    @Test
    void invalidOrDuplicateSpecsAreRejectedUpFront() {
        ScheduleSpec bad = cron("bad", "61 * * * *", "UTC");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Rig(bad)).hasMessageContaining("minute");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new Rig(cron("d", "@daily", "UTC"), cron("d", "@hourly", "UTC")))
                .hasMessageContaining("duplicate");
    }
}
