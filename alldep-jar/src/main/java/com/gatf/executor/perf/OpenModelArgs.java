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
package com.gatf.executor.perf;

import java.util.ArrayList;
import java.util.List;

import com.gatf.executor.core.PerformanceConfig;

/**
 * Δ168: the pure stage → engine mapper. Each {@link OpenModelPlan.Segment} becomes one constant-rate run:
 * <pre>
 *   wperfk      -R &lt;r&gt; -d &lt;s&gt;s --json     (the default engine; JSON summary parsed by {@link WperfkJson})
 *   wrk2        -R &lt;r&gt; -d &lt;s&gt;s
 *   vegeta      -rate &lt;r&gt; -duration &lt;s&gt;s
 *   autocannon  --overallRate &lt;r&gt; -d &lt;s&gt;
 * </pre>
 * Any other engine (wrk, which is closed-loop only, and plugin engines) is refused with {@link #refusal}: a staged
 * test never silently runs closed-loop. When the wrk family's binary is missing, the existing vegeta fallback still
 * applies, and it says so in the report (constant rate, as {@code -R}).
 */
public final class OpenModelArgs {

    /** Engines with an arrival-rate (open-model) mode, wperfk first. */
    public static final List<String> ENGINES = List.of("wperfk", "vegeta", "wrk2", "autocannon");

    private OpenModelArgs() {}

    public static boolean supports(String engine) {
        return engine != null && ENGINES.contains(engine);
    }

    /** Why {@code engine} cannot run {@code perfConfig.stages}. */
    public static String refusal(String engine) {
        String why = "wrk".equals(engine)
                ? "wrk is closed-loop (maximum throughput over a fixed number of connections) and has no arrival-rate mode"
                : "open-model stages are mapped only for " + String.join(", ", ENGINES) + "; a plugin engine has no rate mapping";
        return "perfConfig.type '" + engine + "' cannot run perfConfig.stages: " + why
                + ". Use wperfk (the default), wrk2, vegeta or autocannon, or remove perfConfig.stages for a closed-model run.";
    }

    /** The rate and duration flags of one segment, as the engine receives them. */
    public static List<String> rateFlags(String engine, OpenModelPlan.Segment g) {
        List<String> a = new ArrayList<String>();
        switch (engine == null ? "" : engine) {
            case "wperfk":
                add(a, "-R", g.rate, "-d", g.seconds + "s");
                a.add("--json");
                break;
            case "wrk2":
                add(a, "-R", g.rate, "-d", g.seconds + "s");
                break;
            case "vegeta":
                add(a, "-rate", g.rate, "-duration", g.seconds + "s");
                break;
            case "autocannon":
                add(a, "--overallRate", g.rate, "-d", String.valueOf(g.seconds));
                break;
            default:
                throw new IllegalArgumentException(refusal(engine));
        }
        return a;
    }

    private static void add(List<String> a, String rf, int rate, String df, String d) {
        a.add(rf);
        a.add(String.valueOf(rate));
        a.add(df);
        a.add(d);
    }

    /**
     * A segment's own perfConfig: the case's settings with this segment's rate and duration, no stages, and no
     * {@code closed=1} (a closed loop would ignore the rate). The executors recognise it by its class.
     */
    public static SegmentConfig segmentConfig(PerformanceConfig pc, OpenModelPlan.Segment g) {
        return new SegmentConfig(pc, g);
    }

    public static boolean isSegment(PerformanceConfig pc) {
        return pc instanceof SegmentConfig;
    }

    /** wrk-family flags: {@link PerfArgs#wrk} unchanged, plus {@code --json} for a wperfk stage segment. */
    public static List<String> wrkFamily(String tool, PerformanceConfig pc) {
        List<String> a = PerfArgs.wrk(tool, pc);
        if ("wperfk".equals(tool) && isSegment(pc)) a.add("--json");
        return a;
    }

    /** autocannon argv: unchanged, except that a stage segment spells the rate {@code --overallRate} (same as {@code -R}). */
    public static List<String> autocannon(PerformanceConfig pc, List<String> args) {
        if (!isSegment(pc)) return args;
        List<String> a = new ArrayList<String>(args);
        int i = a.indexOf("-R");
        if (i >= 0) a.set(i, "--overallRate");
        return a;
    }

    /** A per-segment copy of a case's perfConfig (never serialised: it exists only for the duration of one engine run). */
    public static final class SegmentConfig extends PerformanceConfig {
        private static final long serialVersionUID = 1L;
        public final transient OpenModelPlan.Segment segment;

        SegmentConfig(PerformanceConfig pc, OpenModelPlan.Segment g) {
            this.segment = g;
            setType(pc.getType());
            setConnections(pc.getConnections());
            setThreads(pc.getThreads());
            setFilePath(pc.getFilePath());
            setTimeout(pc.getTimeout());
            setLatency(pc.isLatency());
            setExtras(stripClosed(pc.getExtras()));
            setRate(g.rate);
            setDurationSeconds(g.seconds);
            setStages(null);
        }
    }

    static String stripClosed(String extras) {
        if (extras == null) return null;
        String s = extras.replaceAll("(^|[\\s,;&])closed=1(?=[\\s,;&]|$)", "$1").trim();
        return s.isEmpty() ? null : s;
    }
}
