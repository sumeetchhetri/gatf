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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.openqa.selenium.Cookie;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WindowType;
import org.openqa.selenium.print.PrintOptions;

import com.gatf.selenium.desktop.DesktopPlatform;
import com.gatf.selenium.desktop.DesktopSession;
import com.gatf.selenium.mobile.MobilePlatform;

import io.appium.java_client.mac.Mac2Driver;
import io.appium.java_client.windows.WindowsDriver;

/**
 * Δ178 R2: the seleasy steps of a Notepad / TextEdit script, run through GATF's runtime helpers against the real
 * java-client WindowsDriver / Mac2Driver (DesktopDrivers.DEFAULT, no fake factory) and {@link FakeAppiumDesktop}, a W3C
 * Appium server over real HTTP that records every request. The assertions are on the wire: what Appium receives.
 */
public class DesktopDriversR2Test {

    static final String WHERE = "tests/notepad.sel:7";

    static Map<String, String> env(FakeAppiumDesktop s) {
        Map<String, String> e = new HashMap<String, String>();
        e.put("GATF_APPIUM_URL", s.url());
        return e;
    }

    static Map<String, String> notepad() {
        Map<String, String> c = new LinkedHashMap<String, String>();
        c.put("app", "C:\\Windows\\System32\\notepad.exe");
        c.put("ms:waitForAppLaunch", "5");
        c.put("logconsole", "true");
        return c;
    }

    static WebDriver open(String key, Map<String, String> caps, Map<String, String> env) {
        WebDriver d = AppiumDrivers.create(key, null, caps, "10", env, new HashMap<String, String>());
        return DesktopDrivers.bind(d, () -> WHERE);
    }

    @Test
    public void notepadStepsBecomeWindowsDriverCalls() throws Exception {
        try (FakeAppiumDesktop s = new FakeAppiumDesktop("Windows", "Windows"); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            WebDriver d = open("appium-windows", notepad(), env(s));
            assertTrue(d instanceof WindowsDriver && d instanceof DesktopSession, d.getClass().getName());
            assertEquals(DesktopPlatform.WINDOWS, ((DesktopSession) d).desktopPlatform());

            String ns = s.matching("POST /session ").get(0);
            for (String k : new String[] {"\"appium:automationName\":\"Windows\"", "\"appium:app\":\"C:\\\\Windows\\\\System32\\\\notepad.exe\"",
                    "\"ms:waitForAppLaunch\":5"}) {
                assertTrue(ns.contains(k), k + " in " + ns);
            }
            assertTrue(ns.toLowerCase().contains("\"platformname\":\"windows\""), ns);
            assertFalse(ns.contains("platformVersion"), "a driver config version is not sent for a desktop app: " + ns);
            assertFalse(ns.contains("logconsole"), "GATF switches are never sent: " + ns);
            assertTrue(c.text().contains("[gatf] appium-windows Windows app notepad.exe via " + s.url() + " (session desk-1)"), c.text());

            // type 'hello' id@'15'   (id@ → accessibility id)
            List<WebElement> el = SeleniumTest.getElements(d, d, "id@'15'", null);
            assertEquals(1, el.size());
            assertEquals("accessibility id=15", lastFind(s));
            SeleniumTest.jsEvent(d, el.get(0), "fo");                       // the implicit focus before typing: nothing sent
            SeleniumTest.sendKeys("type", null, d, el.get(0), "hello", null, "notepad");
            assertTrue(last(s, "POST /session/:sid/element/el-1/value").contains("\"text\":\"hello\""), s.requests.toString());

            // ?? id@'15' text ='hello'
            assertEquals("hello", el.get(0).getText());

            // name@ → By.name, sent as Appium's name strategy
            SeleniumTest.getElements(d, d, "name@'Text Editor'", null);
            assertEquals("name=Text Editor", lastFind(s));
            SeleniumTest.getElements(d, d, "class@Edit", null);
            assertEquals("class name=Edit", lastFind(s));
            SeleniumTest.getElements(d, d, "tag@edit", null);
            assertEquals("tag name=edit", lastFind(s));
            SeleniumTest.getElements(d, d, "xpath@'//Edit[@AutomationId=\"15\"]'", null);
            assertEquals("xpath=//Edit[@AutomationId=\"15\"]", lastFind(s));
            // scoped to an element
            SeleniumTest.getElements(d, el.get(0), "name@'Close'", null);
            assertEquals("el-1 name=Close", lastFind(s));

            // attr@Value.Value → the attribute endpoint, no page JS
            assertEquals("attr:Value.Value", SeleniumTest.getAttributeValue(d, el.get(0), "Value.Value"));
            // typecl → a real click
            SeleniumTest.jsEvent(d, el.get(0), "cl");
            assertEquals(1, s.matching("POST /session/:sid/element/el-1/click").size());

            // the driver's own extensions run; window handles and timeouts pass through
            ((org.openqa.selenium.JavascriptExecutor) d).executeScript("windows: keys", Collections.singletonMap("actions", Collections.emptyList()));
            assertTrue(last(s, "POST /session/:sid/execute/sync").contains("\"script\":\"windows:keys\""), s.requests.toString());   // recorded without whitespace
            assertEquals(Collections.singleton("0x0001"), d.getWindowHandles());
            d.manage().timeouts().implicitlyWait(Duration.ofSeconds(2));
            assertEquals(1, s.matching("POST /session/:sid/timeouts").size());

            // a failure screenshot takes the Appium path (no devicePixelRatio JS, no AShot)
            File png = Files.createTempFile("gatf-desktop", ".png").toFile();
            png.deleteOnExit();
            SeleniumTest.screenshotAsFile(d, png.getPath());
            assertTrue(png.length() > 0, "screenshot written");
            assertEquals(1, s.matching("GET /session/:sid/screenshot").size());

            d.quit();
            assertEquals(1, s.matching("DELETE /session/:sid").size());
            assertEquals(1, s.matching("POST /session/:sid/execute").size(), "only the windows: extension ran: " + s.requests);
        }
    }

