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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Δ193: multi-scale template matching by zero-mean normalised cross-correlation (ZNCC, -1..1; 1 is a pixel-exact copy up
 * to brightness and contrast). Each scale is searched coarse to fine: a full scan of a shrunk copy finds candidates, which
 * are re-scored exactly at full resolution around their position. Overlapping hits (across scales too) collapse to the
 * best one, so one button is one match and two equal buttons are two. Pure: works on {@link GrayImage}s.
 */
public final class TemplateMatcher {

    private TemplateMatcher() {}

    /** Matches at or above the threshold (best first, overlaps removed), and the best score seen anywhere. */
    public static final class Result {
        public final List<Region> matches;
        /** The best region found, matched or not (null when no scale fitted the screen). */
        public final Region best;

        Result(List<Region> matches, Region best) {
            this.matches = matches;
            this.best = best;
        }
    }

    /** Smallest template side (px) searched at the coarse level. */
    static final int COARSE_MIN_SIDE = 12;
    static final int MAX_COARSE_FACTOR = 8;
    /** Widest coarse screen when the template allows it, and the smallest template side it may shrink to for that. */
    static final int COARSE_MAX_WIDTH = 1280, COARSE_FLOOR_SIDE = 8;
    /** Coarse candidates kept per scale; the best {@link #ALWAYS_REFINED} are refined whatever their coarse score. */
    static final int MAX_CANDIDATES = 48, ALWAYS_REFINED = 8;

    /**
     * Finds {@code tpl} in {@code hay} at each of {@code scales} (template scale factors). Throws
     * IllegalArgumentException when the template is flat (one colour): it would correlate with nothing.
     */
    public static Result match(GrayImage hay, GrayImage tpl, double threshold, Collection<Double> scales) {
        if (variance(tpl) < 1e-3) throw new IllegalArgumentException("the template image is a single flat colour, so it cannot be matched: crop it to include the target's edges");
        List<Region> all = new ArrayList<Region>();
        Region best = null;
        Set<Double> tried = new LinkedHashSet<Double>(scales);
        Map<Integer, GrayImage> shrunk = new HashMap<Integer, GrayImage>();   // the screen at each coarse factor, made once
        for (double s : tried) {
            GrayImage t = s == 1 ? tpl : tpl.scaled(s);
            if (t.w > hay.w || t.h > hay.h || t.w < 3 || t.h < 3 || variance(t) < 1e-3) continue;
            List<Region> found = matchAtScale(hay, t, threshold, s, shrunk);
            for (Region r : found) {
                if (best == null || r.score > best.score) best = r;
                if (r.score >= threshold) all.add(r);
            }
        }
        return new Result(suppress(all), best);
    }

    /** Candidates for one template scale, each refined at full resolution (scores may be below the threshold). */
    static List<Region> matchAtScale(GrayImage hay, GrayImage t, double threshold, double scale, Map<Integer, GrayImage> shrunk) {
        // shrink so the template keeps COARSE_MIN_SIDE px, and (HiDPI / 4K screens) so the screen is at most
        // COARSE_MAX_WIDTH px wide while the template keeps COARSE_FLOOR_SIDE px: the full scan stays cheap
        int f = Math.max(1, Math.min(MAX_COARSE_FACTOR, Math.min(t.w, t.h) / COARSE_MIN_SIDE));
        int fs = Math.min((int) Math.ceil(hay.w / (double) COARSE_MAX_WIDTH), Math.min(t.w, t.h) / COARSE_FLOOR_SIDE);
        f = Math.max(f, Math.min(MAX_COARSE_FACTOR, fs));
        List<int[]> starts = new ArrayList<int[]>();
        if (f == 1) {
            float[] map = zncc(hay, t);
            int mw = hay.w - t.w + 1;
            for (int[] p : peaks(map, mw, hay.h - t.h + 1, Math.min(threshold, 0.5))) starts.add(new int[] { p[0], p[1], 0 });
        } else {
            final int ff = f;
            GrayImage hc = shrunk.computeIfAbsent(f, k -> hay.resize(Math.max(1, hay.w / ff), Math.max(1, hay.h / ff)));
            GrayImage tc = t.resize(Math.max(1, Math.round(t.w / (float) f)), Math.max(1, Math.round(t.h / (float) f)));
            if (tc.w <= hc.w && tc.h <= hc.h && variance(tc) >= 1e-3) {
                float[] map = zncc(hc, tc);
                int mw = hc.w - tc.w + 1;
                // the shrunk copy blurs edges, so its scores run low: keep generous candidates and let refinement decide
                for (int[] p : peaks(map, mw, hc.h - tc.h + 1, Math.max(0.2, threshold - 0.35))) starts.add(new int[] { p[0] * f, p[1] * f, f });
            }
        }
        List<Region> out = new ArrayList<Region>();
        for (int[] st : starts) {
            int r = Math.max(1, st[2]);
            double bs = -2;
            int bx = 0, by = 0;
            for (int y = Math.max(0, st[1] - r); y <= Math.min(hay.h - t.h, st[1] + r); y++) {
                for (int x = Math.max(0, st[0] - r); x <= Math.min(hay.w - t.w, st[0] + r); x++) {
                    double sc = score(hay, t, x, y);
                    if (sc > bs) { bs = sc; bx = x; by = y; }
                }
            }
            if (bs > -2) out.add(new Region(bx, by, t.w, t.h, bs, scale, ""));
        }
        return out;
    }

