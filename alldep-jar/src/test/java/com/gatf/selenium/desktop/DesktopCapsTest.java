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

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ178 R1: desktop session capabilities from the driver config. */
public class DesktopCapsTest {

    static Map<String, String> m(String... kv) {
        Map<String, String> r = new LinkedHashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) r.put(kv[i], kv[i + 1]);
        return r;
    }

    @Test
    public void keyDecidesPlatformAndConfigSelectsTheApp() {
        Map<String, Object> c = DesktopCaps.local(DesktopPlatform.WINDOWS, m("app", "C:\\Windows\\notepad.exe", "platformName", "mac",
                "automationName", "Mac2", "appium:automationName", "X", "ms:waitForAppLaunch", "5", "newCommandTimeout", "120",
                "ms:experimental-webdriver", "true", "appArguments", "a.txt", "logconsole", "on", "lognw", "1", "logdebug", "true", " ", "x", "nullv", null));
        assertEquals("Windows", c.get("platformName"));
        assertEquals("Windows", c.get("appium:automationName"));
        assertEquals("C:\\Windows\\notepad.exe", c.get("appium:app"));
        assertEquals(5L, c.get("ms:waitForAppLaunch"));   // a vendor-prefixed name keeps its prefix
        assertEquals(120L, c.get("appium:newCommandTimeout"));
        assertEquals(Boolean.TRUE, c.get("ms:experimental-webdriver"));
        assertEquals("a.txt", c.get("appium:appArguments"));
        for (String k : c.keySet()) assertFalse(k.contains("log"), k);
        assertEquals(7, c.size(), c.toString());
        assertNull(DesktopCaps.missingApp(DesktopPlatform.WINDOWS, c));

        Map<String, Object> mac = DesktopCaps.local(DesktopPlatform.MAC2, m("bundleId", "com.apple.TextEdit"));
        assertEquals("mac", mac.get("platformName"));
        assertEquals("Mac2", mac.get("appium:automationName"));
        assertEquals("com.apple.TextEdit", mac.get("appium:bundleId"));
        assertEquals("mac bundle com.apple.TextEdit", DesktopCaps.label(DesktopPlatform.MAC2, mac));
    }

    @Test
    public void windowsNeedsAnAppOrAWindowMacDoesNot() {
        assertTrue(DesktopCaps.missingApp(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, null)).startsWith("appium-windows needs an app"));
        assertTrue(DesktopCaps.missingApp(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("app", "  "))) != null);
        assertNull(DesktopCaps.missingApp(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("appTopLevelWindow", "0x1A"))));
        assertNull(DesktopCaps.missingApp(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("app", "Root"))));
        assertNull(DesktopCaps.missingApp(DesktopPlatform.MAC2, DesktopCaps.local(DesktopPlatform.MAC2, null)));
    }

    @Test
    public void labelsShowTheAppFileNameNeverItsPath() {
        assertEquals("Windows app notepad.exe", DesktopCaps.label(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("app", "C:\\Users\\alice\\secret dir\\notepad.exe"))));
        assertEquals("Windows app Microsoft.WindowsNotepad_8wekyb3d8bbwe!App",
                DesktopCaps.label(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("app", "Microsoft.WindowsNotepad_8wekyb3d8bbwe!App"))));
        assertEquals("Windows window 0x1A", DesktopCaps.label(DesktopPlatform.WINDOWS, DesktopCaps.local(DesktopPlatform.WINDOWS, m("appTopLevelWindow", "0x1A"))));
        assertEquals("mac app TextEdit.app", DesktopCaps.label(DesktopPlatform.MAC2, DesktopCaps.local(DesktopPlatform.MAC2, m("appPath", "/Users/alice/Apps/TextEdit.app/"))));
        assertEquals("mac (Finder)", DesktopCaps.label(DesktopPlatform.MAC2, DesktopCaps.local(DesktopPlatform.MAC2, null)));
    }
}