    @Test
    public void webOnlyCommandsAreStepErrorsThatNameTheLine() throws Exception {
        try (FakeAppiumDesktop s = new FakeAppiumDesktop("Windows", "Windows"); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            WebDriver d = open("appium-windows", notepad(), env(s));
            WebElement el = SeleniumTest.getElements(d, d, "id@'15'", null).get(0);
            int before = s.requests.size();
            stepError("goto", () -> d.get("https://example.com"));
            stepError("currentUrl", () -> d.getCurrentUrl());
            stepError("goto", () -> d.navigate().to("https://example.com"));
            stepError("back", () -> d.navigate().back());
            stepError("forward", () -> d.navigate().forward());
            stepError("refresh", () -> d.navigate().refresh());
            stepError("frame", () -> d.switchTo().frame(0));
            stepError("frame", () -> d.switchTo().frame("main"));
            stepError("frame", () -> d.switchTo().parentFrame());
            stepError("frame", () -> d.switchTo().defaultContent());   // frame main
            stepError("alert / confirm", () -> d.switchTo().alert());
            stepError("new tab / window", () -> d.switchTo().newWindow(WindowType.TAB));
            stepError("cookies", () -> d.manage().getCookies());
            stepError("cookies", () -> d.manage().addCookie(new Cookie("a", "b")));
            stepError("cookies", () -> d.manage().deleteAllCookies());
            stepError("javascript", () -> ((org.openqa.selenium.JavascriptExecutor) d).executeScript("return document.readyState"));
            stepError("javascript", () -> ((org.openqa.selenium.JavascriptExecutor) d).executeAsyncScript("arguments[0]()"));
            stepError("javascript", () -> ((org.openqa.selenium.JavascriptExecutor) d).executeScript("macos: keys"));
            stepError("printpdf", () -> ((org.openqa.selenium.PrintsPage) d).print(new PrintOptions()));
            stepError("the blur event (bl suffix)", () -> SeleniumTest.jsEvent(d, el, "bl"));
            stepError("the change event (ch suffix)", () -> SeleniumTest.jsEvent(d, el, "ch"));
            stepError("the backspace event (bk suffix)", () -> SeleniumTest.jsEvent(d, el, "bk"));
            // web locators
            for (String loc : new String[] {"css@'#main'", "cssselector@'.x'", "text@'Save'", "linkText@'Home'", "partialLinkText@'Ho'",
                    "jq@'.x'", "$@'.x'", "role@button[name=Save]", "label@'Email'", "testid@'save'"}) {
                String m = stepError("locator", () -> SeleniumTest.getElements(d, d, loc, null));
                assertTrue(m.contains("appium-windows finds elements with id@ (accessibility id), name@, class@, tag@ or xpath@"), m);
            }
            String rel = stepError("locator", () -> SeleniumTest.getElements(d, d, "id@'15'", "name@'x'", "near", null));
            assertTrue(rel.contains("near (relative locator) is web-only"), rel);
            // the internal helpers that would inject page JS stay quiet: jsChange / jsFocus are no-ops
            SeleniumTest.jsChange(d, el);
            SeleniumTest.jsFocus(d, el);
            assertEquals(before, s.requests.size(), "no web-only operation reached the server: " + s.requests.subList(before, s.requests.size()));
            for (String q : s.requests) {
                assertFalse(q.contains("/url") || q.contains("/frame") || q.contains("/cookie") || q.contains("/alert") || q.contains("/print")
                        || q.contains("/back") || q.contains("GatfUtil"), q);
            }
            d.quit();
        }
    }

