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

import java.io.File;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Δ197: the schedule engine. Pure: the clock, the run executor, the launcher and the git lookup are injected, so tests
 * drive it with a fake clock and a hand-cranked executor. {@link ScheduleService} wires the real ones.
 *
 * <ul>
 * <li>{@link #tick()} fires every cron schedule whose next slot has passed, and polls the file-drop triggers that are due.
 * Slots missed while the server was down, or while a tick was late, collapse into one fire.</li>
 * <li>{@link #pollGitRefs()} polls the git-ref triggers that are due (separately, because {@code git} may block).</li>
 * <li>{@link #fire} is the single entry point every trigger goes through. It applies the overlap rule: a schedule never
 * has more than one run in flight ({@code SKIP}), or one running plus one waiting ({@code QUEUE}). A dropped fire is
 * recorded in the history as SKIPPED and logged.</li>
 * <li>Runs go to the injected executor; the server's is a single worker thread, so scheduled runs never share the
 * output directory with each other.</li>
 * </ul>
 */
public final class Scheduler {

    static final int MAX_MESSAGE = 500;

    private final Clock clock;
    private final RunLauncher launcher;
    private final ScheduleHistory history;
    private final Executor runs;
    private final Consumer<String> log;
    private final Map<String, State> states = new LinkedHashMap<>();
    private final List<RunListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong seq = new AtomicLong();

    final class State {
        final ScheduleSpec spec;
        final CronExpression cron;
        final ZoneId zone;
        ZonedDateTime nextFire;
        int inFlight;
        boolean running;
        FileDropWatcher drop;
        long nextDropPoll;
        GitRefPoller git;
        long nextGitPoll;
        byte[] webhookSecret;
        String triggerError;

        State(ScheduleSpec s) {
            spec = s;
            cron = s.cron == null || s.cron.trim().isEmpty() ? null : CronExpression.parse(s.cron);
            zone = ZoneId.of(s.timezone);
        }
    }

    /**
     * @param specs       valid specs ({@link ScheduleSpec#problems()} empty); webhook secrets are resolved here
     * @param root        server root: relative file-drop dirs and secret files resolve against it
     * @param secretEnv   environment for {@code env:} secret references
     */
    public Scheduler(List<ScheduleSpec> specs, File root, Clock clock, RunLauncher launcher, ScheduleHistory history, Executor runs,
            GitRefPoller.LsRemote lsRemote, java.util.function.Function<String, String> secretEnv, Consumer<String> log) {
        this.clock = clock;
        this.launcher = launcher;
        this.history = history;
        this.runs = runs;
        this.log = log;
        for (ScheduleSpec s : specs) {
            List<String> p = s.problems();
            if (!p.isEmpty()) throw new IllegalArgumentException(String.join("; ", p));
            if (states.containsKey(s.id)) throw new IllegalArgumentException("duplicate schedule id `" + s.id + "`");
            State st = new State(s);
            ScheduleSpec.Triggers t = s.triggers == null ? new ScheduleSpec.Triggers() : s.triggers;
            if (t.webhook != null) {
                try {
                    st.webhookSecret = SecretRef.resolve(t.webhook.secret, root, secretEnv).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                } catch (Exception e) {
                    st.triggerError = "webhook disabled: " + ScheduleRedactor.mask(e.getMessage());
                    log("schedule " + s.id + ": " + st.triggerError);
                }
            }
            if (t.fileDrop != null) {
                File d = new File(t.fileDrop.dir);
                if (!d.isAbsolute()) d = new File(root, t.fileDrop.dir);
                st.drop = new FileDropWatcher(d, t.fileDrop.glob);
            }
            if (t.gitRef != null) st.git = new GitRefPoller(t.gitRef.repo, t.gitRef.ref, lsRemote);
            states.put(s.id, st);
        }
    }

    public void addListener(RunListener l) {
        listeners.add(l);
    }

    private void log(String m) {
        log.accept("[schedules] " + clean(ScheduleRedactor.mask(m)));
    }

    /** Control characters (a newline in a dropped file's name, say) become {@code ?}, so no text can forge a log line. */
    static String clean(String s) {
        if (s == null) return null;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(Character.isISOControl(c) ? '?' : c);
        }
        return b.toString();
    }

    // ---- triggers ----------------------------------------------------------------------------------------------------

    /** Cron slots and file drops that are due now. */
    public void tick() {
        long now = clock.millis();
        List<State> all;
        synchronized (this) {
            all = new ArrayList<>(states.values());
        }
        for (State st : all) {
            if (!st.spec.enabled) continue;
            try {
                tickOne(st, now);
            } catch (RuntimeException e) {
                log("schedule " + st.spec.id + ": tick failed: " + e);   // one schedule never stops the others
            }
        }
    }

    private void tickOne(State st, long now) {
        if (st.cron != null) {
            ZonedDateTime z = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), st.zone);
            ZonedDateTime due;
            synchronized (this) {
                if (st.nextFire == null) st.nextFire = st.cron.next(z).orElse(null);
                due = st.nextFire != null && !z.isBefore(st.nextFire) ? st.nextFire : null;
                if (due != null) st.nextFire = st.cron.next(z).orElse(null);
            }
            if (due != null) {
                long late = now - due.toInstant().toEpochMilli();
                fire(st.spec.id, RunRecord.Trigger.CRON, "cron " + st.cron + " at " + due.toOffsetDateTime()
                        + (late > 120_000 ? " (late by " + (late / 1000) + " s; missed slots collapse into this one)" : ""));
            }
        }
        int room = room(st);
        if (st.drop != null && now >= st.nextDropPoll && room > 0) {   // a busy schedule leaves new drops in place
            st.nextDropPoll = now + st.spec.triggers.fileDrop.pollSeconds * 1000L;
            try {
                for (File f : st.drop.poll(room)) fire(st.spec.id, RunRecord.Trigger.FILE_DROP, "file " + f.getName());
            } catch (Exception e) {
                log("schedule " + st.spec.id + ": file drop poll failed: " + e.getMessage());
            }
        }
    }

    /** How many fires the overlap rule would accept right now. */
    private synchronized int room(State st) {
        return Math.max(0, (st.spec.overlap == ScheduleSpec.OverlapPolicy.SKIP ? 1 : 2) - st.inFlight);
    }

    /** Git-ref triggers that are due now. */
    public void pollGitRefs() {
        long now = clock.millis();
        List<State> all;
        synchronized (this) {
            all = new ArrayList<>(states.values());
        }
        for (State st : all) {
            if (!st.spec.enabled || st.git == null || now < st.nextGitPoll) continue;
            st.nextGitPoll = now + st.spec.triggers.gitRef.pollSeconds * 1000L;
            try {
                Optional<String> moved = st.git.poll();
                if (moved.isPresent()) {
                    fire(st.spec.id, RunRecord.Trigger.GIT_REF, st.spec.triggers.gitRef.ref + " moved to " + moved.get());
                }
            } catch (Exception e) {
                log("schedule " + st.spec.id + ": git ref poll failed: " + e.getMessage());
            }
        }
    }

    /** Result of a webhook call, for the HTTP layer. */
    public static final class WebhookResult {
        /** null when the signature check failed (the caller answers 401 and learns nothing else). */
        public final RunRecord run;
        public final WebhookVerifier.Verdict verdict;

        WebhookResult(RunRecord run, WebhookVerifier.Verdict verdict) {
            this.run = run;
            this.verdict = verdict;
        }
    }

    private final WebhookVerifier verifier = new WebhookVerifier();

    /**
     * A webhook call for schedule {@code id}. An unknown id, a schedule without a webhook, and a bad signature all answer
     * the same way (verdict not OK, no run), so a caller cannot probe which schedules exist.
     */
    public WebhookResult webhook(String id, java.util.function.Function<String, String> header, byte[] body) {
        State st;
        synchronized (this) {
            st = states.get(id);
        }
        byte[] secret = st == null ? null : st.webhookSecret;
        boolean github = st != null && st.spec.triggers != null && st.spec.triggers.webhook != null && st.spec.triggers.webhook.github;
        // unknown ids still pay for one HMAC, against a throwaway key, so timing does not tell them apart
        byte[] key = secret != null ? secret : DUMMY_KEY;
        WebhookVerifier.Verdict v = verifier.verify(key, github, header, body, clock.millis() / 1000);
        if (secret == null && v == WebhookVerifier.Verdict.OK) v = WebhookVerifier.Verdict.BAD_SIGNATURE;
        if (v != WebhookVerifier.Verdict.OK) {
            log("webhook refused for " + (st == null ? "an unknown schedule" : "schedule " + id) + ": " + v);
            return new WebhookResult(null, v);
        }
        String delivery = header.apply(WebhookVerifier.H_GITHUB_DELIVERY);
        return new WebhookResult(fire(id, RunRecord.Trigger.WEBHOOK, "webhook" + (delivery != null ? " delivery " + clip(delivery, 80) : "")), v);
    }

    private static final byte[] DUMMY_KEY = randomKey();

    private static byte[] randomKey() {
        byte[] k = new byte[32];
        new java.security.SecureRandom().nextBytes(k);
        return k;
    }

    // ---- firing and running --------------------------------------------------------------------------------------------

    /**
     * Fires a schedule. Returns the history entry (QUEUED, or SKIPPED with the reason), or null for an unknown id.
     */
    public RunRecord fire(String id, RunRecord.Trigger trigger, String detail) {
        RunRecord r = new RunRecord();
        final State st;
        String skip = null;
        synchronized (this) {
            st = states.get(id);
            if (st == null) return null;
            r.id = Long.toString(clock.millis(), 36) + "-" + seq.incrementAndGet();
            r.scheduleId = id;
            r.trigger = trigger;
            r.detail = clip(clean(ScheduleRedactor.mask(detail)), MAX_MESSAGE);
            r.firedAt = clock.millis();
            r.links.put("reports", "/app/#/reports");
            r.links.put("history", "/app/#/schedules?run=" + r.id);
            if (!st.spec.enabled) skip = "schedule is disabled";
            else if (st.spec.overlap == ScheduleSpec.OverlapPolicy.SKIP && st.inFlight > 0) skip = "overlap: the previous run is still in flight (policy SKIP)";
            else if (st.spec.overlap == ScheduleSpec.OverlapPolicy.QUEUE && st.inFlight > 1) skip = "overlap: one run is already queued behind the running one (policy QUEUE)";
            if (skip != null) {
                r.status = RunRecord.Status.SKIPPED;
                r.message = skip;
            } else {
                st.inFlight++;
                r.status = RunRecord.Status.QUEUED;
            }
        }
        if (skip != null) {
            safePut(r);
            log("schedule " + id + ": " + trigger + " fire skipped: " + skip);
            return r.copy();
        }
        final RunRecord rec = r.copy();
        try {
            safePut(r);
            log("schedule " + id + ": " + trigger + " fire queued as run " + r.id);
            runs.execute(() -> run(st, rec));
        } catch (RuntimeException rejected) {
            synchronized (this) {
                st.inFlight--;
            }
            rec.status = RunRecord.Status.ERROR;
            rec.message = clip(clean(ScheduleRedactor.mask("could not start: " + rejected)), MAX_MESSAGE);
            safePut(rec);
            return rec.copy();
        }
        return r.copy();
    }

    /** History is a record, not a gate: a failing write is logged and never stops a run or unbalances the counts. */
    private void safePut(RunRecord r) {
        try {
            history.put(r);
        } catch (RuntimeException e) {
            log("could not record run " + r.id + ": " + e);
        }
    }

    private void run(State st, RunRecord r) {
        RunRecord previous = null;
        try {
            synchronized (this) {
                st.running = true;
            }
            r.status = RunRecord.Status.RUNNING;
            r.startedAt = clock.millis();
            safePut(r);
            RunLauncher.Outcome o;
            try {
                o = launcher.launch(st.spec, r.copy());
                if (o == null || o.status == null || !o.status.finished()) o = new RunLauncher.Outcome(RunRecord.Status.ERROR, "launcher returned no outcome");
            } catch (Throwable e) {
                o = new RunLauncher.Outcome(RunRecord.Status.ERROR, e.getMessage() != null ? e.getMessage() : e.toString());
            }
            r.endedAt = clock.millis();
            r.durationMs = r.endedAt - r.startedAt;
            r.status = o.status;
            r.message = o.message == null ? null : clip(clean(ScheduleRedactor.mask(o.message)), MAX_MESSAGE);
            try {
                previous = history.lastFinished(st.spec.id, r.id);
            } catch (RuntimeException e) {
                previous = null;
            }
            safePut(r);
        } finally {
            synchronized (this) {
                st.inFlight--;
                st.running = false;
            }
        }
        log("schedule " + st.spec.id + ": run " + r.id + " " + r.status + " in " + r.durationMs + " ms");
        for (RunListener l : listeners) {
            try {
                l.runFinished(r.copy(), previous);
            } catch (Throwable e) {
                log("run listener " + l.getClass().getName() + " failed: " + e);
            }
        }
    }

    // ---- views ---------------------------------------------------------------------------------------------------------

    public ScheduleHistory history() {
        return history;
    }

    public synchronized boolean has(String id) {
        return states.containsKey(id);
    }

    /** One row per schedule for the console; never includes a secret. */
    public synchronized List<Map<String, Object>> status() {
        List<Map<String, Object>> out = new ArrayList<>();
        ZonedDateTime nowUtc = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock.millis()), ZoneId.of("UTC"));
        for (State st : states.values()) {
            ScheduleSpec s = st.spec;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id);
            m.put("name", s.name);
            m.put("enabled", s.enabled);
            m.put("cron", s.cron);
            m.put("timezone", s.timezone);
            ZonedDateTime nf = st.nextFire;
            if (nf == null && st.cron != null && s.enabled) nf = st.cron.next(nowUtc.withZoneSameInstant(st.zone)).orElse(null);
            m.put("nextFire", nf == null || !s.enabled ? null : nf.toOffsetDateTime().toString());
            m.put("pluginType", s.pluginType);
            m.put("config", s.config);
            m.put("files", s.files);
            m.put("overlap", s.overlap.name());
            m.put("triggers", s.triggerKinds());
            if (st.triggerError != null) m.put("triggerError", st.triggerError);
            m.put("running", st.running);
            m.put("queued", st.inFlight - (st.running ? 1 : 0));
            List<RunRecord> last = history.list(s.id, 1);
            m.put("lastRun", last.isEmpty() ? null : last.get(0));
            out.add(m);
        }
        return Collections.unmodifiableList(out);
    }

    static String clip(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
