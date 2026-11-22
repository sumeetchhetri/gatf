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
package com.gatf.executor.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.validator.LogicalValidations;

/**
 * Δ240e: the console (and so {@code gatf-junit.xml} / {@code gatf-results.json}) results of cases that run once per
 * parent row. A {@code relatedTestName} case runs once for each row of its parent's data provider; every run has the
 * same title, so reporting each one made a failure for row 1 followed by a pass for row 2 read as a flaky pass while
 * the JSON report data said Failed. The runs are collected here, one group per title in first-seen order, and each
 * group reaches the console once with {@link LogicalValidations#consoleVerdict}: the first row that neither passed
 * nor was skipped, else the first row. No executor types: testable on its own.
 */
public final class RowVerdicts {

    private final Map<String, List<TestCaseReport>> groups = new LinkedHashMap<String, List<TestCaseReport>>();

    /** Adds one run's console-bound report; null reports and reports without a case are ignored. */
    public void add(TestCaseReport r) {
        if (r == null || r.getTestCase() == null) return;
        groups.computeIfAbsent(key(r.getTestCase()), k -> new ArrayList<TestCaseReport>()).add(r);
    }

    /** One report per title, in the order the titles were first seen. */
    public List<TestCaseReport> verdicts() {
        List<TestCaseReport> out = new ArrayList<TestCaseReport>();
        for (List<TestCaseReport> g : groups.values()) out.add(LogicalValidations.consoleVerdict(g));
        return out;
    }

    /** Runs collected for {@code tc}'s title (0 when none). */
    public int runs(TestCase tc) {
        List<TestCaseReport> g = tc == null ? null : groups.get(key(tc));
        return g == null ? 0 : g.size();
    }

    /** The console title's parts: the source file and the case name (its identifier when it has none). */
    static String key(TestCase tc) {
        String file = tc.getSourcefileName() != null ? tc.getSourcefileName() : "api";
        return file + "\u0000" + (tc.getName() != null ? tc.getName() : String.valueOf(tc.getIdentifier()));
    }
}
