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

import java.util.concurrent.atomic.AtomicBoolean;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.ui.http.GatfHttpServer;

/**
 * Δ204: a graceful stop for the GATF server. Removing {@code gatf.ctrl} used to end the control loop and leave the
 * listener and the schedule service running, and SIGTERM (Ctrl-C, {@code docker stop}) cut in-flight requests off.
 * Both now stop the schedules first (no new scheduled runs; a scheduled run in progress is interrupted, as
 * {@code ScheduleService.stop} always did), then let the listener finish in-flight requests for up to
 * {@code -Dgatf.ui.shutdownGraceSeconds} (default 10) before closing it. Δ243a: before both, every live run is told
 * to stop and un-paused, so a script paused in a request thread ends at once. An open debug event stream never ends on
 * its own, so with one open the stop takes the whole grace period.
 */
public final class ServerShutdown {

    static final String GRACE_PROP = "gatf.ui.shutdownGraceSeconds";

    private ServerShutdown() {}

    /** An idempotent stop for {@code server} and {@code schedules} (either may be null). */
    public static Runnable stopper(GatfHttpServer server, com.gatf.schedule.ScheduleService schedules) {
        return stopper(server, schedules, AcceptanceTestContext::stopAllLive);
    }

    /**
     * Δ243a: {@link #stopper(GatfHttpServer, com.gatf.schedule.ScheduleService)} that first runs {@code stopRuns} (every
     * live run is told to stop and un-paused), so a script paused in a request thread ends within the grace period
     * instead of keeping the server waiting for it ({@code Couldn't stop Thread[gatf-http-…]}).
     */
    static Runnable stopper(GatfHttpServer server, com.gatf.schedule.ScheduleService schedules, Runnable stopRuns) {
        AtomicBoolean done = new AtomicBoolean();
        return () -> {
            if (!done.compareAndSet(false, true)) return;
            if (stopRuns != null) {
                try { stopRuns.run(); } catch (RuntimeException e) { /* best effort */ }
            }
            if (schedules != null) {
                try { schedules.stop(); } catch (RuntimeException e) { /* best effort */ }
            }
            if (server != null && server.isStarted()) {
                long grace = Math.max(0L, Long.getLong(GRACE_PROP, 10L));
                try {
                    server.shutdown(grace * 1000L);   // Δ220: stop accepting, let in-flight requests finish, then close
                } catch (RuntimeException e) {
                    server.shutdownNow();
                }
            }
        };
    }

    /** {@link #stopper}, also registered as a JVM shutdown hook. Run it when the control loop ends. */
    public static Runnable install(GatfHttpServer server, com.gatf.schedule.ScheduleService schedules) {
        Runnable stop = stopper(server, schedules);
        Thread hook = new Thread(stop, "gatf-server-stop");
        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException e) {
            // the JVM is already shutting down
        }
        return () -> {
            stop.run();
            if (Thread.currentThread() != hook) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);   // a JVM that starts the server again keeps no stale hook
                } catch (IllegalStateException e) {
                    // the JVM is shutting down: the hook runs (a no-op now) and goes with it
                }
            }
        };
    }
}
