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
package com.gatf.selenium.trace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ243a: the trace work a console run (playTest, Watch) leaves for after its result: encoding the screencast to
 * {@code video.mp4} and adding it to the trace bundle ({@link TraceRecorder#finishVideo}). Jobs run one at a time on
 * a daemon thread, in the order runs end. While a job is pending, the run's report page data ({@code .data.json})
 * carries {@code pendingAssets: true}; it turns false when the bundle is complete, so the UI knows to fetch it again.
 */
public final class TraceFinisher {

    private TraceFinisher() {
    }

    private static final ObjectMapper OM = new ObjectMapper();
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gatf-trace-finisher");
        t.setDaemon(true);
        return t;
    });

    /** Pending bundles (absolute zip path) → the report data files to update when each is done. */
    private static final Map<String, java.util.List<Path>> PENDING = new HashMap<String, java.util.List<Path>>();
    /** Jobs still to run per bundle (guarded by PENDING). */
    private static final Map<String, Integer> JOBS = new HashMap<String, Integer>();

    static {
        // A JVM that exits with work still queued (Ctrl+C, server stop) would leave pendingAssets: true for ever;
        // the bundle keeps its frames-less form, so the report must stop waiting for it.
        Runtime.getRuntime().addShutdownHook(new Thread(TraceFinisher::abandonAll, "gatf-trace-finisher-stop"));
    }

    /** Drops all pending work and sets {@code pendingAssets: false} on every report waiting for it; returns the count. */
    static int abandonAll() {
        java.util.List<Path> reports = new java.util.ArrayList<Path>();
        synchronized (PENDING) {
            for (java.util.List<Path> l : PENDING.values()) reports.addAll(l);
            PENDING.clear();
            JOBS.clear();
        }
        for (Path p : reports) mark(p, false);
        return reports.size();
    }

    private static String key(Path zip) {
        return zip.toAbsolutePath().normalize().toString();
    }

    /** Runs {@code job} (the deferred part of {@code zip}) in the background. */
    public static void submit(Path zip, Runnable job) {
        if (zip == null || job == null) return;
        final String k = key(zip);
        synchronized (PENDING) {
            // a second job for the same bundle (a reused name) adds to the first: the reports wait for both
            PENDING.computeIfAbsent(k, x -> new java.util.ArrayList<Path>());
            JOBS.merge(k, 1, Integer::sum);
        }
        POOL.execute(() -> {
            try {
                job.run();
            } catch (RuntimeException e) {
                System.err.println("[gatf-trace] background trace work failed: " + e);
            } finally {
                synchronized (PENDING) {
                    Integer left = JOBS.merge(k, -1, Integer::sum);
                    if (left == null || left <= 0) {
                        JOBS.remove(k);
                        // fix1: mark the reports before the bundle leaves PENDING, so "idle" (awaitIdle, pending())
                        // never shows while a report still says pendingAssets: true
                        java.util.List<Path> reports = PENDING.get(k);
                        if (reports != null) for (Path p : reports) mark(p, false);
                        PENDING.remove(k);
                    }
                }
            }
        });
    }

    /**
     * {@code sidecar} (a report's {@code .data.json}) shows the bundle {@code zip}: it gets {@code pendingAssets: true}
     * while the bundle is still being completed, and false when it is. A bundle with no pending work is left alone.
     */
    public static void attachReport(Path zip, Path sidecar) {
        if (zip == null || sidecar == null) return;
        synchronized (PENDING) {
            java.util.List<Path> l = PENDING.get(key(zip));
            if (l == null) return;   // done already (or never deferred): nothing to show
            l.add(sidecar);
            mark(sidecar, true);
        }
    }

    /** Whether {@code zip} still has background work. */
    public static boolean pending(Path zip) {
        synchronized (PENDING) {
            return zip != null && PENDING.containsKey(key(zip));
        }
    }

    /** Waits until no background work is left, at most {@code ms}; true when idle. For tests and a graceful stop. */
    public static boolean awaitIdle(long ms) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms);
        while (true) {
            synchronized (PENDING) {
                if (PENDING.isEmpty()) return true;
            }
            if (System.nanoTime() > end) return false;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** Sets {@code pendingAssets} in a report data file (a JSON object); a missing or unreadable file is left alone. */
    static void mark(Path sidecar, boolean pending) {
        try {
            if (!Files.isRegularFile(sidecar)) return;
            @SuppressWarnings("unchecked")
            Map<String, Object> m = OM.readValue(sidecar.toFile(), LinkedHashMap.class);
            m.put("pendingAssets", pending);
            Path tmp = sidecar.resolveSibling(sidecar.getFileName() + ".part");
            OM.writeValue(tmp.toFile(), m);
            Files.move(tmp, sidecar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            // a report without the flag still works: the UI then refreshes on its own timer
        }
    }
}
