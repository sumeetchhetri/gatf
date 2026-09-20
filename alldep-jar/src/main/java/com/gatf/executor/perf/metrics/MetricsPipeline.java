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
package com.gatf.executor.perf.metrics;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Δ170: moves snapshots from the run thread to the exporters without ever blocking or failing the run.
 * <ul>
 *   <li>{@link #offer} never blocks: a full queue refuses the snapshot and counts it ({@link #dropped});</li>
 *   <li>one daemon worker per case takes snapshots and pushes the batch to every exporter each {@code intervalMs}
 *       (and on close); each push, response body included, is bounded by {@code timeoutMs} (see
 *       {@link MetricsTransport#JDK}); when exporters fall behind, the oldest pending snapshot is dropped and counted;</li>
 *   <li>every {@code intervalMs} the worker also takes a progress sample from {@code ticker};</li>
 *   <li>{@link LoadMetricsBus} listeners are fed by a second daemon thread through their own bounded queue, so a slow
 *       or stuck listener never delays an exporter (its drops are counted too);</li>
 *   <li>an exporter error (status outside 2xx, timeout, exception, even an {@code Error}) is counted and logged
 *       (first, then every 20th), never thrown;</li>
 *   <li>{@link #close} hands the worker a reserved queue slot, so the final snapshot is never dropped; the snapshot is
 *       built after the queue is drained (so its drop count is complete), and close waits at most {@code flushWaitMs}.</li>
 * </ul>
 */
public final class MetricsPipeline {

    private final List<MetricsExporter> exporters;
    private final MetricsTransport transport;
    private final long intervalMs;
    private final int timeoutMs;
    private final Supplier<MetricSnapshot> ticker;
    private final LongSupplier clock;
    private final Consumer<String> log;
    private final ArrayBlockingQueue<MetricSnapshot> queue;
    private final ArrayBlockingQueue<MetricSnapshot> listenerQueue;
    private final AtomicLong dropped = new AtomicLong(), listenerDropped = new AtomicLong();
    private final List<MetricSnapshot> pending = new ArrayList<MetricSnapshot>();
    private final int pendingCap;
    private final Thread worker;
    private volatile Thread dispatcher;
    private volatile Supplier<MetricSnapshot> last;
    private boolean closed;
    private volatile boolean finished;

    /** The marker that tells the worker to finish; the real final snapshot comes from {@link #last}. */
    private static final MetricSnapshot END = new MetricSnapshot(0, MetricSnapshot.FINAL, List.of());
    /** Tells the listener thread to stop (after the final snapshot, or when the worker dies). Never published. */
    private static final MetricSnapshot LISTENERS_END = new MetricSnapshot(0, MetricSnapshot.FINAL, List.of());

    public MetricsPipeline(List<MetricsExporter> exporters, MetricsTransport transport, int capacity, long intervalMs, int timeoutMs,
            Supplier<MetricSnapshot> ticker, LongSupplier clock, Consumer<String> log) {
        this.exporters = new ArrayList<MetricsExporter>(exporters);
        this.transport = transport;
        this.intervalMs = Math.max(1, intervalMs);
        this.timeoutMs = timeoutMs;
        this.ticker = ticker;
        this.clock = clock;
        this.log = log;
        this.queue = new ArrayBlockingQueue<MetricSnapshot>(Math.max(1, capacity) + 1);   // +1: the end marker's slot
        this.listenerQueue = new ArrayBlockingQueue<MetricSnapshot>(Math.max(1, capacity) + 2);   // +2: final + end
        this.pendingCap = Math.max(1, capacity);
        this.worker = new Thread(this::loop, "gatf-load-metrics");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /** Queues {@code s}; false (and counted) when the queue is full or the pipeline closed. Never blocks. */
    public synchronized boolean offer(MetricSnapshot s) {
        if (closed || s == null || queue.remainingCapacity() <= 1 || !queue.offer(s)) {
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    /** Snapshots the exporters lost (queue full, or exporters behind). Exported as {@code gatf_load_metrics_dropped_total}. */
    public long dropped() {
        return dropped.get();
    }

    /** Snapshots in-process listeners lost because they were too slow. Not mixed into {@link #dropped}. */
    public long listenerDropped() {
        return listenerDropped.get();
    }

    public List<MetricsExporter> exporters() {
        return exporters;
    }

    /** As {@link #closeWith(Supplier, long)} with a ready-made final snapshot. */
    public boolean close(MetricSnapshot finalSnapshot, long flushWaitMs) {
        return closeWith(() -> finalSnapshot, flushWaitMs);
    }

    /**
     * Ends the pipeline: the worker drains the queue, then builds the final snapshot with {@code finalSnapshot} (so a
     * drop count read inside it is complete), delivers it (listeners, then one final push) and stops. Waits at most
     * {@code flushWaitMs}; true when the worker finished in time.
     */
    public boolean closeWith(Supplier<MetricSnapshot> finalSnapshot, long flushWaitMs) {
        synchronized (this) {
            if (closed) return finished;
            closed = true;
            last = finalSnapshot;
            queue.offer(END);   // the reserved slot: never refused
        }
        try {
            worker.join(Math.max(1, flushWaitMs));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!finished) log.accept("load metrics: the final push did not finish within " + flushWaitMs + " ms; it continues in the background");
        return finished;
    }

    private void loop() {
        long nextTick = clock.getAsLong() + intervalMs;
        try {
            while (true) {
                long wait = Math.max(0, nextTick - clock.getAsLong());
                MetricSnapshot s = queue.poll(Math.min(wait, intervalMs), TimeUnit.MILLISECONDS);
                if (s == END) {
                    List<MetricSnapshot> rest = new ArrayList<MetricSnapshot>();
                    queue.drainTo(rest);
                    for (MetricSnapshot r : rest) take(r);
                    MetricSnapshot fin = null;
                    try {
                        fin = last == null ? null : last.get();
                    } catch (Throwable t) {
                        log.accept("load metrics: final snapshot skipped: " + MetricLabels.mask(String.valueOf(t)));
                    }
                    take(fin == null ? new MetricSnapshot(clock.getAsLong(), MetricSnapshot.FINAL, List.of()) : fin, true);
                    push();
                    return;
                }
                if (s != null) take(s);
                if (clock.getAsLong() >= nextTick) {
                    if (ticker != null) {
                        try {
                            MetricSnapshot t = ticker.get();
                            if (t != null) take(t);
                        } catch (Throwable e) {
                            // a sampling error never stops the stream
                        }
                    }
                    push();
                    nextTick = clock.getAsLong() + intervalMs;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            log.accept("load metrics: worker stopped: " + MetricLabels.mask(String.valueOf(t)));
        } finally {
            if (dispatcher != null && !listenerQueue.contains(LISTENERS_END)) {   // the worker died early: never leak the listener thread
                if (!listenerQueue.offer(LISTENERS_END)) {
                    listenerQueue.clear();
                    listenerQueue.offer(LISTENERS_END);
                }
            }
            finished = true;
        }
    }

    private void take(MetricSnapshot s) {
        take(s, false);
    }

    private void take(MetricSnapshot s, boolean isLast) {
        toListeners(s, isLast);
        if (exporters.isEmpty()) return;
        if (!isLast && pending.size() >= pendingCap) {   // the final snapshot has its own slot: no drop after its count
            pending.remove(0);   // exporters far behind: keep the newest, count the oldest as dropped
            dropped.incrementAndGet();
        }
        pending.add(s);
    }

    /** Hands {@code s} to the listener thread (started on first use). Never blocks the worker. */
    private void toListeners(MetricSnapshot s, boolean isLast) {
        if (!LoadMetricsBus.hasListeners() && dispatcher == null) return;
        if (dispatcher == null) {
            Thread d = new Thread(this::dispatch, "gatf-load-metrics-listeners");
            d.setDaemon(true);
            dispatcher = d;
            d.start();
        }
        if (isLast) {
            List<MetricSnapshot> stale = new ArrayList<MetricSnapshot>();
            listenerQueue.drainTo(stale);   // a stuck listener: the newest (final) snapshot matters most
            listenerDropped.addAndGet(stale.size());
            listenerQueue.offer(s);
            listenerQueue.offer(LISTENERS_END);
        } else if (listenerQueue.remainingCapacity() <= 2 || !listenerQueue.offer(s)) {   // 2 slots kept: final + end
            listenerDropped.incrementAndGet();
        }
    }

    private void dispatch() {
        try {
            while (true) {
                MetricSnapshot s = listenerQueue.take();
                if (s == LISTENERS_END) return;
                LoadMetricsBus.publish(s);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void push() {
        if (pending.isEmpty() || exporters.isEmpty()) return;
        List<MetricSnapshot> batch = new ArrayList<MetricSnapshot>(pending);
        pending.clear();
        for (MetricsExporter e : exporters) {
            String why = null;
            try {
                byte[] body = e.encoder.encode(batch);
                if (body == null) continue;
                int status = transport.post(e.url, e.headers(), body, timeoutMs);
                if (status >= 200 && status < 300) {
                    e.sent.incrementAndGet();
                    for (MetricSnapshot s : batch) e.points.addAndGet(s.points.size());
                } else {
                    why = "HTTP " + status;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                why = "interrupted";
            } catch (Throwable t) {
                why = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
            }
            if (why != null) {
                long n = e.failed.incrementAndGet();
                if (n == 1 || n % 20 == 0) {
                    log.accept(MetricLabels.mask("load metrics: push to " + e.name + " (" + e.where() + ") failed ("
                            + noQuery(why) + "), " + n + " failure(s) so far; the run continues"));
                }
            }
        }
    }

    /** An exception message may echo a URL: drop every query string (tokens travel there). */
    static String noQuery(String s) {
        return s == null ? null : s.replaceAll("\\?[^\\s\"'<>]*", "?...");
    }
}
