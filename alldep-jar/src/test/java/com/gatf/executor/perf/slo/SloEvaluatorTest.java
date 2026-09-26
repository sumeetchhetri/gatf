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
package com.gatf.executor.perf.slo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.perf.PerfSummary;
import com.gatf.executor.perf.slo.SloEvaluator.Outcome;
import com.gatf.executor.perf.slo.SloEvaluator.Sample;
import com.gatf.executor.perf.slo.SloEvaluator.Status;

/** Δ169: evaluation on canned PerfSummary results (verify rung R2: canned summaries). */
class SloEvaluatorTest {

    /** A real vegeta report shape: latencies in ns, 95th present. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> vegeta() throws Exception {
        Map<String, Object> m = new ObjectMapper().readValue("{\"latencies\":{\"total\":1,\"mean\":25000000,\"50th\":20000000,\"90th\":40000000,"
                + "\"95th\":50000000,\"99th\":90000000,\"max\":400000000,\"min\":1000},\"requests\":10000,\"rate\":400.1,\"throughput\":399.2,"
                + "\"duration\":24900000000,\"wait\":100000000,\"success\":0.99,\"status_codes\":{\"0\":3,\"200\":9990,\"500\":7},"
                + "\"errors\":[\"dial tcp: refused\"],\"tool\":\"vegeta\"}", Map.class);
        PerfSummary.normalize("vegeta", m);
        return m;
    }

    static Map<String, Object> wrk(double p50, double p90, double p99, long req, long errs, double rps) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tool", "wperfk");
        m.put("lat_avg", p50);
        m.put("lat_dis_50", p50);
        m.put("lat_dis_90", p90);
        m.put("lat_dis_99", p99);
        m.put("lat_max", p99 * 2);
        m.put("tot_requests", req);
        m.put("req_sec_tot", rps);
        m.put("err_read", errs);
        PerfSummary.normalize("wperfk", m);
        return m;
    }

    static List<Sample> samples(Object... epAndSummary) {
        List<Sample> l = new ArrayList<Sample>();
        for (int i = 0; i < epAndSummary.length; i += 2) {
            @SuppressWarnings("unchecked")
            Map<String, Object> s = (Map<String, Object>) epAndSummary[i + 1];
            l.add(new Sample((String) epAndSummary[i], s));
        }
        return l;
    }

    static Outcome eval(String t, List<Sample> s) {
        return SloEvaluator.evaluate(SloThreshold.parse(t), s);
    }

    /** The card's accept case at the evaluator level: one run, loose thresholds pass, a tight p95 fails. */
    @Test
    void sameRunPassesLooseAndFailsTightP95() throws Exception {
        List<Sample> run = samples("orders", vegeta());
        assertThat(PerfSummary.P95_KEY).isEqualTo("lat_p95_ms");
        assertThat(run.get(0).summary.get("lat_p95_ms")).isEqualTo(50.0);
        List<Outcome> loose = SloEvaluator.evaluate(SloThreshold.parseAll("p95 < 200ms; error_rate < 1%; rps >= 100"), run);
        assertThat(loose).extracting(o -> o.status).containsOnly(Status.PASS);
        Outcome tight = eval("p95 < 20ms", run);
        assertThat(tight.status).isEqualTo(Status.FAIL);
        assertThat(tight.actual).isEqualTo(50.0);
        assertThat(tight.endpoint).isEqualTo("orders");
        assertThat(tight.line()).isEqualTo("p95 < 20ms: actual 50ms (orders) FAIL");
    }

