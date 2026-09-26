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
package com.gatf.selenium.desktop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.gatf.selenium.mobile.MobilePlatform;

/** Δ178 R1: desktop keys, runtime detection, script gate and step-error text. */
public class DesktopPlatformTest {

    @Test
    public void keysAreDesktopNeverMobile() {
        assertEquals(DesktopPlatform.WINDOWS, DesktopPlatform.ofKey("appium-windows"));
        assertEquals(DesktopPlatform.WINDOWS, DesktopPlatform.ofKey(" Appium-Windows "));
        assertEquals(DesktopPlatform.MAC2, DesktopPlatform.ofKey("appium-mac2"));
        for (String k : new String[] {"appium-android", "appium-ios", "appium-mac", "windows", "chrome", "", null}) {
            assertNull(DesktopPlatform.ofKey(k), String.valueOf(k));
        }
        for (DesktopPlatform p : DesktopPlatform.values()) {
            assertNull(MobilePlatform.ofKey(p.key), p.key);
            assertNull(MobilePlatform.of(p.platformName), p.platformName);
        }
        assertEquals("Windows", DesktopPlatform.WINDOWS.automationName);
        assertEquals("mac", DesktopPlatform.MAC2.platformName);
    }

    @Test
    public void onlyTheDriversOwnExtensionsRun() {
        assertTrue(DesktopPlatform.WINDOWS.scriptAllowed("windows: click"));
        assertTrue(DesktopPlatform.WINDOWS.scriptAllowed("  Windows: keys"));
        assertTrue(DesktopPlatform.MAC2.scriptAllowed("macos: keys"));
        assertTrue(DesktopPlatform.WINDOWS.scriptAllowed("powerShell"));   // the Windows driver's own script runner
        assertFalse(DesktopPlatform.MAC2.scriptAllowed("powerShell"));
        assertFalse(DesktopPlatform.WINDOWS.scriptAllowed("powerShell; return 1"));
        for (String js : new String[] {"return document.readyState", "macos: keys", "mobile: shake", "window.GatfUtil.check()", "", null}) {
            assertFalse(DesktopPlatform.WINDOWS.scriptAllowed(js), String.valueOf(js));
        }
        assertFalse(DesktopPlatform.MAC2.scriptAllowed("windows: click"));
    }

    @Test
    public void stepErrorsNameTheStepAndTheLine() {
        assertEquals("goto failed at tests/n.sel:4: goto is web-only: appium-windows drives a desktop app, which has no web page"
                + " (no URL, DOM, page JavaScript, cookies, frames or alerts)",
                DesktopPlatform.stepError("goto", "tests/n.sel:4", DesktopPlatform.WINDOWS.webOnly("goto")).getMessage());
        assertEquals("frame failed: x", DesktopPlatform.stepError("frame", "", "x").getMessage());
        assertEquals("frame failed: x", DesktopPlatform.stepError("frame", null, "x").getMessage());
    }
}
