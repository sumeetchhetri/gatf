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
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Δ168: {@code perfConfig.stages} → an ordered list of constant-rate {@link Segment}s, which every open-model engine can
 * run (each one is a single {@code -R}/{@code -rate}/{@code --overallRate} invocation). Pure: no engine, no I/O.
 * <ul>
 *  <li>{@code constant} / {@code spike}: one segment at {@code rate};</li>
 *  <li>{@code ramp}: up to {@value #RAMP_SEGMENTS} equal segments (at least 1 s each) whose rates are the linear ramp
 *      sampled at each segment's midpoint, so the planned request count equals the ideal ramp's;</li>
 *  <li>{@code step}: {@code steps} equal stairs, the first at {@code from}, the last at {@code rate}.</li>
 * </ul>
 */
public final class OpenModelPlan {

    public static final List<String> TYPES = List.of("constant", "ramp", "step", "spike");
    public static final int RAMP_SEGMENTS = 10;
    public static final int DEFAULT_STEPS = 4;
    public static final int MAX_RATE = 10_000_000;
    public static final int MAX_TOTAL_SECONDS = 24 * 3600;
    public static final int MAX_SEGMENTS = 1000;

    /** One constant-rate run of the engine. {@code stage} and {@code index} are 1-based. */
    public static final class Segment {
        public final int stage, index, rate, seconds;
        public final String type;

        Segment(int stage, String type, int index, int rate, int seconds) {
            this.stage = stage;
            this.type = type;
            this.index = index;
            this.rate = rate;
            this.seconds = seconds;
        }

        @Override
        public String toString() {
            return "stage " + stage + " (" + type + ") #" + index + ": " + rate + "/s for " + seconds + "s";
        }
    }

    private OpenModelPlan() {}

    /** True when {@code stages} is set and not empty (configs without stages keep the closed-model path). */
    public static boolean hasStages(List<LoadStage> stages) {
        return stages != null && !stages.isEmpty();
    }

    /** The segments, in run order. Throws {@link IllegalArgumentException} naming the stage and field for any bad value. */
    public static List<Segment> plan(List<LoadStage> stages) {
        if (!hasStages(stages)) throw new IllegalArgumentException("perfConfig.stages is empty");
        List<Segment> out = new ArrayList<Segment>();
        long total = 0;
        int prev = 0;
        for (int i = 0; i < stages.size(); i++) {
            LoadStage s = stages.get(i);
            int n = i + 1;
            if (s == null) throw new IllegalArgumentException(where(n, null) + "is empty");
            String type = s.getType() == null ? "" : s.getType().trim().toLowerCase(Locale.ROOT);
            if (!TYPES.contains(type)) {
                throw new IllegalArgumentException(where(n, s) + "type '" + s.getType() + "' is not one of " + String.join(", ", TYPES));
            }
            int d = s.getDurationSeconds();
            if (d < 1 || d > MAX_TOTAL_SECONDS) throw new IllegalArgumentException(where(n, s) + "durationSeconds must be 1.." + MAX_TOTAL_SECONDS + ", got " + d);
            int to = s.getRate();
            if (to < 1 || to > MAX_RATE) throw new IllegalArgumentException(where(n, s) + "rate must be 1.." + MAX_RATE + " requests/second, got " + to);
            total += d;
            if (total > MAX_TOTAL_SECONDS) throw new IllegalArgumentException("perfConfig.stages last " + total + "s in total; the limit is " + MAX_TOTAL_SECONDS + "s");
            int from = s.getFrom() > 0 ? s.getFrom() : (prev > 0 ? prev : 1);
            if (from > MAX_RATE) throw new IllegalArgumentException(where(n, s) + "from must be 1.." + MAX_RATE + ", got " + from);
            switch (type) {
                case "constant":
                case "spike":
                    out.add(new Segment(n, type, 1, to, d));
                    break;
                case "ramp": {
                    int k = Math.min(RAMP_SEGMENTS, d);
                    int[] secs = split(d, k);
                    double t0 = 0;
                    for (int j = 0; j < k; j++) {
                        double mid = (t0 + secs[j] / 2d) / d;
                        out.add(new Segment(n, type, j + 1, Math.max(1, (int) Math.round(from + (to - from) * mid)), secs[j]));
                        t0 += secs[j];
                    }
                    break;
                }
                default: { // step
                    int k = s.getSteps() > 0 ? s.getSteps() : DEFAULT_STEPS;
                    if (k < 2 || k > 100) throw new IllegalArgumentException(where(n, s) + "steps must be 2..100, got " + k);
                    if (d < k) throw new IllegalArgumentException(where(n, s) + "durationSeconds (" + d + ") must be at least steps (" + k + ")");
                    int[] secs = split(d, k);
                    for (int j = 0; j < k; j++) {
                        out.add(new Segment(n, type, j + 1, Math.max(1, (int) Math.round(from + (to - from) * (double) j / (k - 1))), secs[j]));
                    }
                }
            }
            if (out.size() > MAX_SEGMENTS) throw new IllegalArgumentException("perfConfig.stages make more than " + MAX_SEGMENTS + " engine runs");
            prev = to;
        }
        return Collections.unmodifiableList(out);
    }

    /** The planned average rate of stage {@code stage} (1-based): Σ rate·seconds / Σ seconds of its segments; 0 if none. */
    public static double targetRps(List<Segment> plan, int stage) {
        long req = 0, sec = 0;
        for (Segment g : plan) {
            if (g.stage != stage) continue;
            req += (long) g.rate * g.seconds;
            sec += g.seconds;
        }
        return sec == 0 ? 0 : (double) req / sec;
    }

    /** Planned seconds of stage {@code stage}. */
    public static int seconds(List<Segment> plan, int stage) {
        int sec = 0;
        for (Segment g : plan) if (g.stage == stage) sec += g.seconds;
        return sec;
    }

    /** Number of stages in a plan. */
    public static int stageCount(List<Segment> plan) {
        int m = 0;
        for (Segment g : plan) m = Math.max(m, g.stage);
        return m;
    }

    // d seconds into k parts that differ by at most one second, the longer ones first
    static int[] split(int d, int k) {
        int[] a = new int[k];
        for (int j = 0; j < k; j++) a[j] = d / k + (j < d % k ? 1 : 0);
        return a;
    }

    private static String where(int n, LoadStage s) {
        return "perfConfig.stages[" + n + "]" + (s == null || s.getType() == null ? "" : " (" + s.getType() + ")") + ": ";
    }
}
