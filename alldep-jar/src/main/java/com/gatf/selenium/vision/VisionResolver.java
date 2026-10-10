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

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

import com.gatf.selenium.SemanticLocators;

/**
 * Δ193: resolves an {@code image@} / {@code ocr@} locator on one screenshot. Pure (no driver): the caller supplies the
 * screenshot, its device-pixel ratio, the template loader and the OCR engine.
 * <ul>
 * <li>No match: an empty list, and {@link Outcome#miss} says why (best score below the threshold, text read with too
 *     low a confidence, or not read at all) so a wait that times out can say so.</li>
 * <li>More than one match: {@link SemanticLocators.StrictViolation}, listing the candidates; waits never retry it.</li>
 * <li>One match: its region in click coordinates (screenshot px / dpr).</li>
 * </ul>
 */
public final class VisionResolver {

    private VisionResolver() {}

    /** The OCR engine's word reader: (image, tesseract language) → words with boxes in that image's pixels. */
    public interface Ocr {
        List<OcrMatcher.Word> words(BufferedImage img, String lang);

        /** A second, slower reading, asked for only when the first did not find the text (merged with it). */
        default List<OcrMatcher.Word> more(BufferedImage img, String lang) {
            return new ArrayList<OcrMatcher.Word>();
        }
    }

    public static final class Outcome {
        /** Click-coordinate regions (0 or 1 after the strict check). */
        public final List<Region> regions;
        /** The same regions in screenshot pixels (for crops: imgsave / readimgtext). */
        public final List<Region> pixels;
        public final String miss;
        public final double dpr;

        Outcome(List<Region> regions, List<Region> pixels, String miss, double dpr) {
            this.regions = regions;
            this.pixels = pixels;
            this.miss = miss;
            this.dpr = dpr;
        }
    }

    /**
     * Screenshot px per click px. The measured ratio (screenshot width / viewport width) wins when the browser reports
     * none or a different one (zoom, a scaled screenshot); a ratio within 3% of the reported dpr is taken as the dpr.
     * {@code override} (the locator's {@code [dpr=]}) beats both. 1 when nothing is known.
     */
    public static double dpr(double override, int shotWidth, double viewportWidth, double reported) {
        if (override > 0) return override;
        double measured = viewportWidth > 0 && shotWidth > 0 ? shotWidth / viewportWidth : 0;
        if (reported > 0 && (measured <= 0 || Math.abs(measured - reported) <= 0.03 * reported)) return reported;
        if (measured > 0) return measured;
        return 1;
    }

    public static Outcome resolve(VisionLocator loc, BufferedImage shot, double dpr, Function<String, BufferedImage> templates, Ocr ocr) {
        List<Region> found;
        String miss = null;
        boolean image = loc.kind == VisionLocator.Kind.IMAGE;
        if (image) {
            BufferedImage tpl = templates.apply(loc.target);
            Set<Double> scales = new LinkedHashSet<Double>(loc.scales != null ? loc.scales : VisionLocator.DEFAULT_SCALES);
            if (loc.scales == null && dpr != 1) {   // a template cut at another ratio than the screen's
                scales.add(round(dpr));
                scales.add(round(1 / dpr));
            }
            TemplateMatcher.Result r;
            try {
                r = TemplateMatcher.match(GrayImage.of(shot), GrayImage.of(tpl), loc.threshold, scales);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(loc.text + ": " + e.getMessage());
            }
            found = r.matches;
            if (found.isEmpty()) {
                miss = r.best == null
                        ? loc.text + ": the template (" + tpl.getWidth() + "x" + tpl.getHeight() + ") is larger than the screen at every scale tried"
                        : loc.text + ": best match " + String.format(Locale.ROOT, "%.2f", r.best.score) + " at " + r.best.toClick(dpr).describe(true).replaceFirst(" score [0-9.]+", "")
                          + ", below the threshold " + VisionLocator.fmt(loc.threshold);
            }
        } else {
            double up = dpr < 2 ? 2 : 1;   // tesseract reads 1x screen text poorly: read a 2x copy, map boxes back
            BufferedImage src = up == 1 ? shot : upscale(shot, up);
            List<OcrMatcher.Word> words = back(ocr.words(src, loc.lang), up);
            OcrMatcher.Result r = OcrMatcher.find(words, loc);
            if (r.matches.isEmpty()) {
                List<OcrMatcher.Word> more = back(ocr.more(src, loc.lang), up);
                if (!more.isEmpty()) {
                    words = OcrMatcher.merge(words, more);
                    r = OcrMatcher.find(words, loc);
                }
            }
            found = r.matches;
            if (found.isEmpty()) {
                if (r.best != null) {
                    miss = loc.text + ": read '" + r.best.text + "' with confidence " + String.format(Locale.ROOT, "%.0f", r.best.score)
                            + ", below [conf=" + VisionLocator.fmt(loc.minConfidence) + "]";
                } else {
                    StringBuilder seen = new StringBuilder();
                    for (List<OcrMatcher.Word> l : OcrMatcher.lines(words)) {
                        if (seen.length() > 120) { seen.append(" ..."); break; }
                        seen.append(seen.length() == 0 ? "" : " | ").append(OcrMatcher.join(l, 0, l.size() - 1));
                    }
                    miss = loc.text + ": text not on screen" + (seen.length() == 0 ? " (no text read)" : "; read: " + seen);
                }
            }
        }
        if (found.size() > 1) {
            List<String> c = new ArrayList<String>();
            for (Region g : found) c.add(g.toClick(dpr).describe(image));
            throw new SemanticLocators.StrictViolation(SemanticLocators.strictViolation(loc.text, c, found.size())
                    + "\n  (" + (image ? "crop the template tighter, or raise [threshold=]" : "use more of the text, or =exact / a /regex/") + ")");
        }
        List<Region> click = new ArrayList<Region>();
        for (Region g : found) click.add(g.toClick(dpr));
        return new Outcome(click, found, miss, dpr);
    }

    /** Word boxes read on a copy scaled by {@code up}, mapped back to the screenshot's pixels. */
    static List<OcrMatcher.Word> back(List<OcrMatcher.Word> ws, double up) {
        List<OcrMatcher.Word> out = new ArrayList<OcrMatcher.Word>();
        for (OcrMatcher.Word w : ws) {
            out.add(up == 1 ? w : new OcrMatcher.Word(w.text, (int) Math.floor(w.x / up), (int) Math.floor(w.y / up),
                    (int) Math.ceil(w.w / up), (int) Math.ceil(w.h / up), w.conf));
        }
        return out;
    }

    static double round(double d) {
        return Math.round(d * 1000) / 1000.0;
    }

    static BufferedImage upscale(BufferedImage img, double f) {
        int w = (int) Math.round(img.getWidth() * f), h = (int) Math.round(img.getHeight() * f);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.drawImage(img, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** {@code region} (screenshot px) cut out of {@code shot}, clamped to it. */
    public static BufferedImage crop(BufferedImage shot, Region region) {
        int x = Math.max(0, Math.min(region.x, shot.getWidth() - 1)), y = Math.max(0, Math.min(region.y, shot.getHeight() - 1));
        int w = Math.max(1, Math.min(region.w, shot.getWidth() - x)), h = Math.max(1, Math.min(region.h, shot.getHeight() - y));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        try {
            g.drawImage(shot.getSubimage(x, y, w, h), 0, 0, null);
        } finally {
            g.dispose();
        }
        return out;
    }
}
