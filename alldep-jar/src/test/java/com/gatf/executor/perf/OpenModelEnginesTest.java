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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.PerformanceConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ168 R2: a ramp → constant → spike scenario through the REAL executors (wperfk, wrk2, vegeta, autocannon) against
 * fake engine binaries that answer like the real tools at a fixed fraction of the requested rate and log their argv.
 */
class OpenModelEnginesTest {

    @TempDir
    File tmp;
    File log;
    AcceptanceTestContext ctx;

    // achieved = rate * factor, so the summary must show the stage within 10 %
    static final String WPERFK = "#!/bin/sh\necho \"$*\" >> LOG\nR=0; D=10; J=0; prev=\nfor a in \"$@\"; do\n"
            + "  case \"$prev\" in -R) R=$a;; -d) D=${a%s};; esac\n  [ \"$a\" = \"--json\" ] && J=1\n  prev=$a\ndone\n"
            + "if [ $J = 1 ]; then\n  echo \"wperfk: rate mode, ${D}s\" >&2\n"
            + "  awk -v r=$R -v d=$D 'BEGIN{a=r*0.97; printf \"{\\\"tool\\\":\\\"wperfk\\\",\\\"mode\\\":\\\"rate\\\",\\\"rate\\\":%d,\\\"requests\\\":%d,\\\"requests_per_sec\\\":%.2f,"
            + "\\\"runtime_us\\\":%d,\\\"errors\\\":{\\\"total\\\":0,\\\"connect\\\":0,\\\"read\\\":0,\\\"write\\\":0,\\\"timeout\\\":0,\\\"status\\\":0,\\\"mismatch\\\":0},"
            + "\\\"latency_unit\\\":\\\"us\\\",\\\"latency\\\":{\\\"mean\\\":1500,\\\"p50\\\":1200,\\\"p90\\\":2500,\\\"p99\\\":7000,\\\"max\\\":9000}}\\n\", r, a*d, a, d*1000000}'\n"
            + "else\n  printf 'Running %ss test @ x\\n  1 threads and 10 connections\\n  1000 requests in 1.00s, 1.00KB read\\nRequests/sec:   1234.00\\nTransfer/sec:  1.00KB\\n' $D\nfi\n";

    static final String WRK2 = "#!/bin/sh\necho \"$*\" >> LOG\nR=0; D=10; prev=\nfor a in \"$@\"; do\n"
            + "  case \"$prev\" in -R) R=$a;; -d) D=${a%s};; esac\n  prev=$a\ndone\n"
            + "awk -v r=$R -v d=$D 'BEGIN{a=r*0.99; printf \"Running %ds test @ x\\n  1 threads and 10 connections\\n"
            + "    Latency     1.20ms  300.00us   5.00ms   80.00%%\\n  %d requests in %d.00s, 30.00KB read\\nRequests/sec:     %.2f\\nTransfer/sec:     10.00KB\\n\", d, a*d, d, a}'\n";

    static final String VEGETA = "#!/bin/sh\necho \"$*\" >> LOG\ncase \"$1\" in\nattack)\n  R=0; D=10; O=; prev=\n  for a in \"$@\"; do\n"
            + "    case \"$prev\" in -rate) R=$a;; -duration) D=${a%s};; -output) O=$a;; esac\n    prev=$a\n  done\n  echo \"$R $D\" > \"$O\";;\n"
            + "report)\n  if [ \"$2\" = \"-type=json\" ]; then\n    read R D < \"$3\"\n"
            + "    awk -v r=$R -v d=$D 'BEGIN{a=r*0.98; n=int(a*d); printf \"{\\\"requests\\\":%d,\\\"rate\\\":%.2f,\\\"throughput\\\":%.2f,\\\"duration\\\":%d,\\\"wait\\\":1000000,"
            + "\\\"latencies\\\":{\\\"mean\\\":2000000,\\\"50th\\\":1500000,\\\"90th\\\":3000000,\\\"99th\\\":5000000,\\\"max\\\":9000000},\\\"status_codes\\\":{\\\"200\\\":%d}}\\n\", n, a, a, d*1000000000, n}'\n"
            + "  else\n    echo 'Requests      [total, rate]  (fake text report)'\n  fi;;\nesac\n";

    static final String AUTOCANNON = "#!/bin/sh\necho \"$*\" >> LOG\nR=0; D=10; prev=\nfor a in \"$@\"; do\n"
            + "  case \"$prev\" in --overallRate) R=$a;; -d) D=$a;; esac\n  prev=$a\ndone\n"
            + "awk -v r=$R -v d=$D 'BEGIN{a=r*0.95; printf \"{\\\"requests\\\":{\\\"total\\\":%d,\\\"average\\\":%.2f},\\\"latency\\\":{\\\"average\\\":1.5,\\\"p50\\\":1,\\\"p90\\\":2,"
            + "\\\"p99\\\":4,\\\"max\\\":9},\\\"errors\\\":0,\\\"1xx\\\":0,\\\"4xx\\\":0,\\\"5xx\\\":0}\\n\", a*d, a}'\n";

