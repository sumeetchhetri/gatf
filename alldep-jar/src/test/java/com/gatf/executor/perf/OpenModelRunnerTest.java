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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.PerformanceConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/** Δ168: the stage runner in front of an engine (fake engines, no processes). */
class OpenModelRunnerTest {

    /** Achieves {@code factor} of each segment's rate, as the named engine's result row would show it. */
    static final class FakeEngine implements PerfEngine {
        final String name;
        final double factor;
        final List<PerformanceConfig> seen = new ArrayList<PerformanceConfig>();
        int failAt = -1;

        FakeEngine(String name, double factor) {
            this.name = name;
            this.factor = factor;
        }

        public String name() { return name; }

        public void execute(AcceptanceTestContext c, TestCase tc, TestCaseReport tcr, boolean s) {
            PerformanceConfig pc = tc.getPerfConfig();
            seen.add(pc);
            tcr.setExecutionTime(1000L * pc.getDurationSeconds());
            tcr.setResponseContent(name + " -R " + pc.getRate() + " -H Cookie=sid=s3cr3t-value; t=tok-123456");
            if (seen.size() - 1 == failAt) {
                tcr.setErrorText("boom");
                tcr.setStatus(TestStatus.Failed.status);
                return;
            }
            Map<String, Object> r = new LinkedHashMap<String, Object>();
            r.put("tool", name);
            double got = pc.getRate() * factor;
            if (name.equals("vegeta")) { r.put("rate", got); r.put("requests", got * pc.getDurationSeconds()); }
            else if (name.equals("wperfk")) { r.put("requests_per_sec", got); r.put("req_sec_tot", got); }
            else r.put("rps", got);
            tcr.getPerfResult().add(Map.copyOf(r));   // immutable, as an engine may return
            tcr.setStatus(TestStatus.Success.status);
            if (name.equals("wperfk")) tcr.setErrorText("Running 1s test @ http://h/ (stderr, not an error)");
        }
    }

    static TestCase staged(String engine, LoadStage... stages) {
        TestCase tc = new TestCase();
        tc.setName("GET /items");
        tc.setSourcefileName("flow-load.xml");
        PerformanceConfig pc = new PerformanceConfig();
        pc.setType(engine);
        pc.setConnections(50);
        pc.setStages(new ArrayList<LoadStage>(Arrays.asList(stages)));
        tc.setPerfConfig(pc);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Cookie", "sid=s3cr3t-value; t=tok-123456");
        tc.setHeaders(h);
        return tc;
    }

    static LoadStage[] rampConstantSpike() {
        return new LoadStage[] { LoadStage.of("ramp", 4, 10, 50), new LoadStage("constant", 3, 50), new LoadStage("spike", 1, 400) };
    }

    @Test
    void rampConstantSpikeRunsSegmentByWithTargetVsAchievedPerStage() throws Exception {
        for (String e : OpenModelArgs.ENGINES) {
            FakeEngine fe = new FakeEngine(e, 0.96);
            TestCase tc = staged(e, rampConstantSpike());
            TestCaseReport tcr = new TestCaseReport();
            OpenModelRunner.wrap(fe).execute(null, tc, tcr, false);
            assertEquals(TestStatus.Success.status, tcr.getStatus(), e + ": " + tcr.getErrorText());
            // ramp 4 s → four 1 s segments (15, 25, 35, 45/s), constant 50/s for 3 s, spike 400/s for 1 s
            List<Integer> rates = new ArrayList<Integer>();
            for (PerformanceConfig pc : fe.seen) {
                assertTrue(OpenModelArgs.isSegment(pc));
                assertEquals(50, pc.getConnections());
                rates.add(pc.getRate());
            }
            assertEquals(Arrays.asList(15, 25, 35, 45, 50, 400), rates, e);
            assertEquals(6, tcr.getPerfResult().size());
            Map<String, Object> last = tcr.getPerfResult().get(5);
            assertEquals(3, last.get("stage"));
            assertEquals("spike", last.get("stage_type"));
            assertEquals(400, last.get("target_rps"));
            assertEquals(384.0, (Double) last.get("achieved_rps"), 0.001);
            assertEquals(96.0, last.get("stage_achieved_pct"));
            assertEquals(true, last.get("stage_rate_ok"));
            assertEquals(30.0, tcr.getPerfResult().get(0).get("stage_target_rps"));
            assertEquals(e, last.get("tool"));
            String text = tcr.getResponseContent();
            assertTrue(text.startsWith("Open-model stages on " + e), text);
            assertTrue(text.contains(String.join(" ", OpenModelArgs.rateFlags(e, OpenModelPlan.plan(tc.getPerfConfig().getStages()).get(5)))), text);
            assertFalse(text.contains("s3cr3t-value") || text.contains("tok-123456"), text);   // PerfSecretMask (Δ174b: plus the global Redactor)
            assertEquals(8000L, tcr.getExecutionTime());
            assertEquals(3, tc.getPerfConfig().getStages().size());   // the case is not changed
        }
    }

