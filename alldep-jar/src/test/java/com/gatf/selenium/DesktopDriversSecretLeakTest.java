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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Δ178 / Δ174b leak test, desktop seam: a resolved {@code ${secret:…}} value never reaches a desktop session error or log line. */
class DesktopDriversSecretLeakTest {

    static final String V = "lk174b-desktop-Rw2Jc6Gu9Ha5";

    @AfterEach
    void forget() {
        SecretFixture.clear();
        DesktopDrivers.FACTORY = DesktopDrivers.DEFAULT;
    }

    @Test
    void resolvedValueNeverInSessionError() {
        String v = SecretFixture.resolve("LK174B_DESKTOP", V);
        DesktopDrivers.FACTORY = (p, cc, caps) -> { throw new RuntimeException("session refused for tenant " + v + "\nmore"); };
        Map<String, String> env = new HashMap<String, String>();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> DesktopDrivers.create("appium-mac2",
                "http://127.0.0.1:4723/t/" + v, new HashMap<String, String>(), env, new HashMap<String, String>()));
        assertFalse(SecretFixture.leaks(e.getMessage(), V), e.getMessage());
        assertTrue(e.getMessage().startsWith("Could not start an appium-mac2"), e.getMessage());
    }
}
