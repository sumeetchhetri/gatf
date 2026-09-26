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
import java.util.Collections;
import java.util.List;

/**
 * Δ170: the points of one load-test case at one moment. {@code phase} is {@code running} for the samples taken while
 * the engine runs and {@code final} for the summary taken when it ends. Immutable. Pure.
 */
public final class MetricSnapshot {

    public static final String RUNNING = "running", FINAL = "final";

    public final long timeMs;
    public final String phase;
    public final List<MetricPoint> points;

    public MetricSnapshot(long timeMs, String phase, List<MetricPoint> points) {
        this.timeMs = timeMs;
        this.phase = phase;
        this.points = Collections.unmodifiableList(new ArrayList<MetricPoint>(points == null ? List.of() : points));
    }

    public boolean isFinal() {
        return FINAL.equals(phase);
    }

    @Override
    public String toString() {
        return phase + "@" + timeMs + points;
    }
}