    @Test
    void aMissedRateIsReportedNotHidden() throws Exception {
        FakeEngine fe = new FakeEngine("wrk2", 0.7);
        TestCaseReport tcr = new TestCaseReport();
        OpenModelRunner.wrap(fe).execute(null, staged("wrk2", new LoadStage("constant", 2, 1000)), tcr, false);
        assertEquals(false, tcr.getPerfResult().get(0).get("stage_rate_ok"));
        assertTrue(tcr.getResponseContent().split("\n")[2].trim().endsWith("NO"), tcr.getResponseContent());
        assertEquals(TestStatus.Success.status, tcr.getStatus());   // failing on a missed target is Δ169's threshold, not this
    }

    @Test
    void wrkAndPluginEnginesAreRefusedBeforeAnythingRuns() {
        for (String e : new String[] { "wrk", "acme" }) {
            FakeEngine fe = new FakeEngine(e, 1);
            IllegalArgumentException x = assertThrows(IllegalArgumentException.class,
                    () -> OpenModelRunner.wrap(fe).execute(null, staged(e, new LoadStage("constant", 1, 10)), new TestCaseReport(), false));
            assertTrue(x.getMessage().contains("cannot run perfConfig.stages"), x.getMessage());
            assertTrue(fe.seen.isEmpty());
        }
        FakeEngine ok = new FakeEngine("wperfk", 1);
        assertThrows(IllegalArgumentException.class,
                () -> OpenModelRunner.wrap(ok).execute(null, staged("wperfk", new LoadStage("constant", 0, 10)), new TestCaseReport(), false));
        assertTrue(ok.seen.isEmpty());
    }

    @Test
    void aSegmentWithoutAResultFailsTheCaseAndStops() throws Exception {
        FakeEngine fe = new FakeEngine("vegeta", 1);
        fe.failAt = 1;
        TestCaseReport tcr = new TestCaseReport();
        OpenModelRunner.wrap(fe).execute(null, staged("vegeta", rampConstantSpike()), tcr, false);
        assertEquals(TestStatus.Failed.status, tcr.getStatus());
        assertEquals(2, fe.seen.size());
        assertTrue(tcr.getErrorText().contains("no result from vegeta"), tcr.getErrorText());
        assertTrue(tcr.getError().startsWith("open-model run failed"));
        assertEquals(1, tcr.getPerfResult().size());
        assertEquals(false, tcr.getPerfResult().get(0).get("stage_rate_ok"));
    }

    @Test
    void wperfkStderrIsANoteWhenItsJsonSummaryParsed() throws Exception {
        FakeEngine fe = new FakeEngine("wperfk", 1);
        TestCaseReport tcr = new TestCaseReport();
        OpenModelRunner.wrap(fe).execute(null, staged("wperfk", new LoadStage("constant", 1, 10)), tcr, false);
        assertEquals(TestStatus.Success.status, tcr.getStatus());
        assertTrue(tcr.getResponseContent().contains("stderr: Running 1s test"));
    }

