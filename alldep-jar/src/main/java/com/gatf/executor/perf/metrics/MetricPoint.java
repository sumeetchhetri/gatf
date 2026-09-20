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

import java.util.Collections;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Δ170: one value of one metric at one time, with its tags. Three kinds, which every exporter can carry:
 * <ul>
 *   <li>{@code GAUGE}: a value now (rps, active users);</li>
 *   <li>{@code COUNTER}: a cumulative count since {@code startMs} (requests, errors);</li>
 *   <li>{@code SUMMARY}: latency quantiles plus count and sum (quantile 1.0 is the maximum).</li>
 * </ul>
 * Immutable. Pure.
 */
public final class MetricPoint {

    public enum Kind { GAUGE, COUNTER, SUMMARY }

    public final String name;
    public final String unit;
    public final Kind kind;
    /** GAUGE / COUNTER value (a counter's is a whole number). */
    public final double value;
    public final SortedMap<String, String> tags;
    public final long timeMs;
    public final long startMs;
    /** SUMMARY only. */
    public final long count;
    public final double sum;
    public final double[] quantiles;
    public final double[] quantileValues;

    private MetricPoint(String name, String unit, Kind kind, double value, Map<String, String> tags, long timeMs, long startMs,
            long count, double sum, double[] q, double[] qv) {
        this.name = name;
        this.unit = unit;
        this.kind = kind;
        this.value = value;
        this.tags = Collections.unmodifiableSortedMap(new TreeMap<String, String>(tags == null ? Map.of() : tags));
        this.timeMs = timeMs;
        this.startMs = startMs;
        this.count = count;
        this.sum = sum;
        this.quantiles = q == null ? new double[0] : q.clone();
        this.quantileValues = qv == null ? new double[0] : qv.clone();
    }

    public static MetricPoint gauge(String name, String unit, double value, Map<String, String> tags, long timeMs) {
        return new MetricPoint(name, unit, Kind.GAUGE, value, tags, timeMs, timeMs, 0, 0, null, null);
    }

    public static MetricPoint counter(String name, String unit, long value, Map<String, String> tags, long timeMs, long startMs) {
        return new MetricPoint(name, unit, Kind.COUNTER, value, tags, timeMs, startMs, 0, 0, null, null);
    }

    public static MetricPoint summary(String name, String unit, long count, double sum, double[] quantiles, double[] values,
            Map<String, String> tags, long timeMs, long startMs) {
        if (quantiles == null || values == null || quantiles.length != values.length) throw new IllegalArgumentException("quantiles/values");
        return new MetricPoint(name, unit, Kind.SUMMARY, Double.NaN, tags, timeMs, startMs, count, sum, quantiles, values);
    }

    @Override
    public String toString() {
        return name + tags + "@" + timeMs + "=" + (kind == Kind.SUMMARY ? "summary(" + count + ")" : String.valueOf(value));
    }
}
