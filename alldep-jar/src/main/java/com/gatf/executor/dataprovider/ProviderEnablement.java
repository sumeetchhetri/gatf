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
package com.gatf.executor.dataprovider;

import java.util.ArrayList;
import java.util.List;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ232: whether a data provider is enabled, and what a case that references a disabled one reports.
 * <ul>
 * <li>no {@code enabled} key (JSON) / no {@code <enabled>} element (XML): <b>enabled</b>;</li>
 * <li>{@code "enabled": true}: enabled;</li>
 * <li>{@code "enabled": false}: disabled, and every case that references it fails with
 * {@code provider <name> is disabled} instead of running without its rows.</li>
 * </ul>
 */
public final class ProviderEnablement {

    private ProviderEnablement() {
    }

    /** An unset value means enabled; only an explicit {@code false} disables. */
    public static boolean isEnabled(Boolean enabled) {
        return enabled == null || enabled;
    }

    /** The failure text for a case that references the provider {@code name}. */
    public static String disabledMessage(String name) {
        return "provider " + name + " is disabled";
    }

    /** {@link #disabledMessage(String)} when {@code p} is a configured, disabled provider; {@code null} otherwise. */
    public static String disabledMessage(GatfTestDataProvider p) {
        return p != null && !p.isEnabled() ? disabledMessage(p.getProviderName()) : null;
    }

    /** The single failed report a case gets instead of running, when it references a disabled provider. */
    public static List<TestCaseReport> failedReport(TestCase testCase, String message) {
        TestCaseReport r = new TestCaseReport();
        r.setTestCase(testCase);
        r.setNumberOfRuns(1);
        r.setExecutionTime(0L);
        r.setStatus(TestStatus.Failed.status);
        r.setFailureReason(TestFailureReason.Exception.status);
        r.setError(message);
        r.setErrorText(message);
        List<TestCaseReport> lst = new ArrayList<>();
        lst.add(r);
        return lst;
    }
}