    @Test
    void casesWithoutStagesGoStraightToTheEngine() throws Exception {
        FakeEngine fe = new FakeEngine("wrk", 1);   // wrk is fine without stages
        TestCase tc = staged("wrk");
        tc.getPerfConfig().setStages(null);
        tc.getPerfConfig().setRate(77);
        TestCaseReport tcr = new TestCaseReport();
        PerfEngine w = OpenModelRunner.wrap(fe);
        assertSame(w, OpenModelRunner.wrap(w));
        assertEquals("wrk", w.name());
        w.execute(null, tc, tcr, false);
        assertSame(tc.getPerfConfig(), fe.seen.get(0));
        assertEquals(1, tcr.getPerfResult().size());
        assertFalse(tcr.getPerfResult().get(0).containsKey("stage"));
        assertEquals("wrk -R 77 -H Cookie=***", tcr.getResponseContent());
        assertFalse(tcr.getResponseContent().contains("tok-123456"));
    }

    @Test
    void forTypeWrapsEveryEngine() {
        assertTrue(PerfEngines.forType(null, "wperfk") instanceof OpenModelRunner.Staged);
        assertEquals("wperfk", PerfEngines.forType(null, "wperfk").name());
        assertThrows(IllegalArgumentException.class, () -> PerfEngines.forType(null, "nope"));
    }

    // ---- blind-verifier round 1 (Δ168): regressions for each finding

    /** Returns {@code row} for every segment and records the cases it was given. */
    static final class Canned implements PerfEngine {
        final String name;
        final java.util.function.Function<PerformanceConfig, List<Map<String, Object>>> rows;
        final List<TestCase> seen = new ArrayList<TestCase>();
        String out = "";
        Canned(String name, java.util.function.Function<PerformanceConfig, List<Map<String, Object>>> rows) {
            this.name = name;
            this.rows = rows;
        }
        public String name() { return name; }
        public void execute(AcceptanceTestContext c, TestCase tc, TestCaseReport tcr, boolean s) {
            seen.add(tc);
            tcr.getPerfResult().addAll(rows.apply(tc.getPerfConfig()));
            tcr.setResponseContent(out);
            tcr.setStatus(TestStatus.Success.status);
        }
    }

    static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void segmentsKeepTheRequestBodyFile() throws Exception {
        Canned e = new Canned("wperfk", pc -> List.of(row("tool", "wperfk", "requests_per_sec", (double) pc.getRate(), "requests", 10)));
        TestCase tc = staged("wperfk", new LoadStage("constant", 2, 50));
        tc.setMethod("POST");
        tc.setContentFile("data/order.json");
        OpenModelRunner.wrap(e).execute(null, tc, new TestCaseReport(), false);
        assertEquals("data/order.json", e.seen.get(0).getContentFile());
        assertEquals("POST", e.seen.get(0).getMethod());
    }

    @Test
    void maskingOnlyTouchesHeaderShapedValuesAndTheCurlCommand() throws Exception {
        Canned e = new Canned("wrk", pc -> List.of(row("tool", "wrk")));
        e.out = "Requests/sec:   1000.50\n  Latency 1.25ms\n-H Cookie=lang=true; n=1000 -H X-Api-Key: 1";
        TestCase tc = staged("wrk");
        tc.getPerfConfig().setStages(null);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Cookie", "lang=true; n=1000");
        h.put("X-Api-Key", "1");
        tc.setHeaders(h);
        TestCaseReport tcr = new TestCaseReport();
        tcr.setCurlCmd("curl -H 'cookie: lang=true; n=1000' -H \"X-Api-Key\":\"1\" http://h/");
        OpenModelRunner.wrap(e).execute(null, tc, tcr, false);
        assertEquals("Requests/sec:   1000.50\n  Latency 1.25ms\n-H Cookie=*** -H X-Api-Key: ***", tcr.getResponseContent());
        assertEquals("curl -H 'cookie: ***' -H \"X-Api-Key\":\"***\" http://h/", tcr.getCurlCmd());
    }

    @Test
    void stagesWithoutATypeRunOnWperfk() {
        TestCase tc = staged(null, new LoadStage("constant", 1, 10));
        assertEquals("wperfk", tc.getPerfConfig().getType());
        tc.getPerfConfig().setType(" ");
        assertEquals("wperfk", tc.getPerfConfig().getType());
        tc.getPerfConfig().setStages(null);
        assertEquals(" ", tc.getPerfConfig().getType());   // without stages: unchanged (blank = functional run)
        assertTrue(OpenModelArgs.segmentConfig(staged(null, new LoadStage("constant", 1, 10)).getPerfConfig(),
                OpenModelPlan.plan(List.of(new LoadStage("constant", 1, 10))).get(0)).getType().equals("wperfk"));
    }

