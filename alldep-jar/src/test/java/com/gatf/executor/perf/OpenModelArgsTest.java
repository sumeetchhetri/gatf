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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.PerformanceConfig;

/** Δ168: the pure stage → engine mapper. */
class OpenModelArgsTest {

    private static OpenModelPlan.Segment seg(int rate, int secs) {
        return OpenModelPlan.plan(Arrays.asList(new LoadStage("constant", secs, rate))).get(0);
    }

    @Test
    void eachRateEngineGetsItsOwnFlagsWperfkFirst() {
        assertEquals("wperfk", OpenModelArgs.ENGINES.get(0));
        OpenModelPlan.Segment g = seg(250, 7);
        assertEquals(Arrays.asList("-R", "250", "-d", "7s", "--json"), OpenModelArgs.rateFlags("wperfk", g));
        assertEquals(Arrays.asList("-R", "250", "-d", "7s"), OpenModelArgs.rateFlags("wrk2", g));
        assertEquals(Arrays.asList("-rate", "250", "-duration", "7s"), OpenModelArgs.rateFlags("vegeta", g));
        assertEquals(Arrays.asList("--overallRate", "250", "-d", "7"), OpenModelArgs.rateFlags("autocannon", g));
    }

    @Test
    void closedLoopAndPluginEnginesAreRefusedNeverRunClosedLoop() {
        assertFalse(OpenModelArgs.supports("wrk"));
        assertFalse(OpenModelArgs.supports("acme"));
        assertFalse(OpenModelArgs.supports(null));
        String wrk = OpenModelArgs.refusal("wrk");
        assertTrue(wrk.startsWith("perfConfig.type 'wrk' cannot run perfConfig.stages: wrk is closed-loop"), wrk);
        assertTrue(wrk.contains("Use wperfk (the default), wrk2, vegeta or autocannon"), wrk);
        assertTrue(OpenModelArgs.refusal("acme").contains("a plugin engine has no rate mapping"));
        assertThrows(IllegalArgumentException.class, () -> OpenModelArgs.rateFlags("wrk", seg(1, 1)));
    }

    @Test
    void aSegmentConfigCopiesTheCaseAndTakesTheSegmentsRateAndDuration() {
        PerformanceConfig pc = new PerformanceConfig();
        pc.setType("vegeta");
        pc.setConnections(40);
        pc.setThreads(4);
        pc.setRate(5);
        pc.setDurationSeconds(99);
        pc.setTimeout(3);
        pc.setLatency(true);
        pc.setFilePath("body.json");
        pc.setExtras("closed=1,plot=1");
        pc.setStages(new ArrayList<LoadStage>(Arrays.asList(new LoadStage("constant", 7, 250))));
        PerformanceConfig s = OpenModelArgs.segmentConfig(pc, seg(250, 7));
        assertTrue(OpenModelArgs.isSegment(s));
        assertFalse(OpenModelArgs.isSegment(pc));
        assertEquals("vegeta", s.getType());
        assertEquals(40, s.getConnections());
        assertEquals(4, s.getThreads());
        assertEquals(250, s.getRate());
        assertEquals(7, s.getDurationSeconds());
        assertEquals(3, s.getTimeout());
        assertTrue(s.isLatency());
        assertEquals("body.json", s.getFilePath());
        assertEquals(",plot=1", s.getExtras());   // closed=1 would make vegeta ignore the rate
        assertNull(s.getStages());
        assertEquals(1, pc.getStages().size());    // the case's own config is untouched
        assertEquals(5, pc.getRate());
        assertNull(OpenModelArgs.stripClosed("closed=1"));
        assertEquals("plot=1", OpenModelArgs.stripClosed("plot=1"));
        assertEquals("plot=1 x", OpenModelArgs.stripClosed("closed=1 plot=1 x"));
        assertEquals("notclosed=1", OpenModelArgs.stripClosed("notclosed=1"));
    }

    @Test
    void theWrkFamilyAndAutocannonArgvAreUnchangedOutsideStages() {
        PerformanceConfig pc = new PerformanceConfig();
        pc.setRate(300);
        for (String t : new String[] { "wrk", "wrk2", "wperfk" }) assertEquals(PerfArgs.wrk(t, pc), OpenModelArgs.wrkFamily(t, pc));
        List<String> wp = OpenModelArgs.wrkFamily("wperfk", OpenModelArgs.segmentConfig(pc, seg(120, 4)));
        assertEquals(Arrays.asList("-c", "10", "-R", "120", "-d", "4s", "-t", "10", "--json"), wp);
        List<String> w2 = OpenModelArgs.wrkFamily("wrk2", OpenModelArgs.segmentConfig(pc, seg(120, 4)));
        assertEquals(Arrays.asList("-c", "10", "-R", "120", "-d", "4s", "-t", "10", "--u_latency"), w2);
        List<String> ac = PerfArgs.autocannon("GET", "http://h/", null, null, 0, 0, 120, 4, 0);
        assertEquals(ac, OpenModelArgs.autocannon(pc, ac));
        List<String> acs = OpenModelArgs.autocannon(OpenModelArgs.segmentConfig(pc, seg(120, 4)), ac);
        assertTrue(String.join(" ", acs).contains("--overallRate 120 -d 4"), String.join(" ", acs));
        assertFalse(acs.contains("-R"));
    }
}
