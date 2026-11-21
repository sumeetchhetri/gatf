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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.openqa.selenium.By;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.Pdf;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.print.PrintOptions;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.remote.http.ClientConfig;

import com.gatf.selenium.cloud.CloudPresets;
import com.gatf.selenium.desktop.DesktopCaps;
import com.gatf.selenium.desktop.DesktopLocators;
import com.gatf.selenium.desktop.DesktopPlatform;
import com.gatf.selenium.desktop.DesktopSession;
import com.gatf.selenium.mobile.AppiumCaps;

import io.appium.java_client.AppiumBy;

/**
 * Δ178: {@code open appium-windows | appium-mac2}, a desktop app on a local Appium 2 server.
 * <ul>
 * <li>The server is {@code GATF_APPIUM_URL}, the driver config's url, or {@code http://127.0.0.1:4723} (as for the mobile
 *     keys); the app or window comes from the driver config's capabilities ({@link DesktopCaps}).</li>
 * <li>{@code GATF_CLOUD} is ignored, with a note: the device-cloud presets are for browsers and phones.</li>
 * <li>The session is a java-client {@code WindowsDriver} / {@code Mac2Driver} subclass that marks itself a
 *     {@link DesktopSession} and turns web-only operations into step errors that name the step and its line: get/URL,
 *     navigation (goto, back, forward, refresh), frames, alerts, new tabs, cookies (state save/load), page JavaScript (only the driver's own
 *     {@code windows:} / {@code macos:} extensions run) and printing.</li>
 * <li>Element search maps seleasy locators to Appium strategies ({@link DesktopLocators}): {@code id@} is
 *     {@code AppiumBy.accessibilityId}, {@code name@} is {@code By.name} (the Appium name strategy on the wire).</li>
 * </ul>
 */
final class DesktopDrivers {

    private DesktopDrivers() {}

    /** How a session is constructed; the default builds the guarded java-client driver. Tests swap it. */
    interface Factory {
        WebDriver create(DesktopPlatform p, ClientConfig cc, Capabilities caps);
    }

    static final Factory DEFAULT = (p, cc, caps) -> p == DesktopPlatform.MAC2 ? new Mac(cc, caps) : new Windows(cc, caps);

    /** Tests only. */
    static volatile Factory FACTORY = DEFAULT;

    static WebDriver create(String key, String configUrl, Map<String, String> configCaps, Map<String, String> env, Map<String, String> props) {
        DesktopPlatform p = DesktopPlatform.ofKey(key);
        if (p == null) throw new IllegalArgumentException("not a desktop Appium key: " + key);
        if (CloudPresets.selected(env, props) != null) {
            System.out.println("[gatf] " + CloudPresets.ENV_CLOUD + " is ignored for " + p.key
                    + ": desktop apps run on a local Appium server (" + AppiumCaps.ENV_URL + ", the driver config's url, or " + AppiumCaps.DEFAULT_URL + ")");
        }
        Map<String, Object> caps = DesktopCaps.local(p, configCaps);
        String missing = DesktopCaps.missingApp(p, caps);
        if (missing != null) throw new IllegalStateException(missing);
        String url = AppiumCaps.url(configUrl, env, props);
        String shown = com.gatf.secret.Redactor.mask(CloudPresets.redact(url, Collections.<String>emptyList()));   // Δ174b
        List<String> secrets = CloudPresets.allSecrets(env);   // Δ174b: cloud keys locally, resolved ${secret:…} values globally
        ClientConfig cc;
        try {
            cc = ClientConfig.defaultConfig().baseUri(URI.create(url)).readTimeout(Duration.ofMinutes(5));   // app launch can be slow
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Appium server URL is not a URL: " + shown);
        }
        String what = p.key + " " + DesktopCaps.label(p, caps);
        WebDriver d;
        try {
            d = FACTORY.create(p, cc, new MutableCapabilities(caps));
        } catch (RuntimeException e) {
            String m = String.valueOf(e.getMessage()).split("\n")[0];
            throw new IllegalStateException(com.gatf.secret.Redactor.mask("Could not start an " + what + " session via " + shown + ": "
                    + CloudPresets.redact(m, secrets)), e);   // Δ174b
        }
        System.out.println(com.gatf.secret.Redactor.mask("[gatf] " + what + " via " + shown + " (session " + sessionId(d) + ")"));   // Δ174b
        return d;
    }

