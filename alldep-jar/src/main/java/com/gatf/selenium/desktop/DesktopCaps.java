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

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.gatf.selenium.mobile.AppiumCaps;

/**
 * Δ178: the W3C capabilities of a desktop session, from the {@code appium-windows} / {@code appium-mac2} driver config.
 * <ul>
 * <li>{@code platformName} and {@code appium:automationName} come from the key; config entries cannot change them.</li>
 * <li>App and window selection are config capabilities, prefixed with {@code appium:} like the mobile keys
 *     ({@link AppiumCaps#key}): Windows {@code app} (exe path, AUMID, or {@code Root} for the whole desktop),
 *     {@code appTopLevelWindow} (attach to a running window by its hex handle), {@code appArguments},
 *     {@code appWorkingDir}; macOS {@code bundleId} (for example {@code com.apple.TextEdit}), {@code appPath},
 *     {@code arguments}.</li>
 * <li>The driver config's {@code version} is a device OS version and is not sent: the desktop drivers drive the host.</li>
 * <li>GATF's own {@code logconsole} / {@code logdebug} / {@code lognw} switches are never sent.</li>
 * </ul>
 */
public final class DesktopCaps {

    private DesktopCaps() {}

    static final Set<String> GATF_SWITCHES = new HashSet<String>(Arrays.asList("logconsole", "logdebug", "lognw"));
    static final Set<String> NUMERIC = new HashSet<String>(Arrays.asList("newCommandTimeout", "ms:waitForAppLaunch",
            "createSessionTimeout", "systemPort", "serverStartupTimeout", "webDriverAgentMacPort"));

    /** The capabilities for a local Appium desktop session. */
    public static Map<String, Object> local(DesktopPlatform p, Map<String, String> configCaps) {
        Map<String, Object> caps = new LinkedHashMap<String, Object>();
        caps.put("platformName", p.platformName);
        caps.put("appium:automationName", p.automationName);
        if (configCaps != null) {
            for (Map.Entry<String, String> e : configCaps.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty() || e.getValue() == null) continue;
                String raw = e.getKey().trim();
                if (GATF_SWITCHES.contains(raw)) continue;
                String k = AppiumCaps.key(raw);
                if (k.equals("platformName") || k.equals("appium:automationName")) continue;   // the key decides both
                caps.put(k, value(k, e.getValue()));
            }
        }
        return caps;
    }

    static Object value(String key, String v) {
        String t = v.trim();
        if (t.equalsIgnoreCase("true")) return Boolean.TRUE;
        if (t.equalsIgnoreCase("false")) return Boolean.FALSE;
        String bare = key.startsWith("appium:") ? key.substring(7) : key;
        if (NUMERIC.contains(bare) && t.matches("-?\\d{1,15}")) return Long.valueOf(t);
        return v;
    }

    /**
     * Null when the session can start, else what to set. The Windows driver needs an app to launch or a window to
     * attach to; Mac2 without {@code bundleId} attaches to Finder, which is allowed.
     */
    public static String missingApp(DesktopPlatform p, Map<String, Object> caps) {
        if (p != DesktopPlatform.WINDOWS) return null;
        if (has(caps, "appium:app") || has(caps, "appium:appTopLevelWindow")) return null;
        return "appium-windows needs an app: set the capability app (an .exe path, an AUMID such as "
                + "Microsoft.WindowsNotepad_8wekyb3d8bbwe!App, or Root for the desktop) or appTopLevelWindow (a window handle in hex) "
                + "on the appium-windows entry of seleniumDriverConfigs";
    }

    private static boolean has(Map<String, Object> caps, String k) {
        Object v = caps.get(k);
        return v != null && !String.valueOf(v).trim().isEmpty();
    }

    /** For logs: "Windows app notepad.exe" / "mac bundle com.apple.TextEdit"; the app's file name only, never its path. */
    public static String label(DesktopPlatform p, Map<String, Object> caps) {
        if (p == DesktopPlatform.WINDOWS) {
            if (has(caps, "appium:app")) return "Windows app " + baseName(String.valueOf(caps.get("appium:app")));
            if (has(caps, "appium:appTopLevelWindow")) return "Windows window " + caps.get("appium:appTopLevelWindow");
            return "Windows";
        }
        if (has(caps, "appium:bundleId")) return "mac bundle " + caps.get("appium:bundleId");
        if (has(caps, "appium:appPath")) return "mac app " + baseName(String.valueOf(caps.get("appium:appPath")));
        return "mac (Finder)";
    }

    static String baseName(String path) {
        String s = path.trim();
        while (s.endsWith("/") || s.endsWith("\\")) s = s.substring(0, s.length() - 1);
        int i = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        return i >= 0 ? s.substring(i + 1) : s;
    }
}