    @Test
    public void textEditStepsBecomeMac2DriverCalls() throws Exception {
        try (FakeAppiumDesktop s = new FakeAppiumDesktop("mac", "Mac2"); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            Map<String, String> caps = new LinkedHashMap<String, String>();
            caps.put("bundleId", "com.apple.TextEdit");
            WebDriver d = open("appium-mac2", caps, env(s));
            assertTrue(d instanceof Mac2Driver && d instanceof DesktopSession, d.getClass().getName());
            String ns = s.matching("POST /session ").get(0);
            assertTrue(ns.contains("\"appium:automationName\":\"Mac2\"") && ns.contains("\"appium:bundleId\":\"com.apple.TextEdit\""), ns);
            assertTrue(ns.toLowerCase().contains("\"platformname\":\"mac\""), ns);
            assertTrue(c.text().contains("[gatf] appium-mac2 mac bundle com.apple.TextEdit via " + s.url() + " (session desk-1)"), c.text());

            WebElement tv = SeleniumTest.getElements(d, d, "class@XCUIElementTypeTextView", null).get(0);
            assertEquals("class name=XCUIElementTypeTextView", lastFind(s));
            SeleniumTest.sendKeys("type", null, d, tv, "hello from gatf", null, "textedit");
            assertEquals("hello from gatf", tv.getText());
            SeleniumTest.getElements(d, d, "id@'First Text View'", null);
            assertEquals("accessibility id=First Text View", lastFind(s));
            String tag = stepError("locator", () -> SeleniumTest.getElements(d, d, "tag@textView", null));
            assertTrue(tag.contains("use class@ with the element type"), tag);
            ((org.openqa.selenium.JavascriptExecutor) d).executeScript("macos: keys", Collections.singletonMap("keys", Collections.emptyList()));
            stepError("javascript", () -> ((org.openqa.selenium.JavascriptExecutor) d).executeScript("windows: keys"));
            stepError("goto", () -> d.get("https://example.com"));
            d.quit();
        }
    }

