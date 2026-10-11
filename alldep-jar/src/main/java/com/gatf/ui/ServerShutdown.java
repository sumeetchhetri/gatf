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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.glassfish.grizzly.http.server.HttpServer;

/**
 * Δ204: a graceful stop for the GATF server. Removing {@code gatf.ctrl} used to end the control loop and leave the
 * listener and the schedule service running, and SIGTERM (Ctrl-C, {@code docker stop}) cut in-flight requests off.
 * Both now stop the schedules first (no new scheduled runs; a scheduled run in progress is interrupted, as
 * {@code ScheduleService.stop} always did), then let the listener finish in-flight requests for up to
 * {@code -Dgatf.ui.shutdownGraceSeconds} (default 10) before closing it. An open debug event stream never ends on
 * its own, so with one open the stop takes the whole grace period.
 */
public final class ServerShutdown {

    static final String GRACE_PROP = "gatf.ui.shutdownGraceSeconds";

    private ServerShutdown() {}

    /** An idempotent stop for {@code server} and {@code schedules} (either may be null). */
    public static Runnable stopper(HttpServer server, com.gatf.schedule.ScheduleService schedules) {
        AtomicBoolean done = new AtomicBoolean();
        return () -> {
            if (!done.compareAndSet(false, true)) return;
            if (schedules != null) {
                try { schedules.stop(); } catch (RuntimeException e) { /* best effort */ }
            }
            if (server != null && server.isStarted()) {
                long grace = Math.max(0L, Long.getLong(GRACE_PROP, 10L));
                try {
                    server.shutdown(grace, TimeUnit.SECONDS).get(grace + 5, TimeUnit.SECONDS);
                    server.shutdownNow();   // in-flight requests are done: release the transport and mark it stopped
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    server.shutdownNow();
                } catch (Exception e) {
                    server.shutdownNow();
                }
            }
        };
    }

    /** {@link #stopper}, also registered as a JVM shutdown hook. Run it when the control loop ends. */
    public static Runnable install(HttpServer server, com.gatf.schedule.ScheduleService schedules) {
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
