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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.HasCapabilities;
import org.openqa.selenium.ImmutableCapabilities;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;
import org.openqa.selenium.interactions.Sequence;

import com.gatf.selenium.desktop.DesktopPlatform;
import com.gatf.selenium.desktop.DesktopSession;
import com.gatf.selenium.vision.RegionElement;
import com.gatf.selenium.vision.VisionLocators;

/**
 * Δ193 R2: image@ / ocr@ through {@code SeleniumTest#getElements} on fake web and desktop drivers (java.lang.reflect.Proxy):
 * the screenshot → region → W3C pointer action mapping, device-pixel-ratio scaling, strictness and the miss / error paths.
 */
class VisionLocatorsR2Test {

    @TempDir
    Path tmp;

    @AfterEach
    void clear() {
        VisionLocators.clear();
    }

    /** What the fake driver saw. */
    static final class Seen {
        final List<Map<String, Object>> actions = new ArrayList<Map<String, Object>>();
        final List<String> scripts = new ArrayList<String>();
        final List<Object[]> scriptArgs = new ArrayList<Object[]>();
    }

    /** A screen with the pay button drawn at CSS (cssX, cssY) at the given ratio. */
    static byte[] screen(int cssW, int cssH, double dpr, int[]... cssButtons) throws Exception {
        BufferedImage img = new BufferedImage((int) (cssW * dpr), (int) (cssH * dpr), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(240, 242, 245));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        Random r = new Random(7);
        for (int i = 0; i < 30; i++) {
            g.setColor(new Color(r.nextInt(255), r.nextInt(255), r.nextInt(255)));
            g.fillRect(r.nextInt(img.getWidth()), r.nextInt(img.getHeight()), 8, 4);
        }
        g.dispose();
        for (int[] b : cssButtons) button(img, (int) Math.round(b[0] * dpr), (int) Math.round(b[1] * dpr), dpr);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(img, "png", o);
        return o.toByteArray();
    }

    static void button(BufferedImage img, int x, int y, double s) {
        Graphics2D g = img.createGraphics();
        g.translate(x, y);
        g.scale(s, s);
        g.setColor(new Color(30, 110, 220));
        g.fillRect(0, 0, 80, 30);
        g.setColor(Color.WHITE);
        g.fillOval(8, 6, 18, 18);
        g.fillRect(34, 12, 38, 6);
        g.dispose();
    }

    File template() throws Exception {
        BufferedImage t = new BufferedImage(80, 30, BufferedImage.TYPE_INT_RGB);
        button(t, 0, 0, 1);
        File f = tmp.resolve("pay.png").toFile();
        ImageIO.write(t, "png", f);
        return f;
    }

    static WebDriver web(Seen seen, byte[] png, int innerWidth, double dpr) {
        return (WebDriver) Proxy.newProxyInstance(VisionLocatorsR2Test.class.getClassLoader(),
                new Class<?>[] { WebDriver.class, JavascriptExecutor.class, TakesScreenshot.class, Interactive.class, HasCapabilities.class },
                (p, m, a) -> handle(seen, png, p, m.getName(), a, Arrays.asList((Object) (long) innerWidth, dpr)));
    }

    static WebDriver desktop(Seen seen, byte[] png) {
        return (WebDriver) Proxy.newProxyInstance(VisionLocatorsR2Test.class.getClassLoader(),
                new Class<?>[] { WebDriver.class, JavascriptExecutor.class, TakesScreenshot.class, Interactive.class, HasCapabilities.class, DesktopSession.class },
                (p, m, a) -> {
                    switch (m.getName()) {
                        case "desktopPlatform": return DesktopPlatform.WINDOWS;
                        case "where": return "t.sel:3";
                        case "bindWhere": return null;
                        default: return handle(seen, png, p, m.getName(), a, null);
                    }
                });
    }

    @SuppressWarnings("unchecked")
    static Object handle(Seen seen, byte[] png, Object proxy, String name, Object[] a, Object viewport) {
        switch (name) {
            case "getScreenshotAs": return ((OutputType<Object>) a[0]).convertFromPngBytes(png);
            case "executeScript":
                seen.scripts.add((String) a[0]);
                seen.scriptArgs.add((Object[]) a[1]);
                if (((String) a[0]).contains("innerWidth")) return viewport;
                if (((String) a[0]).contains(RegionElement.MARKER_ID) && ((String) a[0]).contains("createElement")) return fakeElement();
                return null;
            case "perform":
                for (Sequence s : (Collection<Sequence>) a[0]) seen.actions.add(s.encode());
                return null;
            case "resetInputState": return null;
            case "getCapabilities": return new ImmutableCapabilities("platformName", "windows");
            case "hashCode": return System.identityHashCode(proxy);
            case "equals": return proxy == a[0];
            case "toString": return "fake";
            default: throw new UnsupportedOperationException(name);
        }
    }

