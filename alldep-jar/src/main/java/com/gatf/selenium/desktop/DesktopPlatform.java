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

import java.util.Locale;

/**
 * Δ178: desktop app automation through Appium 2's desktop drivers.
 * <ul>
 * <li>{@code open appium-windows}: the Appium Windows driver ({@code platformName} Windows, {@code automationName} Windows).</li>
 * <li>{@code open appium-mac2}: the Appium Mac2 driver ({@code platformName} mac, {@code automationName} Mac2).</li>
 * </ul>
 * A desktop session is never a mobile session: {@code MobilePlatform.ofKey} / {@code MobilePlatform.of} return null for
 * these keys and platform names, so touch commands stay a step error. A desktop app has no web page, so web-only
 * commands (URLs, navigation, frames, alerts, cookies, page JavaScript, PDF printing) are step errors too.
 */
public enum DesktopPlatform {
    WINDOWS("appium-windows", "Windows", "Windows", "windows:"),
    MAC2("appium-mac2", "mac", "Mac2", "macos:");

    /** The seleasy key written after {@code open}. */
    public final String key;
    /** The W3C {@code platformName} and the {@code appium:automationName} sent for a new session. */
    public final String platformName, automationName;
    /** The prefix of the driver's own {@code execute} extensions ({@code windows: click}, {@code macos: keys}). */
    public final String scriptPrefix;

    DesktopPlatform(String key, String platformName, String automationName, String scriptPrefix) {
        this.key = key;
        this.platformName = platformName;
        this.automationName = automationName;
        this.scriptPrefix = scriptPrefix;
    }

    /** appium-windows / appium-mac2 (any case, trimmed), else null. */
    public static DesktopPlatform ofKey(String key) {
        String k = key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
        for (DesktopPlatform p : values()) {
            if (p.key.equals(k)) return p;
        }
        return null;
    }

    /**
     * Only the driver's own extensions run ({@code windows: …} / {@code macos: …}, and the Windows driver's
     * {@code powerShell}, which the Appium server must allow with its power_shell insecure feature); page JavaScript has
     * nothing to run in.
     */
    public boolean scriptAllowed(String script) {
        String t = script == null ? "" : script.trim().toLowerCase(Locale.ROOT);
        return t.startsWith(scriptPrefix) || (this == WINDOWS && t.equals("powershell"));
    }

    /** The reason text of a web-only step on this platform. */
    public String webOnly(String step) {
        return step + " is web-only: " + key + " drives a desktop app, which has no web page"
                + " (no URL, DOM, page JavaScript, cookies, frames or alerts)";
    }

    /**
     * A failed desktop step: {@code "<step> failed at <file:line>: <reason>"}. Like a mobile step error it is a plain step
     * failure: a soft statement ({@code ??~}) records it and continues.
     */
    public static DesktopStepError stepError(String step, String where, String reason) {
        return new DesktopStepError(step + " failed" + (where == null || where.isEmpty() ? "" : " at " + where) + ": " + reason);
    }

    /** See {@link DesktopPlatform#stepError}. */
    public static final class DesktopStepError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        DesktopStepError(String m) { super(m); }
    }
}
