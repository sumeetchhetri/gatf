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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.ws.rs.core.MediaType;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.PerformanceConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ168: runs a case whose {@code perfConfig.stages} is set: the {@link OpenModelPlan} segments one after another on the
 * case's engine (each with {@link OpenModelArgs#segmentConfig}), then a per-stage target-vs-achieved summary. Cases
 * without stages go to the engine untouched. Reached through {@link #wrap}, which {@link PerfEngines#forType} applies,
 * so no caller changes.
 */
public final class OpenModelRunner {

    private OpenModelRunner() {}

    /** {@code e} with stage handling in front of it (same name and description). */
    public static PerfEngine wrap(PerfEngine e) {
        return e == null || e instanceof Staged ? e : new Staged(e);
    }

    static final class Staged implements PerfEngine {
        final PerfEngine inner;

        Staged(PerfEngine inner) {
            this.inner = inner;
        }

        public String name() { return inner.name(); }
        public String description() { return inner.description(); }

        public void execute(AcceptanceTestContext c, TestCase tc, TestCaseReport tcr, boolean single) throws Exception {
            PerformanceConfig pc = tc == null ? null : tc.getPerfConfig();
            if (pc != null && OpenModelPlan.hasStages(pc.getStages())) {
                run(inner, c, tc, tcr, single);
            } else {
                inner.execute(c, tc, tcr, single);
                if (tc != null) mask(tcr, tc);
            }
        }
    }

    // The engines print argv (autocannon -H Name=value) and the case's curl command. Δ174b: PerfSecretMask masks resolved
    // ${secret:…} values through the global Redactor, then the case's secret headers.
    static void mask(TestCaseReport tcr, TestCase tc) {
        tcr.setResponseContent(PerfSecretMask.mask(tcr.getResponseContent(), tc.getHeaders()));
        tcr.setErrorText(PerfSecretMask.mask(tcr.getErrorText(), tc.getHeaders()));
        tcr.setCurlCmd(PerfSecretMask.mask(tcr.getCurlCmd(), tc.getHeaders()));
    }

    /**
     * Runs the stages. An engine without a rate mode, or an invalid stage, throws {@link IllegalArgumentException}
     * before anything runs (the caller fails the case with the message). A segment that yields no result, no
     * responses, or a wperfk {@code --bailout} fails the case; one that yields no result also stops the rest.
     */
    public static void run(PerfEngine engine, AcceptanceTestContext context, TestCase tc, TestCaseReport tcr, boolean single) throws Exception {
        String name = engine.name();
        if (!OpenModelArgs.supports(name)) throw new IllegalArgumentException(OpenModelArgs.refusal(name));
        PerformanceConfig pc = tc.getPerfConfig();
        List<OpenModelPlan.Segment> plan = OpenModelPlan.plan(pc.getStages());
        if (tcr.getTestCase() == null) tcr.setTestCase(tc);

        StringBuilder out = new StringBuilder(), err = new StringBuilder();
        List<List<Map<String, Object>>> perSegment = new ArrayList<List<Map<String, Object>>>();
        long time = 0;
        boolean failed = false;
        String ran = null;
        for (OpenModelPlan.Segment g : plan) {
            TestCase copy = new TestCase(tc);
            copy.setContentFile(tc.getContentFile());   // the copy constructor does not carry it: the request body file
            copy.setPerfConfig(OpenModelArgs.segmentConfig(pc, g));
            TestCaseReport r = new TestCaseReport();
            engine.execute(context, copy, r, single);
            time += r.getExecutionTime() == null ? 0 : r.getExecutionTime();

            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            for (Map<String, Object> row : r.getPerfResult()) {
                if (row == null) continue;
                Map<String, Object> m = new LinkedHashMap<String, Object>(row);
                PerfSummary.normalize(name, m);
                m.put("stage", g.stage);
                m.put("stage_type", g.type);
                m.put("segment", g.index);
                m.put("segment_seconds", g.seconds);
                m.put("target_rps", g.rate);
                m.put("achieved_rps", PerfSummary.achievedRps(m));
                rows.add(m);
            }
            perSegment.add(rows);
            String tool = rows.isEmpty() ? name : actualTool(rows.get(0), name);
            if (ran == null && !rows.isEmpty()) ran = tool;

            out.append("== ").append(g).append(" — ").append(tool.equals(name) ? "" : tool + " ")
                    .append(String.join(" ", OpenModelArgs.rateFlags(OpenModelArgs.supports(tool) ? tool : name, g))).append(" ==\n");
            if (r.getResponseContent() != null) out.append(r.getResponseContent()).append('\n');
            // wperfk --json sends everything but the summary to stderr: with a parsed summary, stderr is a note, not a failure
            boolean jsonOk = !rows.isEmpty() && rows.get(0).containsKey("requests_per_sec") && "wperfk".equals(rows.get(0).get("tool"));
            if (r.getErrorText() != null && !r.getErrorText().isEmpty()) {
                (jsonOk ? out : err).append(jsonOk ? "stderr: " : "").append(r.getErrorText()).append('\n');
            }
            String why = rows.isEmpty() ? "no result from " + name
                    : !jsonOk && TestStatus.Failed.status.equals(r.getStatus()) ? "the engine reported an error"
                    : any(rows, m -> "bailout".equals(m.get("stopped_by"))) ? "wperfk stopped early (--bailout)"
                    : any(rows, m -> Long.valueOf(0).equals(PerfSummary.lng(m.get("total_requests"))))
                            ? "no responses at all" + (rows.size() > 1 ? " (in at least one environment)" : "") : null;
            if (why != null) {
                failed = true;
                err.append("open-model ").append(g).append(": ").append(why).append('\n');
                if (rows.isEmpty()) break;
            }
        }

        // one stage table per target (compare-env runs give each segment one row per environment, in the same order)
        int envs = 1;
        for (List<Map<String, Object>> rows : perSegment) envs = Math.max(envs, rows.size());
        StringBuilder tables = new StringBuilder();
        String label = ran == null || ran.equals(name) ? name : ran + " (" + name + " was not available)";
        for (int j = 0; j < envs; j++) {
            List<Map<String, Object>> col = new ArrayList<Map<String, Object>>();
            for (List<Map<String, Object>> rows : perSegment) col.add(rows.size() > j ? rows.get(j) : null);
            List<Map<String, Object>> stages = PerfSummary.stageRows(plan, col);
            tables.append(PerfSummary.stageTable(j == 0 ? label : label + ", compare environment " + j, stages)).append('\n');
            for (Map<String, Object> m : col) {
                if (m == null) continue;
                Map<String, Object> st = stages.get(((Integer) m.get("stage")) - 1);
                m.put("stage_target_rps", st.get("target_rps"));
                m.put("stage_achieved_rps", st.get("achieved_rps"));
                m.put("stage_achieved_pct", st.get("achieved_pct"));
                m.put("stage_rate_ok", st.get("rate_ok"));
                if (envs > 1) m.put("env_index", j);
            }
        }
        for (List<Map<String, Object>> rows : perSegment) tcr.getPerfResult().addAll(rows);
        tcr.setResponseContent(tables + out.toString());
        tcr.setResponseContentType(MediaType.TEXT_PLAIN);
        tcr.setExecutionTime(time);
        if (failed) {
            tcr.setStatus(TestStatus.Failed.status);
            tcr.setErrorText(err.toString());
            tcr.setError("open-model run failed: " + err.toString().split("\n")[0]);
        } else {
            tcr.setStatus(TestStatus.Success.status);
        }
        mask(tcr, tc);
    }

    private static boolean any(List<Map<String, Object>> rows, java.util.function.Predicate<Map<String, Object>> p) {
        for (Map<String, Object> m : rows) if (p.test(m)) return true;
        return false;
    }

    // the engine that produced a row: vegeta when the wrk family fell back to it
    static String actualTool(Map<String, Object> row, String requested) {
        Object t = row.get("tool");
        return t instanceof String && !((String) t).isEmpty() ? (String) t : requested;
    }
}