    static WebElement fakeElement() {
        return (WebElement) Proxy.newProxyInstance(VisionLocatorsR2Test.class.getClassLoader(), new Class<?>[] { WebElement.class },
                (p, m, a) -> m.getName().equals("toString") ? "marker" : null);
    }

    /** The pointer moves / downs / ups and key presses, as "move x,y", "down", "up", "key c". */
    @SuppressWarnings("unchecked")
    static List<String> steps(Seen seen) {
        List<String> out = new ArrayList<String>();
        for (Map<String, Object> seq : seen.actions) {
            for (Map<String, Object> act : (List<Map<String, Object>>) seq.get("actions")) {
                String t = String.valueOf(act.get("type"));
                if (t.equals("pointerMove")) out.add("move " + act.get("x") + "," + act.get("y") + " " + act.get("origin"));
                else if (t.equals("pointerDown")) out.add("down");
                else if (t.equals("pointerUp")) out.add("up");
                else if (t.equals("keyDown")) out.add("key " + act.get("value"));
            }
        }
        return out;
    }

    @Test
    void imageClickLandsOnTheRegionCentreInCssPixelsAtDprTwo() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> n.equals("pay.png") ? tpl : null);
        Seen seen = new Seen();
        WebDriver d = web(seen, screen(800, 500, 2, new int[] { 301, 151 }), 800, 2);
        List<WebElement> els = SeleniumTest.getElements(d, d, "image@'pay.png'", null);
        assertEquals(1, els.size());
        RegionElement e = (RegionElement) els.get(0);
        assertEquals(301, e.getLocation().getX(), 1);
        assertEquals(151, e.getLocation().getY(), 1);
        assertEquals(80, e.getSize().getWidth(), 1);
        assertTrue(seen.scripts.get(0).contains("remove()"), "the old marker goes before the screenshot");
        e.click();
        // the button's centre in CSS px: (301 + 40, 151 + 15)
        List<String> st = steps(seen);
        assertEquals(3, st.size(), st.toString());
        assertTrue(st.get(0).matches("move 34[01],16[56] viewport"), st.toString());
        assertEquals("down", st.get(1));
        assertEquals("up", st.get(2));
        // imgsave / readimgtext crop: the region's pixels at the screen's ratio
        assertEquals(160, e.image().getWidth(), 2);
        assertEquals(60, e.image().getHeight(), 2);
    }

    @Test
    void typeClicksThenSendsKeys() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> tpl);
        Seen seen = new Seen();
        WebDriver d = web(seen, screen(600, 400, 1, new int[] { 50, 60 }), 600, 1);
        WebElement e = SeleniumTest.getElements(d, d, "image@pay.png", null).get(0);
        e.sendKeys("ok");
        List<String> st = steps(seen);
        assertEquals(Arrays.asList("move 90,75 viewport", "down", "up", "key o", "key k"), st);
    }

    @Test
    void hoverOnTheWebUsesTheClickThroughMarker() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> tpl);
        Seen seen = new Seen();
        WebDriver d = web(seen, screen(600, 400, 1, new int[] { 50, 60 }), 600, 1);
        RegionElement e = (RegionElement) SeleniumTest.getElements(d, d, "image@pay.png", null).get(0);
        WebElement marker = e.getWrappedElement();
        assertEquals("marker", marker.toString());
        String js = seen.scripts.get(seen.scripts.size() - 1);
        assertTrue(js.contains("pointer-events:none") && js.contains("position:fixed"), js);
        assertEquals(Arrays.asList(50, 60, 80, 30), Arrays.asList(seen.scriptArgs.get(seen.scriptArgs.size() - 1)));
    }

    @Test
    void desktopUsesTheSessionScreenshotWithoutPageScript() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> tpl);
        Seen seen = new Seen();
        WebDriver d = desktop(seen, screen(1024, 768, 1, new int[] { 500, 300 }));
        List<WebElement> els = SeleniumTest.getElements(d, d, "image@pay.png", null);   // not DesktopLocators' "web-only locator" error
        assertEquals(1, els.size());
        assertTrue(seen.scripts.isEmpty(), "no page JavaScript on a desktop session: " + seen.scripts);
        els.get(0).click();
        assertEquals("move 540,315 viewport", steps(seen).get(0));
        UnsupportedOperationException u = assertThrows(UnsupportedOperationException.class, () -> ((RegionElement) els.get(0)).getWrappedElement());
        assertTrue(u.getMessage().contains("desktop session supports click, type and clear"), u.getMessage());
    }

    @Test
    void desktopRetinaNeedsTheDprOption() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> tpl);
        Seen seen = new Seen();
        // a Retina Mac: the screenshot is in pixels, the session clicks in points
        WebDriver d = desktop(seen, screen(700, 400, 2, new int[] { 100, 100 }));
        SeleniumTest.getElements(d, d, "image@'pay.png'[dpr=2]", null).get(0).click();
        assertEquals("move 140,115 viewport", steps(seen).get(0));
    }

    @Test
    void twoMatchesFailStrictlyAndAMissSaysWhy() throws Exception {
        File tpl = template();
        VisionLocators.options(null, n -> tpl);
        WebDriver two = web(new Seen(), screen(800, 400, 1, new int[] { 50, 50 }, new int[] { 500, 300 }), 800, 1);
        SemanticLocators.StrictViolation v = assertThrows(SemanticLocators.StrictViolation.class, () -> SeleniumTest.getElements(two, two, "image@pay.png", null));
        assertTrue(v.getMessage().startsWith("Strict locator image@pay.png matched 2 elements"), v.getMessage());

        WebDriver none = web(new Seen(), screen(800, 400, 1), 800, 1);
        assertTrue(SeleniumTest.getElements(none, none, "image@pay.png", null).isEmpty());
        String miss = VisionLocators.takeMiss();
        assertTrue(miss != null && miss.startsWith("image@pay.png: best match ") && miss.contains("below the threshold 0.9"), miss);
        assertNull(VisionLocators.takeMiss());   // taken once
    }

    @Test
    void anUnchangedScreenIsNotSearchedAgainWhileAWaitPolls() throws Exception {
        WebDriver d = web(new Seen(), screen(400, 300, 2), 400, 2);
        List<String> calls = new ArrayList<String>();
        Supplier<Void> restore = installOcr((img, lang) -> {
            calls.add(lang);
            return Arrays.asList(new com.gatf.selenium.vision.OcrMatcher.Word("Cancel", 20, 20, 90, 30, 92));
        });
        try {
            for (int i = 0; i < 3; i++) {
                assertTrue(SeleniumTest.getElements(d, d, "ocr@Checkout", null).isEmpty());
                assertTrue(VisionLocators.takeMiss().startsWith("ocr@Checkout: text not on screen; read: Cancel"));
            }
            assertEquals(1, calls.size(), "read once for three polls of the same screen");
            // another locator on the same screen is searched
            assertEquals(1, SeleniumTest.getElements(d, d, "ocr@Cancel", null).size());
            assertEquals(2, calls.size());
            // a changed screen is searched again
            WebDriver changed = web(new Seen(), screen(400, 300, 2, new int[] { 10, 10 }), 400, 2);
            assertTrue(SeleniumTest.getElements(changed, changed, "ocr@Checkout", null).isEmpty());
            assertEquals(3, calls.size());
        } finally {
            restore.get();
        }
    }

    @Test
    void setupProblemsAreVisionErrorsNotRetries() throws Exception {
        VisionLocators.options(null, n -> tmp.resolve("missing.png").toFile());
        WebDriver d = web(new Seen(), screen(300, 200, 1), 300, 1);
        VisionLocators.VisionError e = assertThrows(VisionLocators.VisionError.class, () -> SeleniumTest.getElements(d, d, "image@missing.png", null));
        assertEquals("image@missing.png: file not found (looked next to the script, then in the test resources)", e.getMessage());
        e = assertThrows(VisionLocators.VisionError.class, () -> SeleniumTest.getElements(d, d, "image@x.png[threshold=7]", null));
        assertTrue(e.getMessage().contains("[threshold] must be between"), e.getMessage());
    }

    @Test
    void ocrGoesThroughTheSharedEngine() throws Exception {
        Seen seen = new Seen();
        WebDriver d = web(seen, screen(400, 300, 2), 400, 2);
        List<String> langs = new ArrayList<String>();
        Supplier<Void> restore = installOcr((img, lang) -> {
            langs.add(lang + " " + img.getWidth());
            return Arrays.asList(new com.gatf.selenium.vision.OcrMatcher.Word("Pay", 200, 100, 60, 30, 92),
                    new com.gatf.selenium.vision.OcrMatcher.Word("now", 266, 100, 60, 30, 90));
        });
        try {
            WebElement e = SeleniumTest.getElements(d, d, "ocr@'Pay now'", null).get(0);
            assertEquals("Pay now", e.getText());
            assertEquals(Arrays.asList("eng 800"), langs);   // dpr 2: read as is
            e.click();
            assertEquals("move 131,57 viewport", steps(seen).get(0));   // words span px 200..326 x 100..130: CSS 100..163 x 50..65
            assertFalse(e.isSelected());
            assertSame(e, e);
        } finally {
            restore.get();
        }
    }

    static Supplier<Void> installOcr(com.gatf.selenium.vision.VisionResolver.Ocr ocr) throws Exception {
        java.lang.reflect.Field f = VisionLocators.class.getDeclaredField("OCR_OVERRIDE");
        f.setAccessible(true);
        Object old = f.get(null);
        f.set(null, ocr);
        return () -> {
            try {
                f.set(null, old);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            return null;
        };
    }
}
