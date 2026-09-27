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
 * Δ178: seleasy locators on a desktop session, as Appium locator strategies.
 * <ul>
 * <li>{@code id@x} → {@code accessibility id}: AutomationId on Windows, the identifier on macOS.</li>
 * <li>{@code name@x} → the {@code name} strategy ({@code By.name}, which an Appium session sends as is): the UI
 *     Automation Name on Windows; on macOS Mac2 matches the identifier for it too.</li>
 * <li>{@code class@x} → {@code class name} (ClassName on Windows, the XCUIElementType on macOS).</li>
 * <li>{@code xpath@x} → {@code xpath} over the app's UI tree.</li>
 * <li>{@code tag@x} → {@code tag name} (the LocalizedControlType) on Windows only.</li>
 * </ul>
 * Web locators (css, text, linkText, partialLinkText, jq/$, semantic role@/label@/…, relative leftof/near/…) need a DOM:
 * {@link #map} refuses them with the reason, which becomes a step error.
 */
public final class DesktopLocators {

    private DesktopLocators() {}

    public static final String ACCESSIBILITY_ID = "accessibility id", NAME = "name", CLASS_NAME = "class name",
            XPATH = "xpath", TAG_NAME = "tag name";

    /** An Appium locator: the W3C {@code using} strategy and its value. */
    public static final class Locator {
        public final String using, value;
        Locator(String using, String value) {
            this.using = using;
            this.value = value;
        }
        @Override
        public String toString() { return using + "=" + value; }
    }

    /** Thrown for a locator a desktop session cannot resolve; the message is the reason. */
    public static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        Unsupported(String m) { super(m); }
    }

    /** The strategy for {@code by@value}; {@link Unsupported} with the reason for a web-only locator. */
    public static Locator map(DesktopPlatform p, String by, String value) {
        String b = by == null ? "" : by.trim().toLowerCase(Locale.ROOT);
        switch (b) {
            case "id":
                return new Locator(ACCESSIBILITY_ID, value);
            case "name":
                return new Locator(NAME, value);
            case "class":
            case "classname":
                return new Locator(CLASS_NAME, value);
            case "xpath":
                return new Locator(XPATH, value);
            case "tag":
            case "tagname":
                if (p == DesktopPlatform.WINDOWS) return new Locator(TAG_NAME, value);
                throw new Unsupported(by + "@ is not available on " + p.key + "; use class@ with the element type (for example class@XCUIElementTypeTextView)");
            default:
                throw new Unsupported(by + "@" + (value == null ? "" : value) + " is a web locator; " + p.key + " " + supported(p));
        }
    }

    /** {@code leftof / rightof / above / below / near} measure page layout in the browser. */
    public static Unsupported relative(DesktopPlatform p, String relative) {
        return new Unsupported(relative + " (relative locator) is web-only; " + p.key + " " + supported(p));
    }

    static String supported(DesktopPlatform p) {
        return "finds elements with id@ (accessibility id), name@, class@" + (p == DesktopPlatform.WINDOWS ? ", tag@" : "") + " or xpath@";
    }
}
