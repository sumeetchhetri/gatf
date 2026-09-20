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

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

/**
 * Δ170: the opt-in {@code <loadMetrics>} block of the executor config. While a load-engine test case
 * ({@code perfConfig}) runs, GATF pushes its metrics (requests, throughput, latency percentiles, errors, active users)
 * to each listed exporter: OTLP over HTTP/JSON, Prometheus remote-write, or InfluxDB line protocol. Absent (the
 * default), or with no exporters, nothing is pushed and nothing behaves differently. A failing or slow exporter never
 * fails the run: pushes go through a bounded queue, and what does not fit is dropped and counted.
 */
@JacksonXmlRootElement(localName = "loadMetrics")
@JsonAutoDetect(getterVisibility = Visibility.NONE, fieldVisibility = Visibility.ANY, isGetterVisibility = Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class LoadMetricsConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Set to {@code false} to keep the block but push nothing. Default {@code true} when the block is present. */
    private Boolean enabled;

    /** Push interval in milliseconds (default {@code 5000}, minimum {@code 250}). Progress is sampled at the same interval. */
    private Integer intervalMs;

    /** Per-request timeout of a push in milliseconds (default {@code 2000}). */
    private Integer timeoutMs;

    /** Snapshots queued for the exporters before new ones are dropped and counted (default {@code 256}). */
    private Integer queueCapacity;

    /** The {@code run} tag on every metric. Default: the environment variable {@code GATF_RUN_ID}, else an id made once per process. */
    private String runId;

    /** Extra tags added to every metric. Never put a secret here: tag values are sent in clear text. */
    private Map<String, String> tags = new LinkedHashMap<String, String>();

    /** Where to push. Each entry is a {@code LoadMetricsExporterConfig}. */
    private LoadMetricsExporterConfig[] exporters;

    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public Integer getIntervalMs() { return intervalMs; }
    public void setIntervalMs(Integer intervalMs) { this.intervalMs = intervalMs; }
    public Integer getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(Integer timeoutMs) { this.timeoutMs = timeoutMs; }
    public Integer getQueueCapacity() { return queueCapacity; }
    public void setQueueCapacity(Integer queueCapacity) { this.queueCapacity = queueCapacity; }
    public String getRunId() { return runId; }
    public void setRunId(String runId) { this.runId = runId; }
    public Map<String, String> getTags() { return tags; }
    public void setTags(Map<String, String> tags) { this.tags = tags; }
    public LoadMetricsExporterConfig[] getExporters() { return exporters; }
    public void setExporters(LoadMetricsExporterConfig[] exporters) { this.exporters = exporters; }

    /** On: the block is present, not disabled, and lists at least one exporter. */
    public boolean active() {
        return !Boolean.FALSE.equals(enabled) && exporters != null && exporters.length > 0;
    }

    public long intervalOrDefault() {
        return intervalMs == null ? 5000L : Math.max(250L, intervalMs.longValue());
    }

    public int timeoutOrDefault() {
        return timeoutMs == null || timeoutMs <= 0 ? 2000 : timeoutMs.intValue();
    }

    public int queueOrDefault() {
        return queueCapacity == null || queueCapacity <= 0 ? 256 : Math.min(100_000, queueCapacity.intValue());
    }
}
