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
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import javax.imageio.ImageIO;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/**
 * Δ193: {@code image@} / {@code ocr@} locators for {@code SeleniumTest#getElements}: screenshot (the page's viewport
 * on the web, the session's screenshot on a desktop app, taken at ratio 1 unless the locator says {@code [dpr=]}), resolve with {@link VisionResolver}, and hand back the match
 * as a {@link RegionElement}. Per-thread options (the tesseract data path, how a template path becomes a file) are set
 * by the running script before each search, as for the semantic locators.
 */
public final class VisionLocators {

    private VisionLocators() {}

    /** A setup problem (missing template, flat template, no OCR engine): waits do not retry it. */
    public static final class VisionError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public VisionError(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static final class Options {
        final String tessDataPath;
        final Function<String, File> files;

        Options(String tessDataPath, Function<String, File> files) {
            this.tessDataPath = tessDataPath;
            this.files = files;
        }
    }

    /**
     * The top-level viewport's width and the device-pixel ratio. The screenshot is the top-level viewport even when the
     * script is inside a frame, so a frame's own width would skew the measured ratio; a cross-origin parent hides it,
     * and then (width 0) the reported ratio is used.
     */
    static final String VIEWPORT_JS = "var w = 0; try { w = window.top.innerWidth; } catch (e) { w = 0; } return [w || 0, window.devicePixelRatio || 1];";

    /** The last miss on this thread: an unchanged screen for the same locator is not matched or OCR'd again. */
    private static final ThreadLocal<Object[]> LAST_SEEN = new ThreadLocal<Object[]>();

    private static final ThreadLocal<Options> OPTIONS = new ThreadLocal<Options>();
    private static final ThreadLocal<String> LAST_MISS = new ThreadLocal<String>();

    /** Tests only: replaces tesseract. */
    static volatile VisionResolver.Ocr OCR_OVERRIDE = null;

    /** Set by the running script: the tesseract data path and how a template path resolves to a file. */
    public static void options(String tessDataPath, Function<String, File> files) {
        OPTIONS.set(new Options(tessDataPath, files));
    }

    public static void clear() {
        OPTIONS.remove();
        LAST_MISS.remove();
        LAST_SEEN.remove();
    }

    /** Why the last search on this thread found nothing (best score / confidence / what was read), then forgotten. */
    public static String takeMiss() {
        String m = LAST_MISS.get();
        LAST_MISS.remove();
        return m;
    }

    public static VisionResolver.Ocr ocr() {
        VisionResolver.Ocr o = OCR_OVERRIDE;
        if (o != null) return o;
        Options op = OPTIONS.get();
        return new TesseractOcr(op == null ? null : op.tessDataPath);
    }

    /** The shared engine's whole-image text (the {@code ocr} / {@code readimgtext} commands). */
    public static String text(BufferedImage img, String tessDataPath) {
        VisionResolver.Ocr o = OCR_OVERRIDE;
        if (o != null) {
            StringBuilder b = new StringBuilder();
            for (List<OcrMatcher.Word> l : OcrMatcher.lines(o.words(img, "eng"))) b.append(OcrMatcher.join(l, 0, l.size() - 1)).append('\n');
            return b.toString();
        }
        return new TesseractOcr(tessDataPath).text(img);
    }

    /** Finds {@code by@classifier} ({@code image} / {@code ocr}) on {@code d}'s screen: one region, or none. */
    public static List<WebElement> find(WebDriver d, String by, String classifier, boolean desktop) {
        final VisionLocator loc;
        try {
            loc = VisionLocator.parse(by, classifier);
        } catch (IllegalArgumentException e) {
            throw new VisionError(e.getMessage(), e);
        }
        if (!(d instanceof TakesScreenshot)) throw new VisionError(loc.text + ": this driver cannot take screenshots", null);
        JavascriptExecutor js = !desktop && d instanceof JavascriptExecutor ? (JavascriptExecutor) d : null;
        double vw = 0, reported = 0;
        if (js != null) {
            Object r = js.executeScript(RegionElement.REMOVE_MARKER_JS + VIEWPORT_JS);
            if (r instanceof List && ((List<?>) r).size() == 2) {
                vw = num(((List<?>) r).get(0));
                reported = num(((List<?>) r).get(1));
            }
        }
        BufferedImage shot;
        byte[] png = ((TakesScreenshot) d).getScreenshotAs(OutputType.BYTES);
        // a wait polls about once a second; while the screen does not change, the last miss stands (OCR can take seconds)
        String seenKey = loc.text + "\u0000" + loc.dpr + "\u0000" + reported + "\u0000" + vw + "\u0000" + png.length + "\u0000" + java.util.Arrays.hashCode(png);
        Object[] seen = LAST_SEEN.get();
        if (seen != null && seen[0].equals(seenKey)) {
            LAST_MISS.set((String) seen[1]);
            return new ArrayList<WebElement>();
        }
        try {
            shot = ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException e) {
            throw new VisionError(loc.text + ": could not read the screenshot: " + e.getMessage(), e);
        }
        if (shot == null) throw new VisionError(loc.text + ": the screenshot is not an image", null);
        double dpr = VisionResolver.dpr(loc.dpr, shot.getWidth(), vw, reported);
        VisionResolver.Outcome o;
        try {
            o = VisionResolver.resolve(loc, shot, dpr, VisionLocators::template, ocr());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new VisionError(e.getMessage(), e);
        }
        List<WebElement> out = new ArrayList<WebElement>();
        if (o.regions.isEmpty()) {
            LAST_MISS.set(o.miss);
            LAST_SEEN.set(new Object[] { seenKey, o.miss });
            System.out.println("[gatf] " + o.miss);   // once per screen change, not once per poll
            return out;
        }
        LAST_MISS.remove();
        LAST_SEEN.remove();
        out.add(new RegionElement(d, o.regions.get(0), o.pixels.get(0), shot, desktop, loc.text));
        return out;
    }

    static BufferedImage template(String path) {
        Options op = OPTIONS.get();
        File f = op != null && op.files != null ? op.files.apply(path) : new File(path);
        if (f == null || !f.isFile()) throw new IllegalArgumentException("image@" + path + ": file not found (looked next to the script, then in the test resources)");
        try {
            BufferedImage img = ImageIO.read(f);
            if (img == null) throw new IllegalArgumentException("image@" + path + ": not an image ImageIO can read (png, jpg, gif, bmp)");
            return img;
        } catch (IOException e) {
            throw new IllegalArgumentException("image@" + path + ": cannot read " + f.getName() + ": " + e.getMessage());
        }
    }

    private static double num(Object o) {
        return o instanceof Number ? ((Number) o).doubleValue() : 0;
    }
}
