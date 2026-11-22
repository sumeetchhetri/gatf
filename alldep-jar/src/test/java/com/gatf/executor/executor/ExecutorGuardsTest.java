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
package com.gatf.executor.executor;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/** Δ240e: the auth-provider guard and the performance executor's no-first-run path, without HTTP. */
class ExecutorGuardsTest {

    @Test
    void aDisabledAuthProviderSaysSo() {
        assertThat(AuthRows.problem("creds", "provider creds is disabled", new ArrayList<Map<String, String>>()))
                .isEqualTo("provider creds is disabled");
    }

    @Test
    void anEnabledAuthProviderWithoutRowsSaysSo() {
        assertThat(AuthRows.problem("creds", null, new ArrayList<Map<String, String>>())).isEqualTo("authDataProvider creds has no rows");
        assertThat(AuthRows.problem("creds", null, null)).isEqualTo("authDataProvider creds has no rows");
    }

    @Test
    void anAuthProviderWithRowsIsFine() {
        assertThat(AuthRows.problem("creds", null, List.of(Map.of("username", "ann")))).isNull();
    }

    /** The executor with its first run replaced: null, then an empty list. */
    private static PerformanceTestCaseExecutor firstRunGives(List<TestCaseReport> r) {
        return new PerformanceTestCaseExecutor() {
            @Override
            List<TestCaseReport> firstRun(TestCase testCase, TestCaseExecutorUtil util) {
                return r;
            }
        };
    }

    @Test
    void aPerformanceRunWithNoFirstReportIsAFailedReportNotAnNpe() {
        for (List<TestCaseReport> none : java.util.Arrays.<List<TestCaseReport>>asList(null, new ArrayList<TestCaseReport>())) {
            TestCase tc = new TestCase();
            tc.setName("perf");
            tc.setSourcefileName("perf.json");
            tc.setNumberOfExecutions(3);
            List<TestCaseReport> out = firstRunGives(none).execute(tc, null);
            assertThat(out).hasSize(1);
            TestCaseReport r = out.get(0);
            assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
            assertThat(r.getError()).isEqualTo(PerformanceTestCaseExecutor.NO_FIRST_RUN);
            assertThat(r.getTestCase() == tc).as("the case itself").isTrue();   // (TestCase.equals needs an identifier)
            assertThat(r.getNumberOfRuns()).isEqualTo(1);
        }
    }
}
