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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ193 R1: the template matcher on synthetic fixture screens. */
class TemplateMatcherTest {

    private static final List<Double> SCALES = VisionLocator.DEFAULT_SCALES;

    @Test
    void findsTheButtonAtScaleOne() {
        BufferedImage screen = VisionFixtures.screen(800, 500, 1);
        VisionFixtures.button(screen, 413, 271, 1);
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(VisionFixtures.template(4)), 0.9, SCALES);
        assertEquals(1, r.matches.size(), String.valueOf(r.matches));
        Region m = r.matches.get(0);
        assertEquals(409, m.x, 1);   // the template's 4px margin sits around the button
        assertEquals(267, m.y, 1);
        assertEquals(1.0, m.scale);
        assertTrue(m.score > 0.9, "score " + m.score);   // the crop's margin is not the page's busy background
        // a crop with no margin is the button's own pixels
        TemplateMatcher.Result exact = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(VisionFixtures.template(0)), 0.9, SCALES);
        assertTrue(exact.matches.get(0).score > 0.99, "score " + exact.matches.get(0).score);
        assertEquals(413, exact.matches.get(0).x);
        assertEquals(271, exact.matches.get(0).y);
    }

    @Test
    void findsAOneXTemplateOnATwoXScreen() {
        // the screen at device-pixel ratio 2 draws the button twice as large; the 1x template matches at scale 2
        BufferedImage screen = VisionFixtures.screen(1400, 900, 2);
        VisionFixtures.button(screen, 600, 500, 2);
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(VisionFixtures.template(0)), 0.9, SCALES);
        assertEquals(1, r.matches.size(), String.valueOf(r.matches));
        Region m = r.matches.get(0);
        assertEquals(2.0, m.scale);
        assertEquals(600, m.x, 2);
        assertEquals(500, m.y, 2);
        assertEquals(192, m.w);
        Region click = m.toClick(2);
        assertEquals(300 + 48, click.cx(), 1);
        assertEquals(250 + 18, click.cy(), 1);
    }

    @Test
    void aSmoothedRescaledScreenStillMatches() {
        // a 1.5x screen produced by resampling (not redrawing) blurs edges: the score drops but stays above 0.9
        BufferedImage base = VisionFixtures.screen(600, 400, 3);
        VisionFixtures.button(base, 100, 120, 1);
        BufferedImage screen = VisionFixtures.scaled(base, 1.5);
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(VisionFixtures.template(0)), 0.9, SCALES);
        assertEquals(1, r.matches.size(), String.valueOf(r.matches) + " best " + r.best);
        assertEquals(1.5, r.matches.get(0).scale);
        assertEquals(150, r.matches.get(0).x, 2);
    }

    @Test
    void belowThresholdIsNoMatchButReportsTheBest() {
        BufferedImage screen = VisionFixtures.screen(800, 500, 4);
        BufferedImage other = VisionFixtures.template(0);
        // a near miss: the same button with its tick and bar painted out
        VisionFixtures.button(screen, 300, 200, 1);
        java.awt.Graphics2D g = screen.createGraphics();
        g.setColor(new Color(30, 110, 220));
        g.fillRect(300 + 38, 200 + 6, 50, 24);
        g.dispose();
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(other), 0.9, SCALES);
        assertTrue(r.matches.isEmpty(), String.valueOf(r.matches));
        assertTrue(r.best != null && r.best.score < 0.9 && r.best.score > 0.3, "best " + r.best);
        assertEquals(300, r.best.x, 4);
    }

    @Test
    void twoEqualButtonsAreTwoMatchesAndOverlapsCollapse() {
        BufferedImage screen = VisionFixtures.screen(900, 500, 5);
        VisionFixtures.button(screen, 100, 100, 1);
        VisionFixtures.button(screen, 600, 350, 1);
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(VisionFixtures.template(0)), 0.9,
                Arrays.asList(0.9, 1.0, 1.1));   // neighbouring scales hit the same buttons: still two matches
        assertEquals(2, r.matches.size(), String.valueOf(r.matches));
        assertTrue(r.matches.get(0).score >= r.matches.get(1).score);
    }

    @Test
    void flatTemplatesAreRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TemplateMatcher.match(
                GrayImage.of(VisionFixtures.screen(200, 200, 6)), GrayImage.of(VisionFixtures.flat(20, 20, Color.WHITE)), 0.9, SCALES));
        assertTrue(e.getMessage().contains("single flat colour"), e.getMessage());
    }

    @Test
    void aTemplateLargerThanTheScreenAtEveryScaleHasNoBest() {
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(VisionFixtures.screen(80, 30, 7)),
                GrayImage.of(VisionFixtures.template(10)), 0.9, Collections.singletonList(1.0));
        assertTrue(r.matches.isEmpty());
        assertEquals(null, r.best);
    }

    @Test
    void smallTemplatesUseTheFullScan() {
        // a 12x12 icon: the coarse level is skipped (factor 1)
        BufferedImage screen = VisionFixtures.screen(300, 200, 8);
        BufferedImage icon = VisionFixtures.template(0).getSubimage(8, 6, 26, 26);
        BufferedImage small = VisionFixtures.scaled(icon, 12 / 26.0);
        java.awt.Graphics2D g = screen.createGraphics();
        g.drawImage(small, 211, 77, null);
        g.dispose();
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(small), 0.95, Collections.singletonList(1.0));
        assertEquals(1, r.matches.size(), String.valueOf(r.matches) + " best " + r.best);
        assertEquals(211, r.matches.get(0).x);
        assertEquals(77, r.matches.get(0).y);
    }

    @Test
    void aFourKScreenIsScannedAtACappedCoarseWidth() {
        // 3840 px wide: the coarse scan shrinks the screen to at most 1280 px while the 26 px icon keeps 5 px
        BufferedImage screen = VisionFixtures.screen(3840, 2160, 10);
        VisionFixtures.button(screen, 2501, 1703, 2);
        BufferedImage icon = VisionFixtures.template(0).getSubimage(8, 6, 26, 26);   // the ring, cut at 1x
        TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(icon), 0.9, SCALES);
        assertEquals(1, r.matches.size(), String.valueOf(r.matches) + " best " + r.best);
        assertEquals(2.0, r.matches.get(0).scale);
        assertEquals(2501 + 16, r.matches.get(0).x, 3);
        assertEquals(1703 + 12, r.matches.get(0).y, 3);
    }

    @Test
    void anOutlinedBoxIsFoundWhateverTheCropMargin() {
        // thin borders on a plain page: the shrunk coarse copy blurs them, so its score at the true spot can be low
        for (int margin = 0; margin <= 14; margin++) {
            for (int[] at : new int[][] { { 300, 200 }, { 301, 203 }, { 517, 389 } }) {
                BufferedImage screen = VisionFixtures.flat(1000, 700, new Color(250, 250, 250));
                java.awt.Graphics2D g = screen.createGraphics();
                g.setColor(new Color(60, 60, 60));
                g.setStroke(new java.awt.BasicStroke(3f));
                g.drawRect(at[0], at[1], 240, 44);
                g.setColor(new Color(150, 150, 150));
                g.fillRect(at[0] + 12, at[1] + 18, 70, 9);   // placeholder-like text bar
                g.dispose();
                BufferedImage crop = screen.getSubimage(at[0] - 1 - margin, at[1] - 1 - margin, 243 + 2 * margin, 47 + 2 * margin);
                TemplateMatcher.Result r = TemplateMatcher.match(GrayImage.of(screen), GrayImage.of(crop), 0.9, SCALES);
                assertEquals(1, r.matches.size(), "margin " + margin + " at " + at[0] + "," + at[1] + ": best " + r.best);
                assertEquals(at[0] - 1 - margin, r.matches.get(0).x, "margin " + margin);
            }
        }
    }

    @Test
    void transparentTemplatePixelsCountAsWhite() {
        BufferedImage t = new BufferedImage(4, 1, BufferedImage.TYPE_INT_ARGB);
        t.setRGB(0, 0, 0x00000000);      // fully transparent black
        t.setRGB(1, 0, 0xff000000);      // opaque black
        GrayImage g = GrayImage.of(t);
        assertEquals(255f, g.at(0, 0), 0.01);
        assertEquals(0f, g.at(1, 0), 0.01);
    }

    @Test
    void resizeKeepsTheMean() {
        GrayImage g = GrayImage.of(VisionFixtures.screen(97, 61, 9));
        double m0 = mean(g), m1 = mean(g.resize(31, 20)), m2 = mean(g.resize(200, 130));
        assertEquals(m0, m1, 1.0);
        assertEquals(m0, m2, 1.0);
    }

    private static double mean(GrayImage g) {
        double s = 0;
        for (int y = 0; y < g.h; y++) for (int x = 0; x < g.w; x++) s += g.at(x, y);
        return s / (g.w * g.h);
    }
}
