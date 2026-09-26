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

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Δ170: the live load-metric stream of one load-engine case. {@link #begin} returns a {@link Session}: a no-op unless
 * {@code <loadMetrics>} is active or a {@link LoadMetricsBus} listener is subscribed (so nothing changes for existing
 * configs). While the engine runs, the session samples progress every interval; {@link Session#end} adds the final
 * summary points, pushes them and records the push stats in the first result map ({@code metrics_export}).
 * Neither call throws, whatever the exporters do. Pure: no GATF core types ({@link LoadMetricsHook} adapts those).
 */
public final class LoadMetrics {

    private static volatile String processRunId;

    private LoadMetrics() {}

    /** What the session needs to know about the case. */
    public static final class Case {
        public String scenario, method, url, tool;
        public int users, targetRps;
    }

    public static Session begin(LoadMetricsConfig cfg, Case c, MetricsTransport transport, LongSupplier clock, Function<String, String> env,
            Consumer<String> log) {
        try {
            boolean exporting = cfg != null && cfg.active();
            if (!exporting && !LoadMetricsBus.hasListeners()) return Session.NOOP;
            List<String> problems = new ArrayList<String>();
            List<MetricsExporter> exporters = new ArrayList<MetricsExporter>();
            if (exporting) {
                java.util.Set<String> names = new java.util.HashSet<String>();
                for (LoadMetricsExporterConfig ec : cfg.getExporters()) {
                    MetricsExporter e = MetricsExporter.of(ec, env, problems);
                    if (e == null) continue;
                    String base = e.name;
                    for (int n = 2; !names.add(e.name); n++) e = e.renamed(base + "-" + n);
                    exporters.add(e);
                }
            }
            for (String p : problems) log.accept(MetricLabels.mask("load metrics: exporter skipped: " + p));
            if (exporters.isEmpty() && !LoadMetricsBus.hasListeners()) return Session.NOOP;
            return new Session(cfg, c, exporters, transport, clock, env, log);
        } catch (Throwable t) {
            safeLog(log, "load metrics: off for this case: " + t);
            return Session.NOOP;
        }
    }

    /** The {@code run} tag: config, else {@code GATF_RUN_ID}, else an id made once per process. */
    static String runId(LoadMetricsConfig cfg, Function<String, String> env) {
        if (cfg != null && cfg.getRunId() != null && !cfg.getRunId().isBlank()) return cfg.getRunId().trim();
        String e = env.apply("GATF_RUN_ID");
        if (e != null && !e.isBlank()) return e.trim();
        if (processRunId == null) {
            synchronized (LoadMetrics.class) {
                if (processRunId == null) {
                    processRunId = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + "-"
                            + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x1000, 0x10000));
                }
            }
        }
        return processRunId;
    }

    static void safeLog(Consumer<String> log, String s) {
        try {
            log.accept(MetricLabels.mask(s));
        } catch (Throwable t) {
            // logging never fails the run either
        }
    }

    /** One case's stream. */
    public static class Session {

        static final Session NOOP = new Session();

        private final MetricsPipeline pipeline;
        private final Map<String, String> tags;
        private final LongSupplier clock;
        private final long start, flushWaitMs;
        private final int targetRps;
        private final Consumer<String> log;

        private Session() {
            pipeline = null;
            tags = null;
            clock = null;
            start = flushWaitMs = 0;
            targetRps = 0;
            log = null;
        }

        Session(LoadMetricsConfig cfg, Case c, List<MetricsExporter> exporters, MetricsTransport transport, LongSupplier clock,
                Function<String, String> env, Consumer<String> log) {
            this.clock = clock;
            this.log = log;
            this.start = clock.getAsLong();
            this.targetRps = Math.max(0, c.targetRps);
            Map<String, String> t = new LinkedHashMap<String, String>();
            if (cfg != null) t.putAll(MetricLabels.clean(cfg.getTags()));   // config tags first: the built-in ones win
            t.put("run", MetricLabels.value(runId(cfg, env)));
            t.put("scenario", MetricLabels.value(c.scenario == null || c.scenario.isBlank() ? "load" : c.scenario));
            t.put("endpoint", MetricLabels.value(MetricLabels.endpoint(c.method, c.url)));
            String target = MetricLabels.value(MetricLabels.target(c.url));
            if (!target.isEmpty()) t.put("target", target);
            if (c.tool != null && !c.tool.isBlank()) t.put("tool", MetricLabels.value(c.tool));
            t.values().removeIf(String::isEmpty);
            this.tags = t;
            long interval = cfg == null ? 5000L : cfg.intervalOrDefault();
            int timeout = cfg == null ? 2000 : cfg.timeoutOrDefault();
            this.flushWaitMs = (long) timeout * Math.max(1, exporters.size()) + 500L;
            final int users = c.users;
            this.pipeline = new MetricsPipeline(exporters, transport, cfg == null ? 256 : cfg.queueOrDefault(), interval, timeout,
                    () -> new MetricSnapshot(clock.getAsLong(), MetricSnapshot.RUNNING,
                            SummaryMetrics.progress(tags, users, targetRps, clock.getAsLong(), start)),
                    clock, s -> safeLog(log, s));
            pipeline.offer(new MetricSnapshot(start, MetricSnapshot.RUNNING, SummaryMetrics.progress(tags, users, targetRps, start, start)));
        }

        public boolean isActive() {
            return pipeline != null;
        }

        /** The tags every point of this case carries (for tests and the live view). */
        public Map<String, String> tags() {
            return tags == null ? Map.of() : tags;
        }

        /** Pushes the final points built from {@code results} (the normalised PerfSummary maps) and stops. Never throws. */
        public void end(List<Map<String, Object>> results) {
            if (pipeline == null) return;
            try {
                endInner(results);
            } catch (Throwable t) {
                safeLog(log, "load metrics: end of case: " + t);
            }
        }

        private void endInner(List<Map<String, Object>> results) {
            long now = clock.getAsLong();
            List<Map<String, Object>> rs = results == null ? List.of() : results;
            List<Map<String, Object>> copy = new ArrayList<Map<String, Object>>();
            try {
                // copies: the worker reads them while this thread may add metrics_export below
                for (Map<String, Object> r : rs) copy.add(r == null ? null : new LinkedHashMap<String, Object>(r));
            } catch (Throwable t) {
                copy.clear();   // unreadable results: the final snapshot still says the case stopped
            } finally {
                // always closed, so the worker never outlives the case; built after the drain, so the drop count is complete
                pipeline.closeWith(() -> new MetricSnapshot(now, MetricSnapshot.FINAL,
                        SummaryMetrics.fin(copy, tags, targetRps, pipeline.dropped(), now, start)), flushWaitMs);
            }
            try {
                if (!pipeline.exporters().isEmpty() && !rs.isEmpty() && rs.get(0) != null) {
                    Map<String, Object> stats = new LinkedHashMap<String, Object>();
                    stats.put("dropped", pipeline.dropped());
                    for (MetricsExporter e : pipeline.exporters()) {
                        Map<String, Object> es = new LinkedHashMap<String, Object>();
                        es.put("type", e.encoder.type());
                        es.put("pushes", e.sent());
                        es.put("failures", e.failed());
                        stats.put(e.name, es);
                    }
                    try {
                        rs.get(0).put("metrics_export", stats);
                    } catch (UnsupportedOperationException ignore) {
                        // an engine's immutable map: no stats, the run is untouched
                    }
                }
            } catch (Throwable t) {
                safeLog(log, "load metrics: stats not recorded: " + t);
            }
        }
    }
}
