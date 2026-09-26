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

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Δ170: the in-process side of the load-metric stream. A subscriber (the Δ195 live view, a test) receives every
 * snapshot of every load-engine case, including runs with no exporter configured: a subscriber alone turns sampling on.
 * Pure (no GATF types).
 */
public final class LoadMetricsBus {

    private static final CopyOnWriteArrayList<MetricsListener> LISTENERS = new CopyOnWriteArrayList<MetricsListener>();
    private static final AtomicLong LISTENER_ERRORS = new AtomicLong();

    private LoadMetricsBus() {}

    /** Adds {@code l}; closing the returned handle removes it. */
    public static AutoCloseable subscribe(MetricsListener l) {
        if (l == null) throw new IllegalArgumentException("listener");
        LISTENERS.add(l);
        return () -> LISTENERS.remove(l);
    }

    public static boolean hasListeners() {
        return !LISTENERS.isEmpty();
    }

    /** Listener exceptions swallowed since start (for tests and diagnostics). */
    public static long listenerErrors() {
        return LISTENER_ERRORS.get();
    }

    static void publish(MetricSnapshot s) {
        for (MetricsListener l : LISTENERS) {
            try {
                l.onSnapshot(s);
            } catch (Throwable t) {
                LISTENER_ERRORS.incrementAndGet();
            }
        }
    }
}