    private String fake(String name, String body) throws Exception {
        File f = new File(tmp, name);
        Files.write(f.toPath(), body.replace("LOG", log.getAbsolutePath()).getBytes(StandardCharsets.UTF_8));
        assertTrue(f.setExecutable(true));
        return f.getAbsolutePath();
    }

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase().contains("win"), "fake engines are POSIX shell scripts");
        log = new File(tmp, "argv.log");
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setTestCasesBasePath(tmp.getAbsolutePath());
        cfg.setWperfkPath(fake("wperfk", WPERFK));
        cfg.setWrk2Path(fake("wrk2", WRK2));
        cfg.setVegetaPath(fake("vegeta", VEGETA));
        cfg.setAutocannonPath(fake("autocannon", AUTOCANNON));
        ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(cfg);
    }

    private static TestCase tc(String engine, LoadStage... stages) {
        TestCase tc = new TestCase();
        tc.setName("GET /items");
        tc.setSourcefileName("flow-load.xml");
        tc.setMethod("GET");
        tc.setBaseUrl("http://127.0.0.1:9");
        tc.setUrl("/items");
        tc.setAurl("http://127.0.0.1:9/items");
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Cookie", "sid=s3cr3t-session-value");
        tc.setHeaders(h);
        PerformanceConfig pc = new PerformanceConfig();
        pc.setType(engine);
        pc.setConnections(20);
        pc.setStages(stages.length == 0 ? null : new ArrayList<LoadStage>(Arrays.asList(stages)));
        tc.setPerfConfig(pc);
        return tc;
    }

    private List<String> argv() throws Exception {
        return log.exists() ? Files.readAllLines(log.toPath(), StandardCharsets.UTF_8) : new ArrayList<String>();
    }

    @Test
    void rampConstantSpikeOnEveryRateEngineLandsWithinTenPercent() throws Exception {
        for (String e : OpenModelArgs.ENGINES) {
            log.delete();
            TestCase tc = tc(e, LoadStage.of("ramp", 2, 10, 50), new LoadStage("constant", 2, 50), new LoadStage("spike", 1, 200));
            TestCaseReport tcr = new TestCaseReport();
            PerfEngines.forType(ctx, e).execute(ctx, tc, tcr, false);
            assertEquals(TestStatus.Success.status, tcr.getStatus(), e + ": " + tcr.getErrorText() + "\n" + tcr.getResponseContent());
            List<Map<String, Object>> rows = tcr.getPerfResult();
            assertEquals(4, rows.size(), e);   // ramp 20/s + 40/s, constant 50/s, spike 200/s
            for (Map<String, Object> r : rows) {
                assertEquals(true, r.get("stage_rate_ok"), e + " " + r);
                assertTrue(((Number) r.get("achieved_rps")).doubleValue() > 0, e + " " + r);
                assertTrue(r.containsKey("total_requests") && r.containsKey("rps"), e + " normalised: " + r);
            }
            assertEquals(Arrays.asList(1, 1, 2, 3), Arrays.asList(rows.get(0).get("stage"), rows.get(1).get("stage"), rows.get(2).get("stage"),
                    rows.get(3).get("stage")));
            assertEquals(200, rows.get(3).get("target_rps"));
            String text = tcr.getResponseContent();
            assertTrue(text.startsWith("Open-model stages on " + e), text);
            assertFalse(text.contains("s3cr3t-session-value"), e + " leaks the cookie:\n" + text);
            String calls = String.join("\n", argv());
            switch (e) {
                case "wperfk":
                    assertTrue(calls.contains("-R 20 -d 1s") && calls.contains("-R 200 -d 1s"), calls);
                    assertEquals(4, argv().stream().filter(l -> l.contains("--json")).count(), calls);
                    assertEquals("wperfk", rows.get(0).get("tool"));
                    assertEquals(19.4, ((Number) rows.get(0).get("achieved_rps")).doubleValue(), 0.01);
                    assertTrue(text.contains("stderr: ") && text.contains("wperfk: rate mode"), text);   // a note, not a failure
                    break;
                case "wrk2":
                    assertTrue(calls.contains("-R 40 -d 1s") && calls.contains("-R 50 -d 2s"), calls);
                    assertEquals(49.5, ((Number) rows.get(2).get("achieved_rps")).doubleValue(), 0.01);
                    break;
                case "vegeta":
                    assertTrue(calls.contains("-duration 2s -rate 50") && calls.contains("-duration 1s -rate 200"), calls);
                    assertEquals(196.0, ((Number) rows.get(3).get("achieved_rps")).doubleValue(), 0.01);
                    break;
                default:
                    assertTrue(calls.contains("--overallRate 20 -d 1") && calls.contains("--overallRate 200 -d 1"), calls);
                    assertFalse(calls.contains(" -R "), calls);
                    break;
            }
        }
    }

    @Test
    void wrkIsRefusedAndNothingRuns() {
        IllegalArgumentException x = assertThrows(IllegalArgumentException.class,
                () -> PerfEngines.forType(ctx, "wrk").execute(ctx, tc("wrk", new LoadStage("constant", 1, 10)), new TestCaseReport(), false));
        assertTrue(x.getMessage().contains("wrk is closed-loop"), x.getMessage());
        assertFalse(log.exists());
    }

    @Test
    void withoutStagesWperfkRunsAsBeforeTextOutputNoJson() throws Exception {
        TestCaseReport tcr = new TestCaseReport();
        PerfEngines.forType(ctx, "wperfk").execute(ctx, tc("wperfk"), tcr, false);
        assertEquals(TestStatus.Success.status, tcr.getStatus(), tcr.getErrorText());
        String call = argv().get(0);
        assertFalse(call.contains("--json") || call.contains("-R"), call);
        assertTrue(call.startsWith("-c 20 -d 10s -t 10 -s "), call);   // the cookie makes a Lua script, as before
        assertEquals(new java.math.BigDecimal("1234.00"), tcr.getPerfResult().get(0).get("req_sec_tot"));
        assertFalse(tcr.getPerfResult().get(0).containsKey("stage"));
    }
}
