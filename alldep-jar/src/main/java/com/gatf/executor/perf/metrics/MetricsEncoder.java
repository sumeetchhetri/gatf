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

import java.util.List;
import java.util.Map;

/** Δ170: turns a batch of snapshots into one push body for a wire protocol. Pure. */
public interface MetricsEncoder {

    /** {@code otlp}, {@code prometheus} or {@code influx}. */
    String type();

    /** Headers the protocol needs (content type, encoding, version). */
    Map<String, String> headers();

    /** The body, or {@code null} when there is nothing to send. */
    byte[] encode(List<MetricSnapshot> batch);
}