    /** Binds the script's current line to a desktop session, so its step errors name the line; other drivers pass through. */
    static WebDriver bind(WebDriver d, Supplier<String> where) {
        if (d instanceof DesktopSession) ((DesktopSession) d).bindWhere(where);
        return d;
    }

    static boolean isDesktop(Object d) {
        return d instanceof DesktopSession;
    }

    static final Set<String> RELATIVE = new HashSet<String>(Arrays.asList("leftof", "rightof", "above", "below", "near"));

    /** SeleniumTest#getElements on a desktop session. */
    static List<WebElement> find(WebDriver d, SearchContext sc, String by, String classifier, String finder1, String relative) {
        DesktopSession s = (DesktopSession) d;
        DesktopPlatform p = s.desktopPlatform();
        if (relative != null && finder1 != null && RELATIVE.contains(relative.toLowerCase(java.util.Locale.ROOT))) {   // Δ240d: as getElements, for classes compiled before the parse-time lower-casing
            throw DesktopPlatform.stepError("locator", s.where(), DesktopLocators.relative(p, relative).getMessage());
        }
        DesktopLocators.Locator l;
        try {
            l = DesktopLocators.map(p, by, classifier);
        } catch (DesktopLocators.Unsupported u) {
            throw DesktopPlatform.stepError("locator", s.where(), u.getMessage());
        }
        return (sc == null ? d : sc).findElements(by(l));
    }

    static By by(DesktopLocators.Locator l) {
        switch (l.using) {
            case DesktopLocators.ACCESSIBILITY_ID: return AppiumBy.accessibilityId(l.value);
            case DesktopLocators.NAME: return By.name(l.value);   // an Appium session sends it as the "name" strategy
            case DesktopLocators.CLASS_NAME: return AppiumBy.className(l.value);
            case DesktopLocators.TAG_NAME: return By.tagName(l.value);
            default: return By.xpath(l.value);
        }
    }

    /** {@code attr@x} on a desktop element: the driver's attribute endpoint (UIA property / accessibility attribute). */
    static String attribute(WebElement e, String name) {
        return e.getDomAttribute(name);
    }

    /**
     * The type/click event qualifiers on a desktop session: fo (focus) is implied by typing and clicking, cl clicks;
     * bl / ch / bk are DOM events, a step error.
     */
    static void event(WebDriver d, WebElement we, String qualifier) {
        switch (qualifier) {
            case "fo":
                return;
            case "cl":
                we.click();
                return;
            default:
                String ev = "bl".equals(qualifier) ? "blur" : "ch".equals(qualifier) ? "change" : "bk".equals(qualifier) ? "backspace" : qualifier;
                throw webOnly((DesktopSession) d, "the " + ev + " event (" + qualifier + " suffix)");
        }
    }

    static RuntimeException webOnly(DesktopSession s, String step) {
        return DesktopPlatform.stepError(step, s.where(), s.desktopPlatform().webOnly(step));
    }

    static void checkScript(DesktopSession s, String script) {
        if (!s.desktopPlatform().scriptAllowed(script)) {
            throw DesktopPlatform.stepError("javascript", s.where(), s.desktopPlatform().webOnly("javascript")
                    + "; only the driver's " + s.desktopPlatform().scriptPrefix + " extensions run");
        }
    }

