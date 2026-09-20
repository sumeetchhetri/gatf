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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ169: the run-scoped gate: lifecycle, CI files, report section, abort-early, exit code, no secrets in outputs. */
class SloGateTest {

    @TempDir
    File tmp;

    @AfterEach
    void reset() {
        SloGate.begin(null, null);
        System.clearProperty("gatf.reporters");
    }

    static SloConfig cfg(String t, Boolean abort, String onMissing) {
        SloConfig c = new SloConfig();
        c.setThresholds(t);
        c.setAbortEarly(abort);
        c.setOnMissing(onMissing);
        return c;
    }

    static List<Map<String, Object>> results(Map<String, Object> m) {
        List<Map<String, Object>> l = new ArrayList<Map<String, Object>>();
        l.add(m);
        return l;
    }

    static String run(SloVerdict v, int suiteRc, int[] rc) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        rc[0] = SloGate.exitCode(suiteRc, new PrintStream(b, true));
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    @Test
    void offWithoutThresholdsChangesNothing() {
        SloGate.begin(null, tmp.getPath());
        assertThat(SloGate.active()).isFalse();
        SloGate.record("a", "GET", "/x", results(SloEvaluatorTest.wrk(1, 2, 3, 10, 0, 1)));
        assertThat(SloGate.finish(tmp.getPath())).isNull();
        assertThat(SloGate.exitCode(0, null)).isEqualTo(0);
        assertThat(SloGate.exitCode(1, null)).isEqualTo(1);
        assertThat(tmp.list()).isEmpty();
        SloGate.begin(cfg("  ", true, null), tmp.getPath());
        assertThat(SloGate.active()).isFalse();
    }

    @Test
    void badConfigFailsAtBegin() {
        assertThatThrownBy(() -> SloGate.begin(cfg("p95 < 3%", null, null), tmp.getPath())).hasMessageContaining("unit '%'");
        assertThatThrownBy(() -> SloGate.begin(cfg("p95 < 3", null, "maybe"), tmp.getPath())).hasMessageContaining("onMissing");
    }

    /** The card's accept case through the gate: same results, loose -> exit 0, tight p95 -> exit 3 with the breach listed. */
    @Test
    void sameRunLooseThenTightP95() throws Exception {
        int[] rc = new int[1];
        SloGate.begin(cfg("p95 < 200ms; error_rate < 1%", null, null), tmp.getPath());
        SloGate.record("orders", "GET", "/orders", results(SloEvaluatorTest.vegeta()));
        SloVerdict loose = SloGate.finish(null);
        assertThat(loose.breached()).isFalse();
        assertThat(run(loose, 0, rc)).contains("SLO: 2 threshold(s) met");
        assertThat(rc[0]).isEqualTo(0);

        SloGate.begin(cfg("p95 < 20ms", null, null), tmp.getPath());
        SloGate.record("orders", "GET", "/orders", results(SloEvaluatorTest.vegeta()));
        SloVerdict tight = SloGate.finish(null);
        String out = run(tight, 0, rc);
        assertThat(rc[0]).isEqualTo(3);
        assertThat(out).contains("SLO: 1 of 1 threshold(s) breached").contains("p95 < 20ms: actual 50ms (orders) FAIL")
                .contains("Exit 3: SLO thresholds breached");
        Map<?, ?> js = new ObjectMapper().readValue(new File(tmp, "gatf-slo.json"), Map.class);
        assertThat(js.get("passed")).isEqualTo(false);
        assertThat((List<?>) js.get("breaches")).hasSize(1);
        assertThat(new String(Files.readAllBytes(new File(tmp, "gatf-slo-junit.xml").toPath()), StandardCharsets.UTF_8))
                .contains("<failure message=\"p95 &lt; 20ms: actual 50ms (orders) FAIL\"");
    }

