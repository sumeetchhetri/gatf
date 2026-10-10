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

/**
 * Δ193: a luma image as floats (0..255), with an area-average / linear resize. Pure: only {@link BufferedImage} as input.
 * Transparent pixels are composited on white, so a PNG cut-out matches the page it was cut from.
 */
public final class GrayImage {

    public final int w, h;
    final float[] px;

    GrayImage(int w, int h, float[] px) {
        if (w <= 0 || h <= 0 || px.length != w * h) throw new IllegalArgumentException("bad image size " + w + "x" + h);
        this.w = w;
        this.h = h;
        this.px = px;
    }

    public static GrayImage of(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        int[] argb = img.getRGB(0, 0, w, h, null, 0, w);
        float[] p = new float[w * h];
        for (int i = 0; i < p.length; i++) {
            int c = argb[i];
            float a = ((c >>> 24) & 0xff) / 255f;
            float y = 0.299f * ((c >> 16) & 0xff) + 0.587f * ((c >> 8) & 0xff) + 0.114f * (c & 0xff);
            p[i] = y * a + 255f * (1 - a);
        }
        return new GrayImage(w, h, p);
    }

    public float at(int x, int y) {
        return px[y * w + x];
    }

    /** This image resized by {@code s} (both axes), at least 1x1. */
    public GrayImage scaled(double s) {
        int nw = Math.max(1, (int) Math.round(w * s)), nh = Math.max(1, (int) Math.round(h * s));
        return resize(nw, nh);
    }

    /** Separable resize: area average when shrinking, linear interpolation when growing. */
    public GrayImage resize(int nw, int nh) {
        if (nw == w && nh == h) return this;
        float[] rows = new float[nw * h];
        float[] src = new float[w], dst = new float[nw];
        for (int y = 0; y < h; y++) {
            System.arraycopy(px, y * w, src, 0, w);
            resample(src, w, dst, nw);
            System.arraycopy(dst, 0, rows, y * nw, nw);
        }
        float[] out = new float[nw * nh];
        float[] col = new float[h], ncol = new float[nh];
        for (int x = 0; x < nw; x++) {
            for (int y = 0; y < h; y++) col[y] = rows[y * nw + x];
            resample(col, h, ncol, nh);
            for (int y = 0; y < nh; y++) out[y * nw + x] = ncol[y];
        }
        return new GrayImage(nw, nh, out);
    }

    static void resample(float[] src, int n, float[] dst, int m) {
        if (m == n) {
            System.arraycopy(src, 0, dst, 0, n);
            return;
        }
        double r = (double) n / m;
        if (m < n) {   // shrink: each output cell averages the input span it covers (fractional ends weighted)
            for (int i = 0; i < m; i++) {
                double a = i * r, b = a + r, sum = 0;
                int ia = (int) Math.floor(a), ib = (int) Math.ceil(b);
                for (int k = ia; k < ib && k < n; k++) {
                    double lo = Math.max(a, k), hi = Math.min(b, k + 1);
                    if (hi > lo) sum += src[k] * (hi - lo);
                }
                dst[i] = (float) (sum / r);
            }
        } else {       // grow: sample at cell centres
            for (int i = 0; i < m; i++) {
                double c = (i + 0.5) * r - 0.5;
                if (c <= 0) { dst[i] = src[0]; continue; }
                if (c >= n - 1) { dst[i] = src[n - 1]; continue; }
                int k = (int) c;
                double f = c - k;
                dst[i] = (float) (src[k] * (1 - f) + src[k + 1] * f);
            }
        }
    }
}
