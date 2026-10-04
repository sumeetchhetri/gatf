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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Δ193: an {@code image@} or {@code ocr@} locator, parsed. Both resolve to a region of the screen (the page's viewport on
 * the web, the session screenshot on a desktop app), never to a DOM element.
 * <ul>
 * <li>{@code image@"button.png"}: template match of an image file. Options: {@code [threshold=0.9]} (normalised
 *     cross-correlation, 0..1, default {@value #DEFAULT_THRESHOLD}), {@code [scales=1,1.5,2]} (template scales to try;
 *     default {@link #DEFAULT_SCALES} plus the screen's device-pixel ratio and its inverse).</li>
 * <li>{@code ocr@"Pay now"}: text read from the screen. {@code Pay now} matches case-insensitively as a substring of a
 *     run of words on one line, {@code =Pay now} matches the run exactly, {@code /pay\s+now/i} is a regex. Options:
 *     {@code [conf=60]} (lowest word confidence, 0..100, default {@value #DEFAULT_CONF}), {@code [lang=eng]}
 *     (tesseract language, default {@code eng}).</li>
 * <li>Both: {@code [dpr=2]} sets the screenshot-to-click scale when it cannot be measured (desktop sessions).</li>
 * </ul>
 * Options are trailing {@code [key=value]} groups. Pure: no Selenium, no image I/O.
 */
public final class VisionLocator {

    public enum Kind { IMAGE, OCR }

    public enum Mode { CONTAINS, EXACT, REGEX }

    public static final double DEFAULT_THRESHOLD = 0.9;
    public static final double DEFAULT_CONF = 60;
    public static final List<Double> DEFAULT_SCALES = Collections.unmodifiableList(java.util.Arrays.asList(0.5, 0.75, 1.0, 1.25, 1.5, 2.0));

    public final Kind kind;
    /** The image path (IMAGE) or the text / exact text / regex source (OCR). */
    public final String target;
    public final Mode mode;
    /** Compiled for {@link Mode#REGEX}, else null. */
    public final Pattern regex;
    public final double threshold;
    /** Explicit {@code [scales=...]}, or null for the default set. */
    public final List<Double> scales;
    public final double minConfidence;
    public final String lang;
    /** Explicit {@code [dpr=...]}, or 0 to measure it. */
    public final double dpr;
    /** The locator as written ({@code image@...}), for messages. */
    public final String text;

    private VisionLocator(Kind kind, String target, Mode mode, Pattern regex, double threshold, List<Double> scales,
            double minConfidence, String lang, double dpr, String text) {
        this.kind = kind;
        this.target = target;
        this.mode = mode;
        this.regex = regex;
        this.threshold = threshold;
        this.scales = scales;
        this.minConfidence = minConfidence;
        this.lang = lang;
        this.dpr = dpr;
        this.text = text;
    }

    /** True for the {@code image} and {@code ocr} prefixes (any case). */
    public static boolean isVision(String by) {
        return by != null && (by.equalsIgnoreCase("image") || by.equalsIgnoreCase("ocr"));
    }

    private static final Pattern OPTS = Pattern.compile("((?:\\[[A-Za-z]+=[^\\[\\]]*\\])+)\\s*$");
    private static final Pattern OPT = Pattern.compile("\\[([A-Za-z]+)=([^\\[\\]]*)\\]");
    private static final Pattern REGEX = Pattern.compile("^/(.+)/([imsu]*)$", Pattern.DOTALL);

    /**
     * Parses {@code by@classifier}; {@code classifier} may still carry its quotes. Throws IllegalArgumentException with a
     * message that names the locator for anything malformed.
     */
    public static VisionLocator parse(String by, String classifier) {
        if (!isVision(by)) throw new IllegalArgumentException("not an image@ / ocr@ locator: " + by + "@" + classifier);
        Kind kind = by.equalsIgnoreCase("image") ? Kind.IMAGE : Kind.OCR;
        String c = unquote(classifier == null ? "" : classifier.trim());
        String shown = kind.name().toLowerCase(Locale.ROOT) + "@" + c;
        String body = c;
        double threshold = DEFAULT_THRESHOLD, conf = DEFAULT_CONF, dpr = 0;
        List<Double> scales = null;
        String lang = "eng";
        Matcher om = OPTS.matcher(c);
        if (om.find()) {   // image@[threshold=0.8] is options with no path: the empty-path error below
            body = c.substring(0, om.start()).trim();
            Matcher m = OPT.matcher(om.group(1));
            List<String> seen = new ArrayList<String>();
            while (m.find()) {
                String k = m.group(1).toLowerCase(Locale.ROOT), v = m.group(2).trim();
                if (seen.contains(k)) throw new IllegalArgumentException(shown + ": option [" + k + "] given twice");
                seen.add(k);
                if (k.equals("dpr")) {
                    dpr = number(shown, k, v, 0.25, 8);
                } else if (kind == Kind.IMAGE && k.equals("threshold")) {
                    threshold = number(shown, k, v, 0.05, 1);
                } else if (kind == Kind.IMAGE && k.equals("scales")) {
                    scales = new ArrayList<Double>();
                    for (String s : v.split(",")) {
                        double d = number(shown, k, s.trim(), 0.1, 8);
                        if (!scales.contains(d)) scales.add(d);
                    }
                    scales = Collections.unmodifiableList(scales);
                } else if (kind == Kind.OCR && k.equals("conf")) {
                    conf = number(shown, k, v, 0, 100);
                } else if (kind == Kind.OCR && k.equals("lang")) {
                    if (!v.matches("[A-Za-z_]+(\\+[A-Za-z_]+)*")) throw new IllegalArgumentException(shown + ": [lang] must be tesseract language codes such as eng or eng+deu");
                    lang = v;
                } else {
                    throw new IllegalArgumentException(shown + ": unknown option [" + k + "] ("
                            + (kind == Kind.IMAGE ? "threshold, scales, dpr" : "conf, lang, dpr") + ")");
                }
            }
        }
        body = unquote(body);   // image@'pay.png'[threshold=0.8]: options after the closing quote
        if (body.isEmpty()) throw new IllegalArgumentException(shown + ": empty " + (kind == Kind.IMAGE ? "image path" : "text"));
        Mode mode = Mode.CONTAINS;
        Pattern regex = null;
        String target = body;
        if (kind == Kind.OCR) {
            Matcher rm = REGEX.matcher(body);
            if (rm.matches()) {
                mode = Mode.REGEX;
                target = rm.group(1);
                int f = Pattern.UNICODE_CASE;
                String flags = rm.group(2);
                for (int i = 0; i < flags.length(); i++) {
                    char ch = flags.charAt(i);
                    if (flags.indexOf(ch) != i) throw new IllegalArgumentException(shown + ": duplicate regex flag '" + ch + "'");
                    if (ch == 'i') f |= Pattern.CASE_INSENSITIVE;
                    else if (ch == 's') f |= Pattern.DOTALL;
                    else if (ch == 'm') f |= Pattern.MULTILINE;
                }
                try {
                    regex = Pattern.compile(target, f);
                } catch (PatternSyntaxException e) {
                    throw new IllegalArgumentException(shown + ": invalid regex: " + e.getDescription());
                }
                if (regex.matcher("").find()) throw new IllegalArgumentException(shown + ": the regex matches empty text, so it would match everywhere");
            } else if (body.startsWith("=")) {
                mode = Mode.EXACT;
                target = body.substring(1).trim();
                if (target.isEmpty()) throw new IllegalArgumentException(shown + ": empty text");
            }
            target = mode == Mode.REGEX ? target : OcrMatcher.norm(target);
            if (target.isEmpty()) throw new IllegalArgumentException(shown + ": empty text");
        }
        return new VisionLocator(kind, target, mode, regex, threshold, scales, conf, lang, dpr, shown);
    }

    private static double number(String shown, String k, String v, double min, double max) {
        double d;
        try {
            d = Double.parseDouble(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(shown + ": [" + k + "] must be a number, got '" + v + "'");
        }
        if (Double.isNaN(d) || d < min || d > max) throw new IllegalArgumentException(shown + ": [" + k + "] must be between " + fmt(min) + " and " + fmt(max) + ", got " + v);
        return d;
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    static String unquote(String s) {
        if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'') && s.charAt(s.length() - 1) == s.charAt(0)) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    @Override
    public String toString() {
        return text;
    }
}