    @Test
    void reportersPropertySelectsTheFiles() throws Exception {
        System.setProperty("gatf.reporters", "junit");
        SloGate.begin(cfg("p95 < 20ms", null, null), tmp.getPath());
        SloGate.record("orders", null, null, results(SloEvaluatorTest.vegeta()));
        SloGate.finish(null);
        assertThat(new File(tmp, "gatf-slo-junit.xml")).exists();
        assertThat(new File(tmp, "gatf-slo.json")).doesNotExist();
        new File(tmp, "gatf-slo-junit.xml").delete();
        System.setProperty("gatf.reporters", "none");
        SloGate.begin(cfg("p95 < 20ms", null, null), tmp.getPath());
        SloGate.record("orders", null, null, results(SloEvaluatorTest.vegeta()));
        assertThat(SloGate.finish(null).breached()).isTrue();                 // the verdict stands without files
        assertThat(tmp.list()).isEmpty();
    }

    @Test
    void reportSidecarsGetAnSloSection() throws Exception {
        ObjectMapper om = new ObjectMapper();
        File rep = new File(tmp, "rep");
        rep.mkdirs();
        Map<String, Object> idx = new LinkedHashMap<String, Object>();
        idx.put("type", "api-index");
        idx.put("suiteStats", Map.of("totalTestCount", 1));
        om.writeValue(new File(rep, "index.data.json"), idx);
        om.writeValue(new File(rep, "x-report.data.json"), Map.of("type", "api-report"));
        Files.write(new File(rep, "broken.data.json").toPath(), "{not json".getBytes(StandardCharsets.UTF_8));
        SloGate.begin(cfg("p95 < 20ms", null, null), new File(tmp, "out").getPath());
        SloGate.record("orders", null, null, results(SloEvaluatorTest.vegeta()));
        SloGate.finish(rep.getPath());
        Map<?, ?> d = om.readValue(new File(rep, "index.data.json"), Map.class);
        assertThat(d.get("suiteStats")).isEqualTo(Map.of("totalTestCount", 1));      // existing data untouched
        assertThat(((Map<?, ?>) d.get("slo")).get("passed")).isEqualTo(false);
        assertThat(om.readValue(new File(rep, "x-report.data.json"), Map.class)).doesNotContainKey("slo");   // per-file page

        new File(rep, "index.data.json").delete();                                    // a single-file run's entry page
        om.writeValue(new File(rep, "index.data.json"), Map.of("type", "api-report"));
        File lr = new File(rep, "LRun-index.data.json");
        om.writeValue(lr, Map.of("type", "load-report"));
        SloGate.begin(cfg("p95 < 200ms", null, null), new File(tmp, "out").getPath());
        SloGate.record("orders", null, null, results(SloEvaluatorTest.vegeta()));
        SloGate.finish(rep.getPath());
        assertThat(((Map<?, ?>) om.readValue(new File(rep, "index.data.json"), Map.class).get("slo")).get("passed")).isEqualTo(true);
        assertThat(((Map<?, ?>) om.readValue(lr, Map.class).get("slo")).get("passed")).isEqualTo(true);
        assertThat(new String(Files.readAllBytes(new File(rep, "broken.data.json").toPath()), StandardCharsets.UTF_8)).isEqualTo("{not json");
    }

