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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** Δ193: image@ / ocr@ locator syntax. */
class VisionLocatorTest {

    @Test
    void imageDefaultsAndOptions() {
        VisionLocator l = VisionLocator.parse("image", "'pay.png'");
        assertEquals(VisionLocator.Kind.IMAGE, l.kind);
        assertEquals("pay.png", l.target);
        assertEquals(VisionLocator.DEFAULT_THRESHOLD, l.threshold);
        assertNull(l.scales);
        assertEquals(0, l.dpr);

        l = VisionLocator.parse("IMAGE", "img/pay.png[threshold=0.8][scales=1,2,2][dpr=2]");
        assertEquals("img/pay.png", l.target);
        assertEquals(0.8, l.threshold);
        assertEquals(Arrays.asList(1.0, 2.0), l.scales);
        assertEquals(2, l.dpr);
        // options after the closing quote, as the reference shows them
        l = VisionLocator.parse("image", "'my pay.png'[threshold=0.75]");
        assertEquals("my pay.png", l.target);
        assertEquals(0.75, l.threshold);
    }

    @Test
    void ocrModes() {
        VisionLocator l = VisionLocator.parse("ocr", "\"Pay   now\"");
        assertEquals(VisionLocator.Kind.OCR, l.kind);
        assertEquals(VisionLocator.Mode.CONTAINS, l.mode);
        assertEquals("Pay now", l.target);
        assertEquals("eng", l.lang);
        assertEquals(VisionLocator.DEFAULT_CONF, l.minConfidence);

        l = VisionLocator.parse("ocr", "=Pay now[conf=80][lang=eng+deu]");
        assertEquals(VisionLocator.Mode.EXACT, l.mode);
        assertEquals("Pay now", l.target);
        assertEquals(80, l.minConfidence);
        assertEquals("eng+deu", l.lang);

        l = VisionLocator.parse("ocr", "/pay\\s+now/i");
        assertEquals(VisionLocator.Mode.REGEX, l.mode);
        assertTrue(l.regex.matcher("PAY  NOW").find());
        // brackets that are not key=value groups stay part of the text
        l = VisionLocator.parse("ocr", "Total [EUR]");
        assertEquals("Total [EUR]", l.target);
    }

    @Test
    void malformedLocatorsNameThemselves() {
        assertMessage("image@: empty image path", "image", "''");
        assertMessage("image@[threshold=0.8]: empty image path", "image", "[threshold=0.8]");
        assertMessage("image@pay.png[threshold=2]: [threshold] must be between 0.05 and 1, got 2", "image", "pay.png[threshold=2]");
        assertMessage("[threshold] must be a number", "image", "pay.png[threshold=high]");
        assertMessage("unknown option [conf] (threshold, scales, dpr)", "image", "pay.png[conf=50]");
        assertMessage("unknown option [threshold] (conf, lang, dpr)", "ocr", "Pay[threshold=0.9]");
        assertMessage("option [conf] given twice", "ocr", "Pay[conf=50][conf=60]");
        assertMessage("[scales] must be between 0.1 and 8", "image", "a.png[scales=1,0]");
        assertMessage("invalid regex", "ocr", "/pay(/");
        assertMessage("matches empty text", "ocr", "/x*/");
        assertMessage("empty text", "ocr", "=   ");
        assertMessage("[lang] must be tesseract language codes", "ocr", "Pay[lang=../../etc]");
        assertMessage("[dpr] must be between", "ocr", "Pay[dpr=0]");
        assertThrows(IllegalArgumentException.class, () -> VisionLocator.parse("css", "x"));
    }

    @Test
    void prefixes() {
        assertTrue(VisionLocator.isVision("image"));
        assertTrue(VisionLocator.isVision("OCR"));
        assertFalse(VisionLocator.isVision("img"));
        assertFalse(VisionLocator.isVision(null));
    }

    private static void assertMessage(String part, String by, String classifier) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> VisionLocator.parse(by, classifier));
        assertTrue(e.getMessage().contains(part), e.getMessage());
    }
}
