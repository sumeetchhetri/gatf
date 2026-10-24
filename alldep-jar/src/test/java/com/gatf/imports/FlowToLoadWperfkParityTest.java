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
package com.gatf.imports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.PerformanceConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.perf.OpenModelArgs;
import com.gatf.executor.perf.PerfArgs;

/**
 * Δ203: what "load-test this flow" sets up is what wperfk (and the rest of the wrk family) runs. Each step's perf config
 * goes through the executor's own builders ({@link OpenModelArgs#wrkFamily}, which is {@link PerfArgs#wrk} without
 * stages, and {@link PerfArgs#lua} for the request), and the flags must say: users as connections, the duration, never
 * more threads than connections, and a rate only when one was asked for (wrk2 always has one).
 */
class FlowToLoadWperfkParityTest {

    private static String har() throws Exception {
        try (InputStream in = FlowToLoadWperfkParityTest.class.getResourceAsStream("/imports/recording.har")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static String flag(List<String> args, String f) {
        int i = args.indexOf(f);
        return i < 0 || i + 1 >= args.size() ? null : args.get(i + 1);
    }

    @Test
    void everyStepRunsWithTheFlowsUsersDurationAndRate() throws Exception {
        for (String engine : FlowToLoad.WRK_FAMILY) {
            for (int users : new int[] { 1, 4, 10, 50, 100_000 }) {
                for (int rate : new int[] { 0, 25 }) {
                    FlowToLoad.Options o = FlowToLoad.Options.of(String.valueOf(users), "45s", String.valueOf(rate), engine);
                    ImportResult r = FlowToLoad.convert(har(), "checkout", null, o);
                    String what = engine + " users=" + users + " rate=" + rate;
                    for (TestCase tc : r.testCases) {
                        PerformanceConfig pc = tc.getPerfConfig();
                        List<String> args = OpenModelArgs.wrkFamily(engine, pc);
                        assertEquals(PerfArgs.wrk(engine, pc), args, what + ": a flow step is not a stage segment (no --json)");
                        assertEquals(String.valueOf(users), flag(args, "-c"), what);
                        assertEquals("45s", flag(args, "-d"), what);
                        int threads = Integer.parseInt(flag(args, "-t"));
                        assertEquals(Math.min(10, users), threads, what);
                        assertTrue(threads <= users, what + ": wrk refuses more threads than connections");
                        String expectRate = engine.equals("wrk") ? null : rate > 0 ? String.valueOf(rate) : engine.equals("wrk2") ? "1000" : null;
                        assertEquals(expectRate, flag(args, "-R"), what);
                        assertEquals(null, pc.getExtras(), what + ": the closed-loop extras are vegeta's only");
                    }
                    assertEquals(engine + " " + String.join(" ", PerfArgs.wrk(engine, r.testCases.get(0).getPerfConfig())) + " [-s <step>.lua] <step url>",
                            r.stats.get("engineArgs"), what);
                    // plain wrk cannot take the rate: the report says so instead of dropping it silently
                    assertEquals(engine.equals("wrk") && rate > 0, r.unsupported.stream().anyMatch(u -> u.reason.startsWith("wrk has no rate flag")), what);
                    // the concurrent-users replay uses the same users and duration
                    assertEquals(users, r.loadConfig.get("concurrentUserSimulationNum"), what);
                    assertEquals(45_000L, r.loadConfig.get("loadTestingTime"), what);
                }
            }
        }
    }

    @Test
    void eachStepsRequestReachesTheLuaScript() throws Exception {
        ImportResult r = FlowToLoad.convert(har(), "checkout", null, null);
        TestCase login = r.testCases.get(1);
        assertEquals("POST /login", login.getName());
        String lua = PerfArgs.lua(login.getMethod(), login.getHeaders(), login.getContent());
        assertTrue(lua.startsWith("wrk.method = \"POST\"\n"), lua);
        assertTrue(lua.contains("wrk.headers[\"Cookie\"] = \"a=1\""), lua);   // the session cookie is kept: wperfk has no cookie jar
        assertTrue(lua.contains("wrk.headers[\"Content-Type\"]"), lua);
        assertTrue(lua.contains("wrk.body = \""), lua);
    }

    @Test
    void aMultipartStepSaysItsLoadRunsWithoutTheBody() throws Exception {
        ImportResult r = FlowToLoad.convert(har(), "checkout", null, null);
        TestCase upload = r.testCases.get(4);
        assertEquals("POST /upload", upload.getName());
        assertFalse(upload.getMultipartContent().isEmpty());
        assertTrue(r.unsupported.stream().anyMatch(u -> u.construct.equals("POST /upload") && u.reason.startsWith("multipart body: wperfk sends no multipart body")),
                r.unsupported.toString());
        assertEquals(1, r.unsupported.stream().filter(u -> u.construct.equals("POST /upload")).count(), r.unsupported.toString());
    }

    @Test
    void otherEnginesHaveNoWrkArgs() throws Exception {
        for (String engine : new String[] { "vegeta", "autocannon" }) {
            ImportResult r = FlowToLoad.convert(har(), "checkout", null, FlowToLoad.Options.of("5", "10", "", engine));
            assertFalse(r.stats.containsKey("engineArgs"), engine);
        }
    }
}
