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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import com.gatf.executor.perf.slo.SloEvaluator.Outcome;

/** Δ169: exit codes and the CI renderings (JUnit XML, JSON map, GitHub annotations, console). */
class SloVerdictTest {

    static SloVerdict verdict(String thresholds, boolean ignoreMissing, String abortedBy) {
        List<SloEvaluator.Sample> s = SloEvaluatorTest.samples("orders <&\"'>", SloEvaluatorTest.wrk(10, 40, 900, 1000, 3, 50));
        List<Outcome> o = SloEvaluator.evaluate(SloThreshold.parseAll(thresholds), s);
        return new SloVerdict(o, ignoreMissing, abortedBy, s.size());
    }

    @Test
    void exitCodes() {
        SloVerdict pass = verdict("p99 < 1s", false, null);
        SloVerdict fail = verdict("p99 < 100ms", false, null);
        assertThat(pass.breached()).isFalse();
        assertThat(pass.exitCode(0)).isEqualTo(0);
        assertThat(fail.exitCode(0)).isEqualTo(SloVerdict.EXIT_SLO_BREACH).isEqualTo(3);
        assertThat(fail.exitCode(1)).isEqualTo(1);                                     // a failed suite keeps 1
        assertThat(pass.exitCode(1)).isEqualTo(1);
    }

    @Test
    void unknownFailsUnlessIgnored() {
        java.util.Map<String, Object> bare = new java.util.LinkedHashMap<String, Object>();
        bare.put("tool", "wrk");
        bare.put("total_requests", 10);
        List<Outcome> o = SloEvaluator.evaluate(SloThreshold.parseAll("p99 < 10"), SloEvaluatorTest.samples("x", bare));
        assertThat(new SloVerdict(o, false, null, 1).breached()).isTrue();          // latency=false: no p99
        assertThat(new SloVerdict(o, true, null, 1).breached()).isFalse();
        assertThat(new SloVerdict(o, true, null, 1).consoleLines().get(0)).isEqualTo("SLO: 0 threshold(s) met, 1 not evaluated");
    }

    /** Verifier round 1, MAJOR 2: a --grep / shard slice without load cases must not exit 3. */
    @Test
    void noLoadSampleIsNeverABreach() {
        List<Outcome> o = SloEvaluator.evaluate(SloThreshold.parseAll("p99 < 1us; orders: rps > 1"), new java.util.ArrayList<SloEvaluator.Sample>());
        SloVerdict v = new SloVerdict(o, false, null, 0);
        assertThat(v.breached()).isFalse();
        assertThat(v.exitCode(0)).isEqualTo(0);
        assertThat(v.consoleLines()).containsExactly("SLO: 0 threshold(s) met, 2 not evaluated",
                "  p99 < 1us: actual n/a NO_DATA - no load sample in this run",
                "  orders: rps > 1: actual n/a NO_DATA - no load sample matched 'orders'");
        assertThat(v.junitXml()).contains("skipped=\"2\"").doesNotContain("<failure");
    }

    @Test
    void junitXmlIsWellFormedAndListsBreaches() throws Exception {
        SloVerdict v = verdict("p99 < 100ms; rps >= 10; nomatch: p95 < 60ms", true, "p99 < 100ms (orders)");
        String x = v.junitXml();
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(x.getBytes(StandardCharsets.UTF_8)));
        assertThat(d.getElementsByTagName("testcase").getLength()).isEqualTo(3);
        assertThat(d.getElementsByTagName("failure").getLength()).isEqualTo(1);
        assertThat(d.getElementsByTagName("skipped").getLength()).isEqualTo(1);
        assertThat(d.getElementsByTagName("failure").item(0).getAttributes().getNamedItem("message").getNodeValue())
                .isEqualTo("p99 < 100ms: actual 900ms (orders <&\"'>) FAIL");
        assertThat(x).contains("aborted early: p99 &lt; 100ms (orders)");
    }

    @Test
    void mapAndAnnotations() {
        SloVerdict v = verdict("p99 < 100ms; rps >= 10", false, null);
        Map<String, Object> m = v.toMap();
        assertThat(m.get("passed")).isEqualTo(false);
        assertThat((List<?>) m.get("breaches")).hasSize(1);
        assertThat((List<?>) m.get("thresholds")).hasSize(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) ((List<?>) m.get("breaches")).get(0);
        assertThat(b).containsEntry("metric", "p99").containsEntry("actualText", "900ms").containsEntry("limitText", "100ms")
                .containsEntry("status", "FAIL").containsEntry("breach", true);
        assertThat(v.githubAnnotations()).containsExactly("::error title=SLO breach::p99 < 100ms: actual 900ms (orders <&\"'>) FAIL");
        assertThat(SloVerdict.gh("a%b\nc\r")).isEqualTo("a%25b%0Ac%0D");
        assertThat(v.consoleLines().get(0)).isEqualTo("SLO: 1 of 2 threshold(s) breached");
        assertThat(verdict("rps >= 10", false, null).consoleLines()).containsExactly("SLO: 1 threshold(s) met");
    }
}
