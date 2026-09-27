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
package com.gatf.executor.distributed.elastic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.Arrays;

/** Δ174b leak test, elastic seam: a resolved {@code ${secret:…}} value never reaches a launcher log line or argv echo. */
class ElasticRedactorSecretLeakTest {

    static final String V = "lk174b-elastic-Wc1Gh5Lp8Fs2";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInLauncherOutput() {
        String v = SecretFixture.resolve("LK174B_ELASTIC", V);
        ElasticRedactor r = new ElasticRedactor();
        r.add("local-shared-secret-1");
        String line = r.redact(Arrays.asList("gatf-worker", "--tenant", v, "--shared", "local-shared-secret-1"));
        assertFalse(SecretFixture.leaks(line, V), line);
        assertFalse(line.contains("local-shared-secret-1"), line);
        assertTrue(line.startsWith("gatf-worker --tenant ***"), line);
    }
}
