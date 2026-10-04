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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.interactions.Actions;

import com.gatf.selenium.vision.RegionElement;
import com.gatf.selenium.vision.TesseractOcr;
import com.gatf.selenium.vision.VisionLocators;

/**
 * Δ193 accept, on a real headless Chrome: buttons drawn on a canvas (no DOM to find them by) are clicked by
 * {@code image@} and by {@code ocr@}, hovered, typed into, a near-miss template fails with its best score, two equal
 * buttons fail strictly, and a 1x template still clicks the right spot on a device-pixel-ratio 2 screen.
 *
 * <p>Runs when a {@code chromedriver} is on the PATH (or {@code webdriver.chrome.driver} is set); the OCR cases also
 * need tesseract's native library and English data. {@code GATF_VISION_IT=0} skips it; {@code GATF_CHROME_BINARY}
 * picks the browser. The driver's version check is off, so a Chrome newer than the driver still runs it.
 */
class VisionChromeIT {

    @TempDir
    Path tmp;

    private WebDriver d;

    @AfterEach
    void quit() {
        VisionLocators.clear();
        if (d != null) d.quit();
    }

    static boolean chromedriver() {
        if ("0".equals(System.getenv("GATF_VISION_IT"))) return false;
        if (System.getProperty("webdriver.chrome.driver") != null) return true;
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String p : path.split(File.pathSeparator)) if (new File(p, "chromedriver").canExecute()) return true;
        return false;
    }

    /** Tesseract's library and English data are there: it reads a rendered word (a blank image proves nothing). */
    static boolean tesseract() {
        try {
            BufferedImage img = new BufferedImage(240, 60, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, 240, 60);
            g.setColor(java.awt.Color.BLACK);
            g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 32));
            g.drawString("Hello", 20, 42);
            g.dispose();
            return new TesseractOcr(System.getenv("TESSDATA_PREFIX")).words(img, "eng").stream().anyMatch(w -> w.text.contains("ell"));
        } catch (Throwable e) {
            return false;
        }
    }

    WebDriver chrome(double dpr) {
        assumeTrue(chromedriver(), "no chromedriver on the PATH");
        ChromeOptions o = new ChromeOptions();
        o.addArguments("--headless=new", "--no-sandbox", "--disable-gpu", "--hide-scrollbars", "--window-size=1000,700",
                "--force-device-scale-factor=" + dpr);
        String bin = System.getenv("GATF_CHROME_BINARY");
        if (bin != null && !bin.isEmpty()) o.setBinary(bin);
        ChromeDriverService s = new ChromeDriverService.Builder().withBuildCheckDisabled(true).build();
        d = new ChromeDriver(s, o);
        return d;
    }

    void open(String hash) {
        File page = Paths.get("src/test/resources/vision/canvas-buttons.html").toAbsolutePath().toFile();
        d.get(page.toURI() + "#" + hash);
        d.navigate().refresh();   // a hash change alone does not re-run the page script
    }

    String status() {
        return String.valueOf(((JavascriptExecutor) d).executeScript("return document.getElementById('status').textContent"));
    }

    void resetStatus() {
        ((JavascriptExecutor) d).executeScript("document.getElementById('status').textContent = 'idle'");
    }

    /** The "Pay now" button cut from a dpr-1 screenshot, as a user would crop it, saved as pay.png. */
    File cutTemplate() throws Exception {
        open("40,40");
        List<?> r = (List<?>) ((JavascriptExecutor) d).executeScript("return window.__button('pay')");
        BufferedImage shot = ImageIO.read(new ByteArrayInputStream(((TakesScreenshot) d).getScreenshotAs(OutputType.BYTES)));
        int x = ((Number) r.get(0)).intValue(), y = ((Number) r.get(1)).intValue(), w = ((Number) r.get(2)).intValue(), h = ((Number) r.get(3)).intValue();
        File f = tmp.resolve("pay.png").toFile();
        ImageIO.write(shot.getSubimage(x - 2, y - 2, w + 4, h + 4), "png", f);
        return f;
    }

    List<WebElement> find(String locator) {
        return SeleniumTest.getElements(d, d, locator, null);
    }

    @Test
    void imageClickHoverAndStrictnessOnACanvas() throws Exception {
        chrome(1);
        File tpl = cutTemplate();
        VisionLocators.options(null, n -> n.equals("pay.png") ? tpl : null);
        open("300,180");   // the button has moved
        List<WebElement> els = find("image@pay.png");
        assertEquals(1, els.size());
        RegionElement e = (RegionElement) els.get(0);
        assertEquals(298, e.getLocation().getX(), 2);
        assertEquals(178, e.getLocation().getY(), 2);
        e.click();
        assertEquals("clicked:pay", status());

        // hover / double-click go through Actions to the click-through marker over the region
        resetStatus();
        new Actions(d).moveToElement(find("image@pay.png").get(0)).perform();
        assertEquals("hover:pay", status());
        new Actions(d).moveByOffset(0, 0).perform();

        // a near miss: the same button without its icon, below the 0.9 threshold
        open("300,180,plain");
        assertTrue(find("image@pay.png").isEmpty());
        String miss = VisionLocators.takeMiss();
        assertTrue(miss.startsWith("image@pay.png: best match 0.") && miss.contains("below the threshold 0.9"), miss);

        // two equal buttons: strict
        open("40,40,dup");
        SemanticLocators.StrictViolation v = assertThrows(SemanticLocators.StrictViolation.class, () -> find("image@pay.png"));
        assertTrue(v.getMessage().startsWith("Strict locator image@pay.png matched 2 elements"), v.getMessage());
    }

    @Test
    void aOneXTemplateClicksTheRightSpotOnADprTwoScreen() throws Exception {
        chrome(1);
        File tpl = cutTemplate();
        d.quit();
        d = null;
        chrome(2);
        VisionLocators.options(null, n -> tpl);
        open("120,260");
        assertEquals(2L, ((Number) ((JavascriptExecutor) d).executeScript("return window.devicePixelRatio")).longValue());
        RegionElement e = (RegionElement) find("image@pay.png").get(0);
        assertEquals(118, e.getLocation().getX(), 2);   // CSS px, not screenshot px
        assertEquals(258, e.getLocation().getY(), 2);
        e.click();
        assertEquals("clicked:pay", status());
        assertEquals(408, e.image().getWidth(), 6);       // the crop is in device pixels
    }

    @Test
    void insideAFrameTheTopLevelViewportSetsTheRatio() throws Exception {
        chrome(1);
        File tpl = cutTemplate();
        VisionLocators.options(null, n -> tpl);
        // the frame is 640 px wide in a 1000 px window, 150 px from the left and 120 px from the top
        File host = tmp.resolve("host.html").toFile();
        java.nio.file.Files.write(host.toPath(), ("<!DOCTYPE html><html><body style='margin:0'><div style='height:120px'>host</div>"
                + "<iframe id='f' src='" + Paths.get("src/test/resources/vision/canvas-buttons.html").toAbsolutePath().toUri() + "#200,150'"
                + " style='position:absolute;left:150px;top:120px;width:640px;height:560px;border:0'></iframe></body></html>").getBytes("UTF-8"));
        d.get(host.toURI().toString());
        d.switchTo().frame("f");
        RegionElement e = (RegionElement) find("image@pay.png").get(0);
        assertEquals(150 + 198, e.getLocation().getX(), 2);   // top-level viewport coordinates
        assertEquals(120 + 148, e.getLocation().getY(), 2);
        e.click();
        assertEquals("clicked:pay", status());
    }

    @Test
    void ocrClicksTypesAndReads() throws Exception {
        assumeTrue(tesseract(), "no tesseract native library / eng data");
        for (double dpr : new double[] { 1, 2 }) {
            if (d != null) d.quit();
            chrome(dpr);
            VisionLocators.options(System.getenv("TESSDATA_PREFIX"), n -> null);
            open("250,150");
            find("ocr@'Pay now'").get(0).click();
            assertEquals("clicked:pay", status(), "dpr " + dpr);
            find("ocr@'=Cancel'").get(0).click();
            assertEquals("clicked:cancel", status(), "dpr " + dpr);
            // the input's placeholder, read off the screen: click into it and type
            find("ocr@'Your name'").get(0).sendKeys("alice");
            assertEquals("alice", ((JavascriptExecutor) d).executeScript("return document.getElementById('name').value"), "dpr " + dpr);
            // not on screen: the miss lists what was read
            assertTrue(find("ocr@'Checkout'").isEmpty());
            String miss = VisionLocators.takeMiss();
            assertTrue(miss.startsWith("ocr@Checkout: text not on screen; read: ") && miss.contains("Pay now"), miss);
        }
    }
}
