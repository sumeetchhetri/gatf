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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Δ193: finds an {@code ocr@} text among the words an OCR engine read. Words are grouped into lines; a match is the
 * shortest run of consecutive words on one line whose text matches (see {@link VisionLocator.Mode}), and its region is
 * the union of their boxes. Pure: the engine's words come in as {@link Word}s.
 */
public final class OcrMatcher {

    private OcrMatcher() {}

    /** A word as read, with its box (screenshot px) and confidence (0..100). */
    public static final class Word {
        public final String text;
        public final int x, y, w, h;
        public final double conf;

        public Word(String text, int x, int y, int w, int h, double conf) {
            this.text = text == null ? "" : text;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.conf = conf;
        }

        @Override
        public String toString() {
            return "'" + text + "'@" + x + "," + y;
        }
    }

    /** Matches whose lowest word confidence reaches the floor (best first), and the best run that matched the text at all. */
    public static final class Result {
        public final List<Region> matches;
        /** The text match with the highest confidence, accepted or not; null when the text was not read anywhere. */
        public final Region best;

        Result(List<Region> matches, Region best) {
            this.matches = matches;
            this.best = best;
        }
    }

    /** Longest run of words tried for one match. */
    static final int MAX_RUN = 12;

    public static Result find(List<Word> words, VisionLocator loc) {
        List<Region> hits = new ArrayList<Region>();
        for (List<Word> line : lines(words)) {
            List<int[]> runs = new ArrayList<int[]>();
            for (int i = 0; i < line.size(); i++) {
                for (int j = i; j < line.size() && j < i + MAX_RUN; j++) {
                    if (matches(join(line, i, j), loc)) { runs.add(new int[] { i, j }); break; }
                }
            }
            // keep the shortest runs: drop a run that contains another matching run
            for (int[] r : runs) {
                boolean inner = true;
                for (int[] o : runs) if (o != r && o[0] >= r[0] && o[1] <= r[1] && (o[0] != r[0] || o[1] != r[1])) { inner = false; break; }
                if (inner) hits.add(region(line, r[0], r[1]));
            }
        }
        hits.sort(Comparator.comparingDouble((Region r) -> -r.score));
        Region best = hits.isEmpty() ? null : hits.get(0);
        List<Region> ok = new ArrayList<Region>();
        for (Region r : hits) if (r.score >= loc.minConfidence) ok.add(r);
        return new Result(ok, best);
    }

    static boolean matches(String text, VisionLocator loc) {
        switch (loc.mode) {
            case REGEX: return loc.regex.matcher(text).find();
            case EXACT: return norm(text).equals(loc.target);
            default: return norm(text).toLowerCase(Locale.ROOT).contains(loc.target.toLowerCase(Locale.ROOT));
        }
    }

    /** NFKC, whitespace (and no-break spaces) collapsed to one space, trimmed. */
    public static String norm(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFKC).replaceAll("[\\s\\u00a0]+", " ").trim();
    }

    static String join(List<Word> line, int i, int j) {
        StringBuilder b = new StringBuilder();
        for (int k = i; k <= j; k++) b.append(k > i ? " " : "").append(line.get(k).text);
        return norm(b.toString());
    }

    static Region region(List<Word> line, int i, int j) {
        int x1 = Integer.MAX_VALUE, y1 = Integer.MAX_VALUE, x2 = Integer.MIN_VALUE, y2 = Integer.MIN_VALUE;
        double conf = Double.MAX_VALUE;
        for (int k = i; k <= j; k++) {
            Word w = line.get(k);
            x1 = Math.min(x1, w.x); y1 = Math.min(y1, w.y);
            x2 = Math.max(x2, w.x + w.w); y2 = Math.max(y2, w.y + w.h);
            conf = Math.min(conf, w.conf);
        }
        return new Region(x1, y1, Math.max(1, x2 - x1), Math.max(1, y2 - y1), conf, 1, join(line, i, j));
    }

    /**
     * Two OCR passes' words as one list: a word of {@code b} that overlaps a word of {@code a} (by more than half of the
     * smaller box) replaces it when its confidence is higher and is dropped otherwise; the rest of {@code b} is added.
     */
    public static List<Word> merge(List<Word> a, List<Word> b) {
        List<Word> out = new ArrayList<Word>(a);
        for (Word w : b) {
            if (norm(w.text).isEmpty()) continue;
            int at = -1;
            for (int i = 0; i < out.size(); i++) {
                Word o = out.get(i);
                long ix = Math.max(0, Math.min(o.x + o.w, w.x + w.w) - Math.max(o.x, w.x));
                long iy = Math.max(0, Math.min(o.y + o.h, w.y + w.h) - Math.max(o.y, w.y));
                long small = Math.min((long) o.w * o.h, (long) w.w * w.h);
                if (small > 0 && ix * iy * 2 > small) { at = i; break; }
            }
            if (at < 0) out.add(w);
            else if (w.conf > out.get(at).conf) out.set(at, w);
        }
        return out;
    }

    /**
     * Words grouped into lines, each left to right: a word joins the line whose vertical span it overlaps by at least
     * half the smaller height. Blank words are dropped.
     */
    static List<List<Word>> lines(List<Word> words) {
        List<Word> ws = new ArrayList<Word>();
        for (Word w : words) if (!norm(w.text).isEmpty() && w.w > 0 && w.h > 0) ws.add(w);
        ws.sort(Comparator.comparingInt((Word w) -> w.y + w.h / 2).thenComparingInt(w -> w.x));
        List<List<Word>> lines = new ArrayList<List<Word>>();
        List<int[]> spans = new ArrayList<int[]>();
        for (Word w : ws) {
            int at = -1;
            for (int i = 0; i < lines.size(); i++) {
                int[] s = spans.get(i);
                int ov = Math.min(s[1], w.y + w.h) - Math.max(s[0], w.y);
                int lh = s[1] - s[0];
                if (ov * 2 >= Math.min(lh, w.h)) { at = i; break; }
            }
            if (at < 0) {
                lines.add(new ArrayList<Word>());
                spans.add(new int[] { w.y, w.y + w.h });
                at = lines.size() - 1;
            }
            lines.get(at).add(w);
        }
        // a line with a wide horizontal gap is two lines of text side by side (two buttons): split there
        List<List<Word>> out = new ArrayList<List<Word>>();
        for (List<Word> l : lines) {
            l.sort(Comparator.comparingInt((Word w) -> w.x));
            List<Word> cur = new ArrayList<Word>();
            for (Word w : l) {
                if (!cur.isEmpty()) {
                    Word p = cur.get(cur.size() - 1);
                    int gap = w.x - (p.x + p.w);
                    if (gap > 2 * Math.max(p.h, w.h)) { out.add(cur); cur = new ArrayList<Word>(); }
                }
                cur.add(w);
            }
            if (!cur.isEmpty()) out.add(cur);
        }
        return out;
    }
}
