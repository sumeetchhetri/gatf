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

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Random;

/** Δ193: deterministic synthetic screens and buttons for the matcher tests (no files, no fonts). */
final class VisionFixtures {

    private VisionFixtures() {}

    /** A busy "page": gradient, grid lines and random boxes (seeded), {@code w x h}. */
    static BufferedImage screen(int w, int h, long seed) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(245, 247, 250), w, h, new Color(220, 228, 236)));
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(200, 205, 215));
        for (int x = 0; x < w; x += 37) g.drawLine(x, 0, x, h);
        for (int y = 0; y < h; y += 29) g.drawLine(0, y, w, y);
        Random r = new Random(seed);
        for (int i = 0; i < 40; i++) {
            g.setColor(new Color(r.nextInt(200), r.nextInt(200), r.nextInt(200)));
            g.fillRect(r.nextInt(w), r.nextInt(h), 5 + r.nextInt(30), 3 + r.nextInt(12));
        }
        g.dispose();
        return img;
    }

    /** Draws the "pay" button at (x, y), {@code s} times its 1x size (96 x 36): a rounded bar, a ring and a tick. */
    static void button(BufferedImage img, int x, int y, double s) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.translate(x, y);
        g.scale(s, s);
        g.setColor(new Color(30, 110, 220));
        g.fillRoundRect(0, 0, 96, 36, 14, 14);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(3f));
        g.drawOval(10, 8, 20, 20);
        g.drawLine(40, 18, 50, 27);
        g.drawLine(50, 27, 84, 9);
        g.fillRect(58, 22, 26, 4);
        g.dispose();
    }

    /** The button alone on a white margin of {@code pad} px, at 1x: what a user crops for image@. */
    static BufferedImage template(int pad) {
        BufferedImage t = new BufferedImage(96 + 2 * pad, 36 + 2 * pad, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = t.createGraphics();
        g.setColor(new Color(245, 247, 250));
        g.fillRect(0, 0, t.getWidth(), t.getHeight());
        g.dispose();
        button(t, pad, pad, 1);
        return t;
    }

    static BufferedImage flat(int w, int h, Color c) {
        BufferedImage t = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = t.createGraphics();
        g.setColor(c);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return t;
    }

    /** {@code img} resized to {@code s} (smooth), as a screen at another device-pixel ratio renders it. */
    static BufferedImage scaled(BufferedImage img, double s) {
        int w = (int) Math.round(img.getWidth() * s), h = (int) Math.round(img.getHeight() * s);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(img, 0, 0, w, h, null);
        g.dispose();
        return out;
    }
}