    @Test
    void aSegmentWithNoResponsesOrABailoutFailsTheCase() throws Exception {
        PerfEngine none = new PerfEngine() {
            public String name() { return "wperfk"; }
            public void execute(AcceptanceTestContext c, TestCase tc, TestCaseReport tcr, boolean s) throws Exception {
                tcr.getPerfResult().add(WperfkJson.parse("{\"tool\":\"wperfk\",\"requests\":0,\"requests_per_sec\":0.0,\"errors\":{\"total\":500,\"connect\":500}}\r\n"));
                tcr.setErrorText("connect: connection refused");
                tcr.setStatus(TestStatus.Failed.status);
            }
        };
        TestCaseReport r = new TestCaseReport();
        OpenModelRunner.wrap(none).execute(null, staged("wperfk", new LoadStage("constant", 5, 100)), r, false);
        assertEquals(TestStatus.Failed.status, r.getStatus());
        assertTrue(r.getErrorText().contains("no responses at all"), r.getErrorText());
        Canned bail = new Canned("wperfk", pc -> List.of(row("tool", "wperfk", "requests_per_sec", 5.0, "requests", 50, "stopped_by", "bailout")));
        TestCaseReport r2 = new TestCaseReport();
        OpenModelRunner.wrap(bail).execute(null, staged("wperfk", new LoadStage("constant", 1, 10), new LoadStage("constant", 1, 10)), r2, false);
        assertEquals(TestStatus.Failed.status, r2.getStatus());
        assertTrue(r2.getErrorText().contains("--bailout"), r2.getErrorText());
        assertEquals(2, bail.seen.size());   // a segment with a result does not stop the rest
    }

    @Test
    void theSummaryNamesTheEngineThatActuallyRan() throws Exception {
        Canned fb = new Canned("wperfk", pc -> List.of(row("tool", "vegeta", "fallback_from", "wperfk", "rate", (double) pc.getRate(), "requests", 10)));
        TestCaseReport r = new TestCaseReport();
        OpenModelRunner.wrap(fb).execute(null, staged("wperfk", new LoadStage("constant", 1, 10)), r, false);
        assertTrue(r.getResponseContent().startsWith("Open-model stages on vegeta (wperfk was not available)"), r.getResponseContent());
        assertTrue(r.getResponseContent().contains("== stage 1 (constant) #1: 10/s for 1s — vegeta -rate 10 -duration 1s =="), r.getResponseContent());
    }

    @Test
    void compareEnvironmentsGetTheirOwnStageNumbers() throws Exception {
        Canned two = new Canned("wrk2", pc -> List.of(row("tool", "wrk2", "rps", pc.getRate() * 1.0), row("tool", "wrk2", "rps", pc.getRate() * 0.5)));
        TestCaseReport r = new TestCaseReport();
        OpenModelRunner.wrap(two).execute(null, staged("wrk2", new LoadStage("constant", 1, 100)), r, false);
        assertEquals(2, r.getPerfResult().size());
        assertEquals(0, r.getPerfResult().get(0).get("env_index"));
        assertEquals(true, r.getPerfResult().get(0).get("stage_rate_ok"));
        assertEquals(1, r.getPerfResult().get(1).get("env_index"));
        assertEquals(50.0, r.getPerfResult().get(1).get("stage_achieved_rps"));
        assertEquals(false, r.getPerfResult().get(1).get("stage_rate_ok"));
        assertTrue(r.getResponseContent().contains("Open-model stages on wrk2, compare environment 1"), r.getResponseContent());
        Canned dead = new Canned("wrk2", pc -> List.of(row("tool", "wrk2", "rps", 100.0, "total_requests", 100L), row("tool", "wrk2", "rps", 0.0, "total_requests", 0L)));
        TestCaseReport r2 = new TestCaseReport();
        OpenModelRunner.wrap(dead).execute(null, staged("wrk2", new LoadStage("constant", 1, 100)), r2, false);
        assertEquals(TestStatus.Failed.status, r2.getStatus());
        assertTrue(r2.getErrorText().contains("in at least one environment"), r2.getErrorText());
    }
}