    @Test
    public void desktopIsNeverMobileAndDeviceCloudsAreIgnored() throws Exception {
        assertNull(MobilePlatform.ofKey("appium-windows"));
        assertNull(MobilePlatform.ofKey("appium-mac2"));
        assertNull(MobilePlatform.of("Windows"));
        assertNull(MobilePlatform.of("mac"));
        try (FakeAppiumDesktop s = new FakeAppiumDesktop("Windows", "Windows"); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            Map<String, String> e = CloudDriversTest.bs();   // GATF_CLOUD=browserstack with credentials
            e.put("GATF_CLOUD_DEVICE", "Google Pixel 7");
            e.put("GATF_CLOUD_APP", "bs://f00d");
            e.put("GATF_APPIUM_URL", s.url());
            WebDriver d = open("appium-windows", notepad(), e);
            assertTrue(d instanceof DesktopSession);
            assertTrue(c.text().contains("[gatf] GATF_CLOUD is ignored for appium-windows: desktop apps run on a local Appium server"), c.text());
            assertEquals(1, s.matching("POST /session ").size(), "the session went to the local server, not a cloud hub");
            assertFalse(s.matching("POST /session ").get(0).contains("bstack"), "no vendor options");
            // touch commands stay mobile-only: a desktop session is not an Appium mobile session
            MobilePlatform.MobileStepError x = assertThrows(MobilePlatform.MobileStepError.class, () -> AppiumTouch.require(d, "tap", WHERE));
            assertTrue(x.getMessage().startsWith("tap failed at " + WHERE + ": tap needs an Appium session (open appium-android | appium-ios)"), x.getMessage());
            d.quit();
            CloudDriversTest.assertClean("console/log output", c.text());
            for (String q : s.requests) CloudDriversTest.assertClean("request", q);
        }
    }

    @Test
    public void windowsNeedsAnAppAndStartFailuresAreRedacted() throws Exception {
        try (FakeAppiumDesktop s = new FakeAppiumDesktop("Windows", "Windows"); CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            IllegalStateException x = assertThrows(IllegalStateException.class, () -> open("appium-windows", null, env(s)));
            assertTrue(x.getMessage().startsWith("appium-windows needs an app: set the capability app"), x.getMessage());
            assertTrue(s.requests.isEmpty(), "no session was requested: " + s.requests);
            // attaching to a running window is enough
            Map<String, String> attach = new LinkedHashMap<String, String>();
            attach.put("appTopLevelWindow", "0x1A2B");
            open("appium-windows", attach, env(s)).quit();
            assertTrue(s.matching("POST /session ").get(0).contains("\"appium:appTopLevelWindow\":\"0x1A2B\""), s.requests.toString());
        }
        try (CloudDriversTest.Capture c = new CloudDriversTest.Capture()) {
            Map<String, String> e = CloudDriversTest.bs();
            e.put("GATF_APPIUM_URL", "http://" + CloudDriversTest.USER + ":" + CloudDriversTest.KEY + "@127.0.0.1:1");
            DesktopDrivers.FACTORY = (p, cc, caps) -> { throw new IllegalStateException("refused by http://" + CloudDriversTest.USER + ":" + CloudDriversTest.KEY + "@127.0.0.1:1\nstack"); };
            IllegalStateException x = assertThrows(IllegalStateException.class, () -> open("appium-windows", notepad(), e));
            assertTrue(x.getMessage().startsWith("Could not start an appium-windows Windows app notepad.exe session via http://***@127.0.0.1:1: "), x.getMessage());
            CloudDriversTest.assertClean("session error", x.getMessage());
            CloudDriversTest.assertClean("console/log output", c.text());
        } finally {
            DesktopDrivers.FACTORY = DesktopDrivers.DEFAULT;
        }
    }

    static String lastFind(FakeAppiumDesktop s) {
        assertFalse(s.finds.isEmpty(), "no element search in " + s.requests);
        return s.finds.get(s.finds.size() - 1);
    }

    static String last(FakeAppiumDesktop s, String prefix) {
        List<String> m = s.matching(prefix);
        assertFalse(m.isEmpty(), "no request " + prefix + " in " + s.requests);
        return m.get(m.size() - 1).trim();
    }

    /** Runs a step that must fail as a desktop step error at {@link #WHERE}; returns the message. */
    static String stepError(String step, Executable e) {
        DesktopPlatform.DesktopStepError x = assertThrows(DesktopPlatform.DesktopStepError.class, e, step);
        assertTrue(x.getMessage().startsWith(step + " failed at " + WHERE + ": "), x.getMessage());
        assertTrue(x.getMessage().contains("web-only") || x.getMessage().contains("is not available on") || x.getMessage().contains("web locator"), x.getMessage());
        return x.getMessage();
    }
}