    static String whereOf(Supplier<String> w) {
        try {
            return w == null ? "" : String.valueOf(w.get());
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** navigate(): every call is a step error named after the seleasy step (to → goto, back, forward, refresh). */
    static WebDriver.Navigation navigation(DesktopSession s) {
        return (WebDriver.Navigation) Proxy.newProxyInstance(DesktopDrivers.class.getClassLoader(), new Class<?>[] {WebDriver.Navigation.class},
                (proxy, m, a) -> {
                    if (m.getDeclaringClass() == Object.class) return invoke(proxy, s, m, a);
                    throw webOnly(s, "to".equals(m.getName()) ? "goto" : m.getName());
                });
    }

    /** switchTo(): windows and the active element pass through; frames (main included), alerts and new tabs are step errors. */
    static WebDriver.TargetLocator targetLocator(DesktopSession s, WebDriver.TargetLocator real) {
        return (WebDriver.TargetLocator) Proxy.newProxyInstance(DesktopDrivers.class.getClassLoader(), new Class<?>[] {WebDriver.TargetLocator.class},
                (proxy, m, a) -> {
                    switch (m.getName()) {
                        case "frame":
                        case "parentFrame":
                        case "defaultContent":   // frame main / frame with no name
                            throw webOnly(s, "frame");
                        case "alert":
                            throw webOnly(s, "alert / confirm");
                        case "newWindow":
                            throw webOnly(s, "new tab / window");
                        default:
                            return invoke(proxy, real, m, a);
                    }
                });
    }

    /** manage(): windows, timeouts and logs pass through; cookies (and so state save/load) are step errors. */
    static WebDriver.Options options(DesktopSession s, WebDriver.Options real) {
        return (WebDriver.Options) Proxy.newProxyInstance(DesktopDrivers.class.getClassLoader(), new Class<?>[] {WebDriver.Options.class},
                (proxy, m, a) -> {
                    if (m.getName().contains("Cookie")) throw webOnly(s, "cookies");
                    return invoke(proxy, real, m, a);
                });
    }

    private static Object invoke(Object proxy, Object target, java.lang.reflect.Method m, Object[] a) throws Throwable {
        if (m.getDeclaringClass() == Object.class) {
            switch (m.getName()) {
                case "equals": return a[0] == proxy;
                case "hashCode": return System.identityHashCode(proxy);
                default: return "desktop(" + target + ")";
            }
        }
        try {
            return m.invoke(target, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static String sessionId(WebDriver d) {
        return d instanceof RemoteWebDriver && ((RemoteWebDriver) d).getSessionId() != null ? String.valueOf(((RemoteWebDriver) d).getSessionId()) : null;
    }

    /** open appium-windows. */
    static class Windows extends io.appium.java_client.windows.WindowsDriver implements DesktopSession {
        private volatile Supplier<String> where;
        Windows(ClientConfig cc, Capabilities caps) { super(cc, caps); }
        @Override public DesktopPlatform desktopPlatform() { return DesktopPlatform.WINDOWS; }
        @Override public String where() { return whereOf(where); }
        @Override public void bindWhere(Supplier<String> w) { where = w; }
        @Override public void get(String url) { throw webOnly(this, "goto"); }
        @Override public String getCurrentUrl() { throw webOnly(this, "currentUrl"); }
        @Override public Navigation navigate() { return navigation(this); }
        @Override public TargetLocator switchTo() { return targetLocator(this, super.switchTo()); }
        @Override public Options manage() { return options(this, super.manage()); }
        @Override public Object executeScript(String script, Object... args) { checkScript(this, script); return super.executeScript(script, args); }
        @Override public Object executeAsyncScript(String script, Object... args) { checkScript(this, script); return super.executeAsyncScript(script, args); }
        @Override public Pdf print(PrintOptions o) { throw webOnly(this, "printpdf"); }
    }

    /** open appium-mac2. */
    static class Mac extends io.appium.java_client.mac.Mac2Driver implements DesktopSession {
        private volatile Supplier<String> where;
        Mac(ClientConfig cc, Capabilities caps) { super(cc, caps); }
        @Override public DesktopPlatform desktopPlatform() { return DesktopPlatform.MAC2; }
        @Override public String where() { return whereOf(where); }
        @Override public void bindWhere(Supplier<String> w) { where = w; }
        @Override public void get(String url) { throw webOnly(this, "goto"); }
        @Override public String getCurrentUrl() { throw webOnly(this, "currentUrl"); }
        @Override public Navigation navigate() { return navigation(this); }
        @Override public TargetLocator switchTo() { return targetLocator(this, super.switchTo()); }
        @Override public Options manage() { return options(this, super.manage()); }
        @Override public Object executeScript(String script, Object... args) { checkScript(this, script); return super.executeScript(script, args); }
        @Override public Object executeAsyncScript(String script, Object... args) { checkScript(this, script); return super.executeAsyncScript(script, args); }
        @Override public Pdf print(PrintOptions o) { throw webOnly(this, "printpdf"); }
    }
}