    @Test
    void abortEarlyIsOptInAndStopsOnAFinalLoss() {
        SloGate.begin(cfg("p99 < 100ms; error_rate < 1%", null, null), tmp.getPath());
        SloGate.record("slow", null, null, results(SloEvaluatorTest.wrk(10, 40, 900, 1000, 0, 1)));
        assertThat(SloGate.abortRequested()).isFalse();                        // not opted in

        SloGate.begin(cfg("error_rate < 1%; p99 < 100ms", true, null), tmp.getPath());
        SloGate.record("noisy", null, null, results(SloEvaluatorTest.wrk(10, 40, 90, 1000, 500, 1)));
        assertThat(SloGate.abortRequested()).isFalse();                        // error_rate can still be diluted
        SloGate.record("slow", null, null, results(SloEvaluatorTest.wrk(10, 40, 900, 1000, 0, 1)));
        assertThat(SloGate.abortRequested()).isTrue();
        assertThat(SloGate.abortReason()).isEqualTo("Skipped: SLO abort-early, threshold already breached: p99 < 100ms (slow)");
        SloVerdict v = SloGate.finish(null);
        assertThat(v.abortedBy).isEqualTo("p99 < 100ms (slow)");
        assertThat(v.toMap().get("abortedBy")).isEqualTo("p99 < 100ms (slow)");
        assertThat(SloGate.abortRequested()).isFalse();                        // the run is over
        assertThat(SloGate.active()).isFalse();
        assertThat(SloGate.lastVerdict()).isSameAs(v);
    }

    @Test
    void noSecretsInAnyOutput() throws Exception {
        Map<String, Object> r = SloEvaluatorTest.wrk(10, 40, 900, 1000, 0, 1);
        r.put("Authorization", "Bearer sk-live-abc123");                       // engine-specific keys are never kept
        r.put("cmd", "wrk -H 'X-Api-Key: hunter2' http://u:pw@h/x?token=s3cr3t");
        SloGate.begin(cfg("p99 < 100ms", true, null), tmp.getPath());
        SloGate.record(null, "get", "http://user:pass@h/orders?token=s3cr3t#frag", results(r));
        SloGate.record("login token=abc123 Bearer xyz789", null, null, results(r));
        SloVerdict v = SloGate.finish(null);
        int[] rc = new int[1];
        StringBuilder all = new StringBuilder(run(v, 0, rc));
        all.append(v.junitXml()).append(v.toMap()).append(v.githubAnnotations()).append(v.abortedBy);
        for (File f : tmp.listFiles()) all.append(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        String s = all.toString();
        for (String secret : new String[] { "s3cr3t", "user:pass", "sk-live", "hunter2", "abc123", "xyz789" }) {
            assertThat(s).doesNotContain(secret);
        }
        assertThat(s).contains("GET http://***@h/orders").doesNotContain("frag");
    }

    /** Verifier round 1, MAJOR 3: a run that throws before finish leaves nothing behind. */
    @Test
    void endClearsTheGateAfterARunThatThrew() {
        SloGate.begin(cfg("p99 < 100ms", true, null), tmp.getPath());
        SloGate.record("slow", null, null, results(SloEvaluatorTest.wrk(10, 40, 900, 1000, 0, 1)));
        assertThat(SloGate.abortRequested()).isTrue();
        SloGate.end();                                                         // the executor's finally, no finish
        assertThat(SloGate.abortRequested()).isFalse();
        assertThat(SloGate.active()).isFalse();
        SloGate.record("later", null, null, results(SloEvaluatorTest.wrk(10, 40, 900, 1000, 0, 1)));
        assertThat(SloGate.finish(null)).isNull();
    }

    @Test
    void labels() {
        assertThat(SloGate.label(" orders ", "GET", "/x")).isEqualTo("orders");
        assertThat(SloGate.label("", "post", "/api/a?x=1")).isEqualTo("POST /api/a");
        assertThat(SloGate.label(null, null, null)).isEqualTo("(unnamed case)");
    }

    @Test
    void sloRedactMasksCommonShapes() {
        assertThat(SloRedact.mask("https://a:b@h/p")).isEqualTo("https://***@h/p");
        assertThat(SloRedact.mask("api_key=xyz&q=1")).isEqualTo("api_key=***&q=1");
        assertThat(SloRedact.mask("password: hunter2")).isEqualTo("password: ***");
        assertThat(SloRedact.mask("Bearer abc.def")).isEqualTo("Bearer ***");
        assertThat(SloRedact.mask("orders")).isEqualTo("orders");
        assertThat(SloRedact.mask(null)).isNull();
    }
}
