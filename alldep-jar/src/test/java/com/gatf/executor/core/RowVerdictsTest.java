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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/** Δ240e: one console result per title for cases run once per parent row. */
class RowVerdictsTest {

    private static TestCaseReport run(String file, String name, TestStatus st) {
        TestCase tc = new TestCase();
        tc.setName(name);
        tc.setSourcefileName(file);
        TestCaseReport r = new TestCaseReport();
        r.setTestCase(tc);
        r.setStatus(st.status);
        return r;
    }

    @Test
    void theFirstFailingRowDecidesEvenWhenALaterRowPasses() {
        RowVerdicts v = new RowVerdicts();
        TestCaseReport bad = run("a.json", "child", TestStatus.Failed);
        v.add(bad);
        v.add(run("a.json", "child", TestStatus.Success));
        assertThat(v.verdicts()).containsExactly(bad);
    }

    @Test
    void allPassedIsTheFirstRow() {
        RowVerdicts v = new RowVerdicts();
        TestCaseReport first = run("a.json", "child", TestStatus.Success);
        v.add(first);
        v.add(run("a.json", "child", TestStatus.Success));
        assertThat(v.verdicts()).containsExactly(first);
        assertThat(v.runs(first.getTestCase())).isEqualTo(2);
    }

    @Test
    void titlesStayApartInFirstSeenOrder() {
        RowVerdicts v = new RowVerdicts();
        TestCaseReport c1 = run("a.json", "c1", TestStatus.Success);
        TestCaseReport c2bad = run("a.json", "c2", TestStatus.Failed);
        TestCaseReport sameNameOtherFile = run("b.json", "c1", TestStatus.Success);
        v.add(c1);
        v.add(c2bad);
        v.add(run("a.json", "c1", TestStatus.Success));
        v.add(sameNameOtherFile);
        v.add(run("a.json", "c2", TestStatus.Success));
        assertThat(v.verdicts()).containsExactly(c1, c2bad, sameNameOtherFile);
    }

    @Test
    void nullsAreIgnoredAndEmptyIsEmpty() {
        RowVerdicts v = new RowVerdicts();
        v.add(null);
        v.add(new TestCaseReport());
        assertThat(v.verdicts()).isEmpty();
        assertThat(v.runs(null)).isZero();
    }
}
