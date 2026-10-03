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
package com.gatf.docs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

/** Δ174b leak test, {@code gatf docs} seam: a resolved {@code ${secret:…}} value never reaches a test-case sheet, export or page. */
class DocsRedactSecretLeakTest {

    static final String V = "lk174b-docs-Hq3Ws8Kd2Lr6";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInAnyDocsOutput() {
        String v = SecretFixture.resolve("LK174B_DOCS", V);
        String[] outs = {
            DocsRedact.header("X-Tenant", v),
            DocsRedact.tokens("tenant " + v),
            DocsRedact.url("https://api.example.com/t/" + v + "?page=" + v),
            DocsRedact.body("{\"tenant\":\"" + v + "\",\"n\":1}"),
            DocsRedact.body("<r><tenant>" + v + "</tenant></r>"),
            DocsRedact.text("type " + v + " into #tenant"),
        };
        for (String o : outs) {
            assertFalse(SecretFixture.leaks(o, V), o);
            assertTrue(o.contains("***"), o);
        }
    }
}
