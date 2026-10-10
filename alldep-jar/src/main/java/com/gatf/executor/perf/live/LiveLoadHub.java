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
package com.gatf.executor.perf.live;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.gatf.executor.perf.metrics.LoadMetricsBus;
import com.gatf.executor.perf.metrics.MetricSnapshot;
import com.gatf.executor.perf.metrics.MetricsListener;

/**
 * Δ195: the server side of the live load view. It is a Δ170 {@link LoadMetricsBus} subscriber (the only metrics path)
 * that keeps the last {@code capacity} frames ({@link LiveLoadFrames}) in a ring with increasing sequence numbers, so a
 * client that reconnects ({@code Last-Event-ID}) gets what it missed.
 * <p>
 * It subscribes only while a live-view client is attached ({@link #attach}) and for {@code lingerMs} after the last one
 * leaves (an EventSource reconnect must not switch sampling off between two cases). With no client, no listener is
 * registered and load runs behave exactly as before (Δ170 samples only with a listener or an exporter). Sampling only
 * starts for a case that begins while subscribed: open the view before starting the run.
 * <p>
 * Pure: no Grizzly, no GATF core types. Thread-safe.
 */
public final class LiveLoadHub {

    /** Frames kept for reconnects. */
    public static final int DEFAULT_CAPACITY = 2000;
    /** How long the subscription outlives the last client. */
    public static final long DEFAULT_LINGER_MS = 60_000L;

    private static final LiveLoadHub SHARED = new LiveLoadHub(DEFAULT_CAPACITY, DEFAULT_LINGER_MS);

    /** The process-wide hub the {@code /loadlive} endpoint uses. */
    public static LiveLoadHub shared() {
        return SHARED;
    }

    private final int capacity;
    private final long lingerMs;
    private final ArrayDeque<Map<String, Object>> ring = new ArrayDeque<Map<String, Object>>();
    private final MetricsListener listener = this::onSnapshot;
    private long seq;
    private int clients;
    private AutoCloseable subscription;
    private ScheduledExecutorService timer;
    private ScheduledFuture<?> pendingUnsubscribe;
    private long skipped;

    public LiveLoadHub(int capacity, long lingerMs) {
        this.capacity = Math.max(1, capacity);
        this.lingerMs = Math.max(0, lingerMs);
    }

    /** A live-view client; closing it (once) detaches. */
    public final class Client implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();

        private Client() {}

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) detach();
        }
    }

    /** Attaches a client and makes sure the hub is subscribed. */
    public synchronized Client attach() {
        clients++;
        if (pendingUnsubscribe != null) {
            pendingUnsubscribe.cancel(false);
            pendingUnsubscribe = null;
        }
        if (subscription == null) subscription = LoadMetricsBus.subscribe(listener);
        return new Client();
    }

    private synchronized void detach() {
        clients = Math.max(0, clients - 1);
        if (clients > 0 || subscription == null) return;
        if (lingerMs == 0) {
            unsubscribe();
            return;
        }
        if (timer == null) {
            timer = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gatf-loadlive-linger");
                t.setDaemon(true);
                return t;
            });
        }
        if (pendingUnsubscribe != null) pendingUnsubscribe.cancel(false);
        pendingUnsubscribe = timer.schedule(this::lingerExpired, lingerMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Drops the bus subscription now, without waiting out the linger (server shutdown, tests). Clients still attached
     * re-subscribe on their next {@link #attach()}. Wave-2 merge: the shared hub's linger kept a listener on
     * {@link LoadMetricsBus} after GatfLoadLiveHandlerTest, so a later test in the same JVM saw metrics as active.
     */
    public synchronized void unsubscribeNow() {
        if (pendingUnsubscribe != null) {
            pendingUnsubscribe.cancel(false);
            pendingUnsubscribe = null;
        }
        unsubscribe();
    }

    private synchronized void lingerExpired() {
        pendingUnsubscribe = null;
        if (clients == 0) unsubscribe();
    }

    private void unsubscribe() {
        try {
            if (subscription != null) subscription.close();
        } catch (Exception e) {
            // LoadMetricsBus handles never throw; nothing to undo
        }
        subscription = null;
    }

    public synchronized int clients() {
        return clients;
    }

    /** True while a {@link LoadMetricsBus} listener of this hub is registered. */
    public synchronized boolean subscribed() {
        return subscription != null;
    }

    /** The sequence number of the newest frame (0 before the first). */
    public synchronized long lastSeq() {
        return seq;
    }

    /** Snapshots that made no frame (no case points). For tests and diagnostics. */
    public synchronized long skipped() {
        return skipped;
    }

    /** The bus callback: one frame per snapshot. Runs on the Δ170 listener thread, never on the run thread. */
    void onSnapshot(MetricSnapshot s) {
        synchronized (this) {
            Map<String, Object> f = LiveLoadFrames.frame(seq + 1, s);
            if (f == null) {
                skipped++;
                return;
            }
            seq++;
            ring.addLast(f);
            while (ring.size() > capacity) ring.removeFirst();
            notifyAll();
        }
    }

    /** Frames newer than {@code after}, oldest first (those that fell out of the ring are gone). */
    public synchronized List<Map<String, Object>> since(long after) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> f : ring) if (((Long) f.get("seq")) > after) out.add(f);
        return out;
    }

    /** As {@link #since}, waiting up to {@code timeoutMs} for a newer frame; empty on timeout. */
    public synchronized List<Map<String, Object>> await(long after, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeoutMs));
        while (seq <= after) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0) break;
            wait(left);
        }
        return since(after);
    }

    /** Drops every frame (tests). The sequence keeps counting, so a reconnect never sees a number twice. */
    public synchronized void clear() {
        ring.clear();
    }
}
