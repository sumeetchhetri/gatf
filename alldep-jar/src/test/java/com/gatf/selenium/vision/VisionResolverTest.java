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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.gatf.selenium.SemanticLocators;

/** Δ193 R1: resolving on one screenshot: device-pixel-ratio mapping, strictness, and the miss messages. */
class VisionResolverTest {

    @Test
    void devicePixelRatio() {
        assertEquals(2.0, VisionResolver.dpr(0, 2560, 1280, 2));      // measured agrees with the browser
        assertEquals(2.0, VisionResolver.dpr(0, 2540, 1280, 2));      // a scrollbar's worth off: still the reported dpr
        assertEquals(1.5, VisionResolver.dpr(0, 1920, 1280, 2));      // zoomed / scaled shot: measured wins
        assertEquals(1.25, VisionResolver.dpr(0, 0, 0, 1.25));        // nothing measured
        assertEquals(1.0, VisionResolver.dpr(0, 1920, 0, 0));         // desktop: nothing known
        assertEquals(2.0, VisionResolver.dpr(2, 1920, 1920, 1));      // [dpr=2] beats both
    }

    @Test
    void imageMatchMapsToClickCoordinatesAtDprTwo() {
        BufferedImage screen = VisionFixtures.screen(1600, 1000, 11);
        VisionFixtures.button(screen, 801, 401, 2);   // CSS (400.5, 200.5) at dpr 2
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("image", "pay.png"), screen, 2,
                p -> VisionFixtures.template(0), null);
        assertEquals(1, o.regions.size(), o.miss);
        Region c = o.regions.get(0);
        assertEquals(400, c.x, 1);
        assertEquals(200, c.y, 1);
        assertEquals(96, c.w, 1);
        assertEquals(36, c.h, 1);
        assertEquals(400 + 48, c.cx(), 1);
        assertEquals(200 + 18, c.cy(), 1);
        assertEquals(801, o.pixels.get(0).x, 2);   // the crop stays in screenshot pixels
        assertNull(o.miss);
    }

    @Test
    void dprScaleIsTriedEvenWithAnUnusualRatio() {
        // dpr 1.75 is not in the default scale list: the resolver adds it
        BufferedImage screen = VisionFixtures.screen(1400, 900, 12);
        VisionFixtures.button(screen, 350, 175, 1.75);
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("image", "pay.png"), screen, 1.75,
                p -> VisionFixtures.template(0), null);
        assertEquals(1, o.regions.size(), o.miss);
        assertEquals(200 + 48, o.regions.get(0).cx(), 1);
        assertEquals(100 + 18, o.regions.get(0).cy(), 1);
    }

    @Test
    void belowThresholdSaysTheBestScore() {
        BufferedImage screen = VisionFixtures.screen(800, 500, 13);
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("image", "pay.png"), screen, 1,
                p -> VisionFixtures.template(0), null);
        assertTrue(o.regions.isEmpty());
        assertTrue(o.miss.startsWith("image@pay.png: best match 0."), o.miss);
        assertTrue(o.miss.endsWith(", below the threshold 0.9"), o.miss);
    }

    @Test
    void twoMatchesAreAStrictViolation() {
        BufferedImage screen = VisionFixtures.screen(900, 500, 14);
        VisionFixtures.button(screen, 100, 100, 1);
        VisionFixtures.button(screen, 600, 350, 1);
        SemanticLocators.StrictViolation e = assertThrows(SemanticLocators.StrictViolation.class, () -> VisionResolver.resolve(
                VisionLocator.parse("image", "pay.png"), screen, 1, p -> VisionFixtures.template(0), null));
        assertTrue(e.getMessage().startsWith("Strict locator image@pay.png matched 2 elements"), e.getMessage());
        assertTrue(e.getMessage().contains("(100,100 96x36) score"), e.getMessage());
        assertTrue(e.getMessage().contains("crop the template tighter"), e.getMessage());
    }

    @Test
    void flatTemplateNamesTheLocator() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> VisionResolver.resolve(
                VisionLocator.parse("image", "blank.png"), VisionFixtures.screen(200, 100, 15), 1,
                p -> VisionFixtures.flat(10, 10, java.awt.Color.RED), null));
        assertTrue(e.getMessage().startsWith("image@blank.png: the template image is a single flat colour"), e.getMessage());
    }

    @Test
    void ocrReadsATwoXCopyAtDprOneAndMapsBoxesBack() {
        List<Object[]> calls = new ArrayList<Object[]>();
        VisionResolver.Ocr ocr = (img, lang) -> {
            calls.add(new Object[] { img.getWidth(), lang });
            // boxes in the 2x copy's pixels
            return Arrays.asList(OcrMatcherTest.w("Pay", 200, 100, 60, 30, 90), OcrMatcherTest.w("now", 270, 100, 60, 30, 90));
        };
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("ocr", "Pay now[lang=deu]"), VisionFixtures.screen(400, 300, 16), 1, null, ocr);
        assertEquals(800, calls.get(0)[0]);
        assertEquals("deu", calls.get(0)[1]);
        Region c = o.regions.get(0);
        assertEquals(100, c.x);
        assertEquals(50, c.y);
        assertEquals(65, c.w);
        assertEquals("Pay now", c.text);
    }

    @Test
    void ocrAtDprTwoReadsTheShotAsIsAndHalvesTheRegion() {
        VisionResolver.Ocr ocr = (img, lang) -> Arrays.asList(OcrMatcherTest.w("Pay", 200, 100, 60, 30, 90));
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("ocr", "pay"), VisionFixtures.screen(400, 300, 17), 2, null, ocr);
        assertEquals(100, o.regions.get(0).x);
        assertEquals(50, o.regions.get(0).y);
        assertEquals(200, o.pixels.get(0).x);
    }

    @Test
    void theSecondReadingRunsOnlyWhenTheFirstMisses() {
        List<String> calls = new ArrayList<String>();
        VisionResolver.Ocr ocr = new VisionResolver.Ocr() {
            public List<OcrMatcher.Word> words(BufferedImage img, String lang) {
                calls.add("words");
                return Arrays.asList(OcrMatcherTest.w("Cancel", 400, 100, 120, 30, 90));
            }
            public List<OcrMatcher.Word> more(BufferedImage img, String lang) {
                calls.add("more");
                return Arrays.asList(OcrMatcherTest.w("Pay", 100, 100, 60, 30, 90), OcrMatcherTest.w("now", 170, 100, 60, 30, 90));
            }
        };
        BufferedImage shot = VisionFixtures.screen(400, 300, 20);
        assertEquals("Cancel", VisionResolver.resolve(VisionLocator.parse("ocr", "cancel"), shot, 2, null, ocr).regions.get(0).text);
        assertEquals(Arrays.asList("words"), calls);
        calls.clear();
        assertEquals("Pay now", VisionResolver.resolve(VisionLocator.parse("ocr", "pay now"), shot, 2, null, ocr).regions.get(0).text);
        assertEquals(Arrays.asList("words", "more"), calls);
    }

    @Test
    void ocrMissesSayWhatWasRead() {
        VisionResolver.Ocr ocr = (img, lang) -> new ArrayList<OcrMatcher.Word>(OcrMatcherTest.PAGE);
        VisionResolver.Outcome o = VisionResolver.resolve(VisionLocator.parse("ocr", "Checkout"), VisionFixtures.screen(400, 400, 18), 2, null, ocr);
        assertTrue(o.regions.isEmpty());
        assertTrue(o.miss.startsWith("ocr@Checkout: text not on screen; read: Order total | Pay now | Cancel"), o.miss);
        o = VisionResolver.resolve(VisionLocator.parse("ocr", "pay later"), VisionFixtures.screen(400, 400, 18), 2, null, ocr);
        assertEquals("ocr@pay later: read 'pay later' with confidence 40, below [conf=60]", o.miss);
        o = VisionResolver.resolve(VisionLocator.parse("ocr", "x"), VisionFixtures.screen(40, 40, 18), 2, null, (img, l) -> new ArrayList<OcrMatcher.Word>());
        assertEquals("ocr@x: text not on screen (no text read)", o.miss);
    }

    @Test
    void cropIsClamped() {
        BufferedImage shot = VisionFixtures.screen(100, 50, 19);
        BufferedImage c = VisionResolver.crop(shot, new Region(90, 40, 30, 30, 1, 1, ""));
        assertEquals(10, c.getWidth());
        assertEquals(10, c.getHeight());
        assertEquals(shot.getRGB(95, 45), c.getRGB(5, 5));
    }
}