    @Test
    void wrkFamilyP95IsReadWhenTheDistributionHasIt() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tool", "wrk2");
        m.put("lat_dis_90", 4.0);
        m.put("lat_dis_95", 6.5);
        m.put("lat_dis_99", 9.0);
        PerfSummary.normalize("wrk2", m);
        assertThat(m.get(PerfSummary.P95_KEY)).isEqualTo(6.5);
        assertThat(eval("p95 < 6ms", samples("a", m)).actual).isEqualTo(6.5);
    }

    @Test
    void p95IsBoundedByP90AndP99WhenTheEngineDoesNotReportIt() {
        // wperfk's distribution has 50/75/90/99 but no 95% line (verifier round 1, MAJOR 1)
        List<Sample> s = samples("a", wrk(10, 40, 130, 1000, 0, 100));
        assertThat(s.get(0).summary).doesNotContainKey("lat_p95_ms");
        double est = 40 + 90 * 5d / 9d;                                        // 90ms
        assertThat(SloEvaluator.estimate(new double[] { 40, 130 })).isEqualTo(est);
        assertThat(eval("p95 < 150ms", s).status).isEqualTo(Status.PASS);    // p99 130 < 150: settled by the bound
        assertThat(eval("p95 < 30ms", s).status).isEqualTo(Status.FAIL);     // p90 40 >= 30: settled by the bound
        Outcome in = eval("p95 < 100ms", s);                                  // 40 <= p95 <= 130: the estimate decides
        assertThat(in.status).isEqualTo(Status.PASS);
        assertThat(in.actual).isEqualTo(est);
        assertThat(in.detail).isEqualTo("p95 estimated: wperfk reports no p95 (p90 40ms, p99 130ms)");
        Outcome out = eval("p95 < 80ms", s);
        assertThat(out.status).isEqualTo(Status.FAIL);
        assertThat(out.line()).isEqualTo("p95 < 80ms: actual 90ms (a) FAIL - p95 estimated: wperfk reports no p95 (p90 40ms, p99 130ms)");
        assertThat(eval("p95 > 30ms", s).status).isEqualTo(Status.PASS);
        assertThat(eval("p95 > 95ms", s).status).isEqualTo(Status.FAIL);
        assertThat(eval("p95 >= 90ms", s).status).isEqualTo(Status.PASS);
        // the realistic case the verifier reproduced: p90 200, p99 500, limit 300 -> estimate 366.7, a decided FAIL
        assertThat(eval("p95 < 300ms", samples("b", wrk(50, 200, 500, 1000, 0, 1))).status).isEqualTo(Status.FAIL);
        assertThat(eval("p95 < 400ms", samples("b", wrk(50, 200, 500, 1000, 0, 1))).status).isEqualTo(Status.PASS);
    }

    @Test
    void percentilesMustHoldForEverySampleAndReportTheWorst() {
        List<Sample> s = samples("a", wrk(10, 40, 90, 1000, 0, 300), "b", wrk(10, 40, 150, 1000, 0, 80));
        Outcome o = eval("p99 < 120", s);
        assertThat(o.status).isEqualTo(Status.FAIL);
        assertThat(o.actual).isEqualTo(150.0);
        assertThat(o.endpoint).isEqualTo("b");
        Outcome r = eval("rps >= 100", s);                                    // min throughput: the slowest sample
        assertThat(r.status).isEqualTo(Status.FAIL);
        assertThat(r.actual).isEqualTo(80.0);
        Outcome p = eval("p99 < 200", s);
        assertThat(p.status).isEqualTo(Status.PASS);
        assertThat(p.actual).isEqualTo(150.0);
        assertThat(p.samples).isEqualTo(2);
    }

    @Test
    void scopedThresholdsOnlySeeTheirCases() {
        List<Sample> s = samples("login", wrk(10, 40, 90, 1000, 0, 300), "search", wrk(10, 40, 900, 1000, 0, 300));
        assertThat(eval("log*: p99 < 100", s).status).isEqualTo(Status.PASS);
        assertThat(eval("search: p99 < 100", s).status).isEqualTo(Status.FAIL);
        Outcome none = eval("checkout: p99 < 100", s);
        assertThat(none.status).isEqualTo(Status.NO_DATA);
        assertThat(none.detail).contains("no load sample matched 'checkout'");
        assertThat(eval("p99 < 100", samples()).detail).contains("no load sample in this run");
        assertThat(eval("p99 < 100", samples()).status).isEqualTo(Status.NO_DATA);
    }

    @Test
    void errorRateIsPooledAndErrorsAreSummed() {
        List<Sample> s = samples("a", wrk(1, 2, 3, 1000, 5, 10), "b", wrk(1, 2, 3, 3000, 35, 10));
        Outcome r = eval("error_rate < 1%", s);
        assertThat(r.actual).isEqualTo(0.01);                                  // 40 / 4000, not the mean of 0.5% and 1.17%
        assertThat(r.status).isEqualTo(Status.FAIL);
        assertThat(r.endpoint).isNull();                                       // several cases
        assertThat(eval("error_rate <= 1%", s).status).isEqualTo(Status.PASS);
        assertThat(eval("errors < 41", s).status).isEqualTo(Status.PASS);
        assertThat(eval("errors < 40", s).actual).isEqualTo(40.0);
        Map<String, Object> zero = wrk(1, 2, 3, 0, 0, 0);
        assertThat(eval("error_rate < 1%", samples("z", zero)).status).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void avgIsRequestWeighted() {
        List<Sample> s = samples("a", wrk(10, 20, 30, 1000, 0, 1), "b", wrk(40, 50, 60, 3000, 0, 1));
        Outcome o = eval("avg < 33", s);
        assertThat(o.actual).isEqualTo(32.5);
        assertThat(o.status).isEqualTo(Status.PASS);
    }

    @Test
    void missingMetricsAreUnknownWithAHint() {
        Map<String, Object> bare = new LinkedHashMap<String, Object>();
        bare.put("tool", "wrk");
        bare.put("total_requests", 10);
        Outcome o = eval("p99 < 10", samples("x", bare));
        assertThat(o.status).isEqualTo(Status.UNKNOWN);
        assertThat(o.detail).contains("wrk did not report p99 for x").contains("latency=true");
        assertThat(eval("errors < 1", samples("x", bare)).status).isEqualTo(Status.UNKNOWN);
        assertThat(eval("avg < 1", samples("x", bare)).status).isEqualTo(Status.UNKNOWN);
        bare.put("lat_p99_ms", "NaN");                                         // garbage is missing, never a pass
        assertThat(eval("p99 < 10", samples("x", bare)).status).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void finalLossOnlyForMetricsMoreSamplesCannotRecover() {
        Sample bad = new Sample("a", wrk(10, 40, 900, 1000, 50, 5));
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("p99 < 100"), bad)).isTrue();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("rps > 10"), bad)).isTrue();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("errors < 10"), bad)).isTrue();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("errors > 100"), bad)).isFalse();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("error_rate < 1%"), bad)).isFalse();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("avg < 1"), bad)).isFalse();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("p95 < 60"), bad)).isTrue();          // estimate 517.8
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("p95 < 1000"), bad)).isFalse();
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("other: p99 < 100"), bad)).isFalse(); // other scope
        assertThat(SloEvaluator.finalLoss(SloThreshold.parse("p99 < 1000"), bad)).isFalse();
    }
}
