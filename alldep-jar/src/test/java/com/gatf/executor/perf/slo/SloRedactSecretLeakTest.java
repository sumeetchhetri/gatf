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
package com.gatf.executor.perf.slo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

/** Δ174b leak test, SLO seam: a resolved {@code ${secret:…}} value never reaches an SLO case label. */
class SloRedactSecretLeakTest {

    static final String V = "lk174b-slo-Tn5Yb1Fc8Xe3";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInSloLabel() {
        String v = SecretFixture.resolve("LK174B_SLO", V);
        String label = SloRedact.mask("GET /orders/" + v + "/items");
        assertFalse(SecretFixture.leaks(label, V), label);
        assertTrue(label.startsWith("GET /orders/***"), label);
    }
}
