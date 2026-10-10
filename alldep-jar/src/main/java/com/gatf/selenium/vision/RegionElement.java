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
package com.gatf.selenium.vision;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.Point;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WrapsElement;
import org.openqa.selenium.interactions.Actions;

/**
 * Δ193: what an {@code image@} / {@code ocr@} locator finds: a screen region that acts like an element.
 * <ul>
 * <li>click / type / clear act at the region's centre with W3C pointer and key actions in click coordinates (CSS px of
 *     the viewport on the web; the session's coordinates on a desktop app);</li>
 * <li>hover, double-click and the other {@code Actions}-based steps work on the web: the element this wraps is an
 *     invisible, click-through marker placed over the region, so a move to it lands on the region's centre and the
 *     page underneath gets the events. A desktop session has no page to place it in, so those steps fail clearly;</li>
 * <li>{@code getText()} is the text read (ocr@), the rect is the region, the screenshot is the region's pixels.</li>
 * </ul>
 */
public final class RegionElement implements WebElement, WrapsElement {

    /** The marker's id; one per document, moved to each new region and removed before every screenshot. */
    public static final String MARKER_ID = "__gatf_vision_region__";

    static final String PLACE_MARKER_JS =
            // the region is in top-level viewport coordinates: inside a same-origin frame, subtract the frames' offsets
            "var ox = 0, oy = 0; try { var w = window; while (w !== w.top && w.frameElement) { var fr = w.frameElement.getBoundingClientRect();"
            + " ox += fr.left + w.frameElement.clientLeft; oy += fr.top + w.frameElement.clientTop; w = w.parent; } } catch (e) {}"
            + "var d = document.getElementById('" + MARKER_ID + "');"
            + "if (!d) { d = document.createElement('div'); d.id = '" + MARKER_ID + "'; d.setAttribute('aria-hidden', 'true'); }"
            + "d.style.cssText = 'position:fixed;margin:0;padding:0;border:0;opacity:0;pointer-events:none;z-index:2147483647;'"
            + " + 'left:' + (arguments[0] - ox) + 'px;top:' + (arguments[1] - oy) + 'px;width:' + arguments[2] + 'px;height:' + arguments[3] + 'px';"
            + "(document.body || document.documentElement).appendChild(d); return d;";

    static final String REMOVE_MARKER_JS = "var d = document.getElementById('" + MARKER_ID + "'); if (d) d.remove();";

    static final String CLEAR_ACTIVE_JS =
            "var e = document.activeElement; if (!e) return false;"
            + "if ('value' in e && !(e instanceof HTMLButtonElement)) { e.value = '';"
            + " e.dispatchEvent(new Event('input', {bubbles: true})); e.dispatchEvent(new Event('change', {bubbles: true})); return true; }"
            + "if (e.isContentEditable) { e.textContent = ''; e.dispatchEvent(new Event('input', {bubbles: true})); return true; }"
            + "return false;";

    private final WebDriver driver;
    private final Region region;
    private final Region pixels;
    private final BufferedImage shot;
    private final boolean desktop;
    private final String locator;

    public RegionElement(WebDriver driver, Region clickRegion, Region pixelRegion, BufferedImage shot, boolean desktop, String locator) {
        this.driver = driver;
        this.region = clickRegion;
        this.pixels = pixelRegion;
        this.shot = shot;
        this.desktop = desktop;
        this.locator = locator;
    }

    /** The region in click coordinates. */
    public Region region() {
        return region;
    }

    /** The region's pixels, cut from the screenshot it was found on. */
    public BufferedImage image() {
        return VisionResolver.crop(shot, pixels);
    }

    public String locator() {
        return locator;
    }

    public boolean isDesktop() {
        return desktop;
    }

    private Actions at() {
        return new Actions(driver).moveToLocation(region.cx(), region.cy());
    }

    @Override
    public void click() {
        at().click().perform();
    }

    @Override
    public void sendKeys(CharSequence... keysToSend) {
        click();
        new Actions(driver).sendKeys(keysToSend).perform();
    }

    @Override
    public void clear() {
        click();
        if (!desktop && driver instanceof JavascriptExecutor) {
            ((JavascriptExecutor) driver).executeScript(CLEAR_ACTIVE_JS);
            return;
        }
        Keys mod = String.valueOf(platform()).toLowerCase().contains("mac") ? Keys.COMMAND : Keys.CONTROL;
        new Actions(driver).keyDown(mod).sendKeys("a").keyUp(mod).sendKeys(Keys.BACK_SPACE).perform();
    }

    private Object platform() {
        try {
            return driver instanceof org.openqa.selenium.HasCapabilities ? ((org.openqa.selenium.HasCapabilities) driver).getCapabilities().getPlatformName() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public void submit() {
        throw new UnsupportedOperationException(locator + " is a screen region, not a form: click the submit button by its image or text instead");
    }

    /** The click-through marker over the region (web only), for the steps that move the pointer to an element. */
    @Override
    public WebElement getWrappedElement() {
        if (desktop || !(driver instanceof JavascriptExecutor)) {
            throw new UnsupportedOperationException(locator + " on a desktop session supports click, type and clear; hover, double-click and drag need a web page");
        }
        Object o = ((JavascriptExecutor) driver).executeScript(PLACE_MARKER_JS, region.x, region.y, region.w, region.h);
        if (!(o instanceof WebElement)) throw new WebDriverException(locator + ": could not place the region marker in the page");
        return (WebElement) o;
    }

    @Override
    public String getTagName() {
        return "region";
    }

    @Override
    public String getAttribute(String name) {
        return null;
    }

    @Override
    public String getDomAttribute(String name) {
        return null;
    }

    @Override
    public String getDomProperty(String name) {
        return null;
    }

    @Override
    public boolean isSelected() {
        return false;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean isDisplayed() {
        return true;
    }

    /** The text read (ocr@), or empty (image@). */
    @Override
    public String getText() {
        return region.text;
    }

    @Override
    public List<WebElement> findElements(By by) {
        return new ArrayList<WebElement>();
    }

    @Override
    public WebElement findElement(By by) {
        throw new NoSuchElementException(locator + " is a screen region: it has no child elements");
    }

    @Override
    public Point getLocation() {
        return new Point(region.x, region.y);
    }

    @Override
    public Dimension getSize() {
        return new Dimension(region.w, region.h);
    }

    @Override
    public Rectangle getRect() {
        return new Rectangle(region.x, region.y, region.h, region.w);
    }

    @Override
    public String getCssValue(String propertyName) {
        return "";
    }

    @Override
    public <X> X getScreenshotAs(OutputType<X> target) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try {
            ImageIO.write(image(), "png", b);
        } catch (IOException e) {
            throw new WebDriverException(e);
        }
        return target.convertFromPngBytes(b.toByteArray());
    }

    @Override
    public String toString() {
        return locator + " " + region.describe(region.text.isEmpty());
    }
}