    /**
     * Local maxima (3x3), best first: the best {@link #ALWAYS_REFINED} whatever their score (thin edges blur away in a
     * shrunk copy, so the true spot can score low there), then the rest at or above {@code min}, at most
     * {@link #MAX_CANDIDATES} in all.
     */
    static List<int[]> peaks(float[] map, int mw, int mh, double min) {
        List<int[]> all = new ArrayList<int[]>();
        for (int y = 0; y < mh; y++) {
            for (int x = 0; x < mw; x++) {
                float v = map[y * mw + x];
                boolean peak = true;
                for (int dy = -1; dy <= 1 && peak; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx, ny = y + dy;
                        if ((dx == 0 && dy == 0) || nx < 0 || ny < 0 || nx >= mw || ny >= mh) continue;
                        float n = map[ny * mw + nx];
                        // ties: the first in scan order wins, so a plateau yields one peak
                        if (n > v || (n == v && (ny < y || (ny == y && nx < x)))) { peak = false; break; }
                    }
                }
                if (peak) all.add(new int[] { x, y, Float.floatToIntBits(v) });
            }
        }
        all.sort(Comparator.comparingDouble((int[] p) -> -Float.intBitsToFloat(p[2])));
        List<int[]> out = new ArrayList<int[]>();
        for (int[] p : all) {
            if (out.size() >= MAX_CANDIDATES) break;
            if (out.size() < ALWAYS_REFINED || Float.intBitsToFloat(p[2]) >= min) out.add(p);
            else break;
        }
        return out;
    }

    /** The ZNCC map of {@code t} over every position of {@code hay} ((hay.w-t.w+1) x (hay.h-t.h+1)). */
    static float[] zncc(GrayImage hay, GrayImage t) {
        int mw = hay.w - t.w + 1, mh = hay.h - t.h + 1, n = t.w * t.h;
        double[] tz = centred(t);
        double tss = 0;
        for (double v : tz) tss += v * v;
        // integral images of the haystack and its square give every window's mean and variance in O(1)
        double[] s1 = new double[(hay.w + 1) * (hay.h + 1)], s2 = new double[(hay.w + 1) * (hay.h + 1)];
        int iw = hay.w + 1;
        for (int y = 0; y < hay.h; y++) {
            double r1 = 0, r2 = 0;
            for (int x = 0; x < hay.w; x++) {
                double v = hay.px[y * hay.w + x];
                r1 += v;
                r2 += v * v;
                s1[(y + 1) * iw + x + 1] = s1[y * iw + x + 1] + r1;
                s2[(y + 1) * iw + x + 1] = s2[y * iw + x + 1] + r2;
            }
        }
        float[] map = new float[mw * mh];
        for (int y = 0; y < mh; y++) {
            for (int x = 0; x < mw; x++) {
                double a = box(s1, iw, x, y, t.w, t.h), b = box(s2, iw, x, y, t.w, t.h);
                double var = b - a * a / n;
                if (var <= 1e-6 * n) { map[y * mw + x] = 0; continue; }
                double num = 0;
                int k = 0;
                for (int j = 0; j < t.h; j++) {
                    int row = (y + j) * hay.w + x;
                    for (int i = 0; i < t.w; i++) num += tz[k++] * hay.px[row + i];
                }
                map[y * mw + x] = (float) (num / Math.sqrt(tss * var));
            }
        }
        return map;
    }

    /** The exact ZNCC of {@code t} with its top-left at (x, y) of {@code hay}. */
    static double score(GrayImage hay, GrayImage t, int x, int y) {
        int n = t.w * t.h;
        double hs = 0, hss = 0, ts = 0, tss = 0, cross = 0;
        for (int j = 0; j < t.h; j++) {
            int row = (y + j) * hay.w + x, trow = j * t.w;
            for (int i = 0; i < t.w; i++) {
                double hv = hay.px[row + i], tv = t.px[trow + i];
                hs += hv; hss += hv * hv; ts += tv; tss += tv * tv; cross += hv * tv;
            }
        }
        double vh = hss - hs * hs / n, vt = tss - ts * ts / n;
        if (vh <= 1e-6 * n || vt <= 1e-6 * n) return 0;
        return (cross - hs * ts / n) / Math.sqrt(vh * vt);
    }

    private static double box(double[] s, int iw, int x, int y, int w, int h) {
        return s[(y + h) * iw + x + w] - s[y * iw + x + w] - s[(y + h) * iw + x] + s[y * iw + x];
    }

    private static double[] centred(GrayImage t) {
        double m = 0;
        for (float v : t.px) m += v;
        m /= t.px.length;
        double[] z = new double[t.px.length];
        for (int i = 0; i < z.length; i++) z[i] = t.px[i] - m;
        return z;
    }

    static double variance(GrayImage g) {
        double m = 0, s = 0;
        for (float v : g.px) m += v;
        m /= g.px.length;
        for (float v : g.px) s += (v - m) * (v - m);
        return s / g.px.length;
    }

    /** Non-maximum suppression: best first; drop a hit that overlaps a kept one (IoU over 0.3, or either centre inside the other). */
    static List<Region> suppress(List<Region> all) {
        List<Region> sorted = new ArrayList<Region>(all);
        sorted.sort(Comparator.comparingDouble((Region r) -> -r.score));
        List<Region> kept = new ArrayList<Region>();
        for (Region r : sorted) {
            boolean dup = false;
            for (Region k : kept) {
                if (r.iou(k) > 0.3 || k.containsPoint(r.cx(), r.cy()) || r.containsPoint(k.cx(), k.cy())) { dup = true; break; }
            }
            if (!dup) kept.add(r);
        }
        return kept;
    }
}
