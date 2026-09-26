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
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ197: wires the {@link Scheduler} into the {@code gatf ui} server. Opt-in: nothing runs unless
 * {@value #FILE} exists in the server root. The run history goes to {@value #HISTORY_FILE} beside it.
 *
 * <p>Threads (all daemon): one ticker (cron and file drops, every second), one git poller (every 5 s; each ref keeps its
 * own interval), and one run worker, so scheduled runs execute one at a time. {@link RunListener}s found with
 * {@link ServiceLoader} are registered at start.
 */
public final class ScheduleService {

    public static final String FILE = "gatf-schedules.json";
    public static final String HISTORY_FILE = "gatf-schedules-history.jsonl";

    /** The schedules file: {@code {"historyKeep": 200, "schedules": [ ... ]}}. */
    public static class SchedulesFile {
        /** How many history entries to keep (all schedules together). */
        public int historyKeep = 200;
        public List<ScheduleSpec> schedules = new ArrayList<>();
    }

    private final File file;
    private final Scheduler scheduler;
    private final String loadError;
    private final List<ExecutorService> threads = new ArrayList<>();

    private ScheduleService(File file, Scheduler scheduler, String loadError) {
        this.file = file;
        this.scheduler = scheduler;
        this.loadError = loadError;
    }

    /** Parses and validates a schedules file; throws with every problem listed. */
    public static SchedulesFile read(File f) throws IOException {
        ObjectMapper om = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        SchedulesFile sf;
        try {
            sf = om.readValue(f, SchedulesFile.class);
        } catch (IOException e) {
            throw new IOException(f.getName() + ": " + firstLine(e.getMessage()));
        }
        if (sf == null || sf.schedules == null) throw new IOException(f.getName() + ": no \"schedules\" array");
        List<String> p = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (ScheduleSpec s : sf.schedules) {
            if (s == null) {
                p.add("a schedule entry is null");
                continue;
            }
            p.addAll(s.problems());
            if (s.id != null && !ids.add(s.id)) p.add("duplicate schedule id `" + s.id + "`");
        }
        if (!p.isEmpty()) throw new IOException(f.getName() + ": " + String.join("; ", p));
        return sf;
    }

    /**
     * Starts the service for a server root. Never throws: a missing file gives a disabled service, a bad one a disabled
     * service carrying the error (shown by {@code GET /schedules} and logged).
     */
    public static ScheduleService start(File root, RunLauncher launcher, Consumer<String> log) {
        return start(root, launcher, log, Clock.systemUTC());
    }

    /** As above with a given clock (tests use an offset clock to reach a cron slot quickly on the real threads). */
    static ScheduleService start(File root, RunLauncher launcher, Consumer<String> log, Clock clock) {
        File f = new File(root, FILE);
        if (!f.isFile()) return new ScheduleService(f, null, null);
        SchedulesFile sf;
        try {
            sf = read(f);
        } catch (IOException e) {
            String m = ScheduleRedactor.mask(e.getMessage());
            log.accept("[schedules] not started: " + m);
            return new ScheduleService(f, null, m);
        }
        ExecutorService worker = Executors.newSingleThreadExecutor(daemon("gatf-schedule-run"));
        Scheduler s;
        try {
            s = new Scheduler(sf.schedules, root, clock, launcher, new ScheduleHistory(new File(root, HISTORY_FILE), sf.historyKeep),
                    worker, GitRefPoller::gitLsRemote, System.getenv()::get, log);
        } catch (RuntimeException e) {
            worker.shutdownNow();
            String m = ScheduleRedactor.mask(e.getMessage());
            log.accept("[schedules] not started: " + m);
            return new ScheduleService(f, null, m);
        }
        for (RunListener l : ServiceLoader.load(RunListener.class)) s.addListener(l);
        ScheduleService svc = new ScheduleService(f, s, null);
        svc.threads.add(worker);
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(daemon("gatf-schedule-tick"));
        ticker.scheduleWithFixedDelay(guard(s::tick, log), 1, 1, TimeUnit.SECONDS);
        ScheduledExecutorService git = Executors.newSingleThreadScheduledExecutor(daemon("gatf-schedule-git"));
        git.scheduleWithFixedDelay(guard(s::pollGitRefs, log), 2, 5, TimeUnit.SECONDS);
        svc.threads.add(ticker);
        svc.threads.add(git);
        log.accept("[schedules] started " + sf.schedules.size() + " schedule(s) from " + f.getName());
        return svc;
    }

    private static Runnable guard(Runnable r, Consumer<String> log) {
        return () -> {
            try {
                r.run();
            } catch (Throwable e) {
                log.accept("[schedules] " + ScheduleRedactor.mask(String.valueOf(e)));   // never let one bad tick stop the timer
            }
        };
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    private static String firstLine(String s) {
        if (s == null) return "unreadable";
        int n = s.indexOf('\n');
        return n < 0 ? s : s.substring(0, n);
    }

    /** True when schedules are loaded and running. */
    public boolean enabled() {
        return scheduler != null;
    }

    public Scheduler scheduler() {
        return scheduler;
    }

    public String fileName() {
        return file.getName();
    }

    public String loadError() {
        return loadError;
    }

    public void stop() {
        for (ExecutorService e : threads) e.shutdownNow();
    }
}
