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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ168: stages → constant-rate segments. */
class OpenModelPlanTest {

    private static List<String> show(List<OpenModelPlan.Segment> p) {
        List<String> l = new ArrayList<String>();
        for (OpenModelPlan.Segment g : p) l.add(g.stage + ":" + g.type + ":" + g.index + ":" + g.rate + "x" + g.seconds);
        return l;
    }

    @Test
    void constantAndSpikeAreOneSegment() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(new LoadStage("constant", 30, 100), new LoadStage("SPIKE", 5, 900)));
        assertEquals(Arrays.asList("1:constant:1:100x30", "2:spike:1:900x5"), show(p));
        assertEquals(100d, OpenModelPlan.targetRps(p, 1));
        assertEquals(900d, OpenModelPlan.targetRps(p, 2));
        assertEquals(2, OpenModelPlan.stageCount(p));
    }

    @Test
    void rampIsSampledAtSegmentMidpointsSoTheRequestCountIsExact() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(LoadStage.of("ramp", 60, 10, 110)));
        assertEquals(OpenModelPlan.RAMP_SEGMENTS, p.size());
        int secs = 0;
        long req = 0;
        for (OpenModelPlan.Segment g : p) {
            assertEquals(6, g.seconds);
            secs += g.seconds;
            req += (long) g.rate * g.seconds;
        }
        assertEquals(60, secs);
        assertEquals(15, p.get(0).rate);    // 10 + 100 * 3/60
        assertEquals(105, p.get(9).rate);   // 10 + 100 * 57/60
        assertEquals(60 * 60, req);         // the ideal ramp: (10 + 110) / 2 * 60
        assertEquals(60d, OpenModelPlan.targetRps(p, 1));
    }

    @Test
    void aShortRampHasOneSecondSegmentsAndUnevenSplitsKeepTheTotal() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(LoadStage.of("ramp", 3, 1, 4)));
        assertEquals(Arrays.asList("1:ramp:1:2x1", "1:ramp:2:3x1", "1:ramp:3:4x1"), show(p));
        assertEquals(Arrays.toString(new int[] { 2, 2, 2, 1, 1, 1, 1, 1, 1, 1 }), Arrays.toString(OpenModelPlan.split(13, 10)));
        assertEquals(13, OpenModelPlan.seconds(OpenModelPlan.plan(Arrays.asList(LoadStage.of("ramp", 13, 1, 50))), 1));
    }

    @Test
    void stepRunsStairsFromFromToRate() {
        LoadStage s = LoadStage.of("step", 8, 100, 400);
        s.setSteps(4);
        assertEquals(Arrays.asList("1:step:1:100x2", "1:step:2:200x2", "1:step:3:300x2", "1:step:4:400x2"),
                show(OpenModelPlan.plan(Arrays.asList(s))));
        LoadStage d = LoadStage.of("step", 4, 10, 40);   // steps default 4
        assertEquals(4, OpenModelPlan.plan(Arrays.asList(d)).size());
    }

    @Test
    void fromDefaultsToThePreviousStagesRateThenOne() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(new LoadStage("ramp", 2, 100), new LoadStage("constant", 3, 100),
                new LoadStage("ramp", 2, 20)));
        // first ramp starts at 1; the last ramp starts at the constant's 100 and goes down to 20
        assertEquals(Arrays.asList("1:ramp:1:26x1", "1:ramp:2:75x1", "2:constant:1:100x3", "3:ramp:1:80x1", "3:ramp:2:40x1"), show(p));
    }

    @Test
    void theRampConstantSpikeScenario() {
        List<OpenModelPlan.Segment> p = OpenModelPlan.plan(Arrays.asList(LoadStage.of("ramp", 30, 10, 200), new LoadStage("constant", 60, 200),
                new LoadStage("spike", 10, 1000)));
        assertEquals(12, p.size());
        assertEquals(105d, OpenModelPlan.targetRps(p, 1), 1);
        assertEquals(200d, OpenModelPlan.targetRps(p, 2));
        assertEquals(1000d, OpenModelPlan.targetRps(p, 3));
        assertTrue(OpenModelPlan.hasStages(Arrays.asList(new LoadStage("constant", 1, 1))));
        assertFalse(OpenModelPlan.hasStages(null));
        assertFalse(OpenModelPlan.hasStages(new ArrayList<LoadStage>()));
    }

    @Test
    void badStagesNameTheStageAndField() {
        assertTrue(msg(new LoadStage("burst", 1, 1)).contains("stages[1] (burst): type 'burst' is not one of constant, ramp, step, spike"));
        assertTrue(msg(new LoadStage(null, 1, 1)).contains("type 'null'"));
        assertTrue(msg(new LoadStage("constant", 0, 1)).contains("durationSeconds must be 1..86400, got 0"));
        assertTrue(msg(new LoadStage("constant", 5, 0)).contains("rate must be 1..10000000"));
        assertTrue(msg(new LoadStage("constant", 5, 10_000_001)).contains("rate must be"));
        LoadStage st = LoadStage.of("step", 3, 1, 9);
        st.setSteps(5);
        assertTrue(msg(st).contains("durationSeconds (3) must be at least steps (5)"));
        st.setSteps(101);
        assertTrue(msg(st).contains("steps must be 2..100"));
        assertTrue(msg((LoadStage) null).contains("stages[1]is empty") || msg((LoadStage) null).contains("is empty"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> OpenModelPlan.plan(Arrays.asList(new LoadStage("constant", 86400, 1), new LoadStage("constant", 1, 1))));
        assertTrue(e.getMessage().contains("86401s in total"));
        assertThrows(IllegalArgumentException.class, () -> OpenModelPlan.plan(new ArrayList<LoadStage>()));
        List<LoadStage> many = new ArrayList<LoadStage>();
        for (int i = 0; i < 101; i++) many.add(LoadStage.of("ramp", 10, 1, 5));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> OpenModelPlan.plan(many)).getMessage().contains("more than 1000 engine runs"));
    }

    private static String msg(LoadStage s) {
        List<LoadStage> l = new ArrayList<LoadStage>();
        l.add(s);
        return assertThrows(IllegalArgumentException.class, () -> OpenModelPlan.plan(l)).getMessage();
    }
}
