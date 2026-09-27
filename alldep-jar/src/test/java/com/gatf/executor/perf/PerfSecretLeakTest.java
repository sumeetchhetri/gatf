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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.LinkedHashMap;
import java.util.Map;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;

/** Δ174b leak test, load seam: a resolved {@code ${secret:…}} value never reaches a load case's report text, error or curl line. */
class PerfSecretLeakTest {

    static final String V = "lk174b-perf-Ye6Mb2Ka9Vn4";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInLoadReport() {
        String v = SecretFixture.resolve("LK174B_PERF", V);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("X-Tenant", v);   // not a secret header name: PerfSecretMask alone would keep it
        TestCase tc = new TestCase();
        tc.setHeaders(h);
        TestCaseReport tcr = new TestCaseReport();
        tcr.setResponseContent("autocannon -H X-Tenant=" + v + " http://localhost:8080/");
        tcr.setErrorText("engine said: " + v);
        tcr.setCurlCmd("curl -H 'X-Tenant: " + v + "' http://localhost:8080/");
        OpenModelRunner.mask(tcr, tc);
        for (String o : new String[] { tcr.getResponseContent(), tcr.getErrorText(), tcr.getCurlCmd() }) {
            assertFalse(SecretFixture.leaks(o, V), o);
            assertTrue(o.contains("***"), o);
        }
    }
}
