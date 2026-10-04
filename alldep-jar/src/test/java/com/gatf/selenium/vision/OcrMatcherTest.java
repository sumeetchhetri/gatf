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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ193 R1: finding ocr@ text among OCR words (the engine is not involved). */
class OcrMatcherTest {

    static OcrMatcher.Word w(String t, int x, int y, int wd, int h, double conf) {
        return new OcrMatcher.Word(t, x, y, wd, h, conf);
    }

    /** "Order total" on one line, two buttons "Pay now" / "Cancel" on the next, and a footer "pay later". */
    static final List<OcrMatcher.Word> PAGE = Arrays.asList(
            w("Order", 20, 20, 50, 14, 95), w("total", 76, 21, 40, 13, 93),
            w("Pay", 40, 80, 30, 16, 91), w("now", 74, 81, 34, 15, 88),
            w("Cancel", 260, 80, 60, 16, 92),
            w("pay", 20, 300, 26, 14, 40), w("later", 50, 300, 38, 14, 42));

    @Test
    void containsMatchesTheShortestRunOnOneLine() {
        OcrMatcher.Result r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "'Pay now'"));
        assertEquals(1, r.matches.size(), String.valueOf(r.matches));
        Region m = r.matches.get(0);
        assertEquals("Pay now", m.text);
        assertEquals(40, m.x);
        assertEquals(80, m.y);
        assertEquals(68, m.w);   // 40 .. 108
        assertEquals(16, m.h);
        assertEquals(88, m.score);   // the lowest word confidence
        // a word part is enough, and the region is that one word
        r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "ance"));
        assertEquals("Cancel", r.matches.get(0).text);
    }

    @Test
    void aWideGapSplitsALine() {
        // "now" and "Cancel" are on one text line but 152px apart: two buttons, never one phrase
        OcrMatcher.Result r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "now Cancel"));
        assertTrue(r.matches.isEmpty());
        assertNull(r.best);
    }

    @Test
    void exactAndRegex() {
        assertEquals(0, OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "=pay now")).matches.size());   // exact is case-sensitive
        assertEquals(1, OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "=Pay now")).matches.size());
        assertEquals(1, OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "=Pay")).matches.size());          // "Pay" alone is a run
        OcrMatcher.Result r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "/^order\\s+tot/i"));
        assertEquals(1, r.matches.size());
        assertEquals("Order total", r.matches.get(0).text);
    }

    @Test
    void lowConfidenceIsAMissWithTheBestRun() {
        OcrMatcher.Result r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "pay later"));
        assertTrue(r.matches.isEmpty());
        assertEquals("pay later", r.best.text);
        assertEquals(40, r.best.score);
        assertEquals(1, OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "pay later[conf=35]")).matches.size());
    }

    @Test
    void sameTextTwiceIsTwoMatches() {
        // "pay" (contains, case-insensitive) is in both "Pay now" and "pay later": two candidates, strictness decides
        OcrMatcher.Result r = OcrMatcher.find(PAGE, VisionLocator.parse("ocr", "pay[conf=0]"));
        assertEquals(2, r.matches.size());
        assertEquals("Pay", r.matches.get(0).text);
    }

    @Test
    void linesGroupByVerticalOverlapAndSortLeftToRight() {
        List<List<OcrMatcher.Word>> lines = OcrMatcher.lines(Arrays.asList(
                w("b", 26, 12, 10, 10, 90), w("a", 10, 10, 10, 12, 90), w("c", 10, 40, 10, 10, 90), w(" ", 0, 0, 5, 5, 90)));
        assertEquals(2, lines.size());
        assertEquals("a b", OcrMatcher.join(lines.get(0), 0, 1));
        assertEquals("c", lines.get(1).get(0).text);
    }

    @Test
    void twoPassesMergeByOverlapKeepingTheMoreConfidentWord() {
        List<OcrMatcher.Word> auto = Arrays.asList(w("Your", 10, 10, 40, 14, 96), w("Pay", 40, 80, 30, 16, 50));
        List<OcrMatcher.Word> block = Arrays.asList(w("Pay", 41, 80, 30, 16, 95), w("now", 74, 81, 34, 15, 90), w(" ", 0, 0, 3, 3, 99),
                w("Yonr", 11, 10, 40, 14, 60));
        List<OcrMatcher.Word> m = OcrMatcher.merge(auto, block);
        assertEquals(3, m.size(), String.valueOf(m));
        assertEquals("Your", m.get(0).text);    // kept: more confident than the block pass' misread
        assertEquals(95, m.get(1).conf);         // replaced: the block pass read "Pay" better
        assertEquals("now", m.get(2).text);      // added: only the block pass saw it
    }

    @Test
    void normalisation() {
        assertEquals("Pay now", OcrMatcher.norm(" Pay \n now "));
        assertEquals("fi", OcrMatcher.norm("ﬁ"));   // NFKC: the ligature reads as two letters
    }
}
