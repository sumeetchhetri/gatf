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
package com.gatf.contract;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

/** Δ174b leak test, live-drift seam: a resolved {@code ${secret:…}} value never reaches a drift report's sample URL. */
class LiveDriftSecretLeakTest {

    static final String V = "lkdrift-tenant-pathseg";   // not token-like (no digit), so only the global redactor masks it

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInSampleUrl() {
        String raw = "https://api.example.com/v1/" + V + "/orders";
        String before = LiveDrift.mask(raw);
        assertTrue(before.contains(V), "control: the local rules alone keep this segment: " + before);
        String v = SecretFixture.resolve("LK174B_DRIFT", V);
        String u = LiveDrift.mask("https://api.example.com/v1/" + v + "/orders");
        assertFalse(SecretFixture.leaks(u, V), u);
        assertTrue(u.endsWith("/orders"), u);
    }
}
