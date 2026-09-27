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
package com.gatf.db;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

/** Δ174b leak test, database seam: a resolved {@code ${secret:…}} value never reaches a DB error, log or report line. */
class DbMaskSecretLeakTest {

    static final String V = "lk174b-db-Ux5Kd1Bw7Rf3";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInDbMessages() {
        String v = SecretFixture.resolve("LK174B_DB", V);
        String m = DbMask.mask("query failed on jdbc:postgresql://db:5432/app?ApplicationName=" + v + " for tenant " + v);
        assertFalse(SecretFixture.leaks(m, V), m);
        assertTrue(m.contains("for tenant ***"), m);
    }
}
