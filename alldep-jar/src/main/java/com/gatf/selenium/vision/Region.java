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

import java.util.Locale;

/**
 * Δ193: a matched screen region. In screenshot pixels as found, and in click coordinates (CSS pixels of the viewport
 * on the web) after {@link #toClick(double)}. {@code score} is the template correlation (0..1) or the lowest OCR word
 * confidence (0..100); {@code text} is the words read (OCR) or empty.
 */
public final class Region {

    public final int x, y, w, h;
    public final double score;
    /** Template scale that matched (image@), or 1. */
    public final double scale;
    public final String text;

    public Region(int x, int y, int w, int h, double score, double scale, String text) {
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        this.score = score;
        this.scale = scale;
        this.text = text == null ? "" : text;
    }

    public int cx() {
        return x + w / 2;
    }

    public int cy() {
        return y + h / 2;
    }

    /**
     * Screenshot pixels → click coordinates: divides by the device-pixel ratio {@code dpr} (screenshot px per CSS px).
     * The centre is mapped from the exact centre, so a region of odd size never drifts by a pixel at dpr 2.
     */
    public Region toClick(double dpr) {
        if (!(dpr > 0)) throw new IllegalArgumentException("device-pixel ratio must be positive: " + dpr);
        if (dpr == 1) return this;
        int nx = (int) Math.floor(x / dpr), ny = (int) Math.floor(y / dpr);
        int nx2 = (int) Math.ceil((x + w) / dpr), ny2 = (int) Math.ceil((y + h) / dpr);
        return new Region(nx, ny, Math.max(1, nx2 - nx), Math.max(1, ny2 - ny), score, scale, text);
    }

    /** Intersection over union. */
    double iou(Region o) {
        int ix = Math.max(0, Math.min(x + w, o.x + o.w) - Math.max(x, o.x));
        int iy = Math.max(0, Math.min(y + h, o.y + o.h) - Math.max(y, o.y));
        double inter = (double) ix * iy;
        double union = (double) w * h + (double) o.w * o.h - inter;
        return union <= 0 ? 0 : inter / union;
    }

    boolean containsPoint(int px, int py) {
        return px >= x && px < x + w && py >= y && py < y + h;
    }

    /** {@code (x,y wxh) score 0.97} for messages. */
    public String describe(boolean image) {
        String s = "(" + x + "," + y + " " + w + "x" + h + ")";
        if (image) return s + " score " + String.format(Locale.ROOT, "%.2f", score) + (scale != 1 ? " at scale " + VisionLocator.fmt(scale) : "");
        return s + " '" + text + "' confidence " + String.format(Locale.ROOT, "%.0f", score);
    }

    @Override
    public String toString() {
        return describe(text.isEmpty());
    }
}
