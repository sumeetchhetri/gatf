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

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import net.sourceforge.tess4j.ITessAPI;
import net.sourceforge.tess4j.ITesseract;
import net.sourceforge.tess4j.Tesseract1;
import net.sourceforge.tess4j.Word;

/**
 * Δ193: the one OCR engine behind {@code ocr@} locators and the {@code ocr} / {@code readimgtext} commands (tess4j's
 * {@link Tesseract1}). Tesseract1 wraps a native, non-thread-safe handle, so each thread keeps its own instance per
 * (data path, language); concurrent scripts under the load engines never share one.
 */
public final class TesseractOcr implements VisionResolver.Ocr {

    private static final ThreadLocal<Map<String, ITesseract>> ENGINES = ThreadLocal.withInitial(HashMap::new);

    /** The {@code tesseract.training.data.path} extra property, or null (tesseract's own default, TESSDATA_PREFIX). */
    private final String dataPath;

    public TesseractOcr(String dataPath) {
        this.dataPath = dataPath == null || dataPath.trim().isEmpty() ? null : dataPath.trim();
    }

    /** Page segmentation: tesseract's automatic layout, and one uniform block (reads text on buttons the layout pass drops). */
    static final int PSM_AUTO = ITessAPI.TessPageSegMode.PSM_AUTO, PSM_BLOCK = ITessAPI.TessPageSegMode.PSM_SINGLE_BLOCK;

    ITesseract engine(String lang) {
        return engine(lang, -1);
    }

    /** Where tesseract's language data usually is when neither the config nor TESSDATA_PREFIX says. */
    static final String[] DEFAULT_DATA_DIRS = { "/usr/share/tesseract-ocr/5/tessdata", "/usr/share/tesseract-ocr/4.00/tessdata",
            "/usr/share/tessdata", "/usr/local/share/tessdata", "/opt/homebrew/share/tessdata", "/usr/local/share/tesseract-ocr/tessdata" };

    /**
     * The directory holding {@code <lang>.traineddata} for every language of {@code lang} ({@code eng+deu}): the configured
     * path, else TESSDATA_PREFIX, else a usual install location; each also as {@code <dir>/tessdata}. Null when
     * {@code strict} is false and no directory is known (tesseract then looks on its own, as before). Tesseract aborts
     * the whole JVM on a language it has no data for, so a missing file is an error here instead.
     */
    static String dataDir(String configured, String env, String lang, boolean strict, String[] defaults) {
        List<String> tried = new ArrayList<String>();
        if (configured != null) tried.add(configured);
        else if (env != null && !env.trim().isEmpty()) tried.add(env.trim());
        else if (strict) for (String d : defaults) tried.add(d);
        else {
            // wave-3 merge (found by Δ206a): ocr / readimgtext used to leave tesseract to look on its own (./eng.traineddata),
            // which aborts the JVM (SIGSEGV) when it isn't there. Use a usual install location that has the data; none: as before.
            for (String d : defaults) {
                for (String dir : new String[] { d, new java.io.File(d, "tessdata").getPath() }) {
                    boolean all = true;
                    for (String l : lang.split("\\+")) if (!new java.io.File(dir, l + ".traineddata").isFile()) { all = false; break; }
                    if (all) return dir;
                }
            }
            return null;
        }
        for (String d : tried) {
            for (String dir : new String[] { d, new java.io.File(d, "tessdata").getPath() }) {
                boolean all = true;
                for (String l : lang.split("\\+")) if (!new java.io.File(dir, l + ".traineddata").isFile()) { all = false; break; }
                if (all) return dir;
            }
        }
        throw new IllegalStateException("no tesseract language data for '" + lang + "' (looked for <lang>.traineddata in "
                + String.join(", ", tried) + "): install it, or set the tesseract.training.data.path extra property or TESSDATA_PREFIX");
    }

    ITesseract engine(String lang, int psm) {
        String key = dataPath + "\u0000" + lang + "\u0000" + psm;
        Map<String, ITesseract> m = ENGINES.get();
        ITesseract t = m.get(key);
        if (t == null) {
            // ocr@ words (psm >= 0): always checked; the ocr / readimgtext commands: checked when a directory is configured
            String dir = dataDir(dataPath, System.getenv("TESSDATA_PREFIX"), lang, psm >= 0, DEFAULT_DATA_DIRS);
            try {
                t = new Tesseract1();
                if (dir != null) t.setDatapath(dir);
                t.setLanguage(lang);
                if (psm >= 0) t.setPageSegMode(psm);
            } catch (Throwable e) {   // UnsatisfiedLinkError when the native library is missing
                throw new IllegalStateException("Unable to initialize tesseract engine: " + e.getMessage(), e);
            }
            m.put(key, t);
        }
        return t;
    }

    /** The whole image's text (the {@code ocr} / {@code readimgtext} commands). */
    public String text(BufferedImage img) {
        try {
            return engine("eng").doOCR(img);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable e) {
            throw new RuntimeException("Unable to extract text from image file", e);
        }
    }

    /** The words on a screen, by tesseract's automatic layout. */
    @Override
    public List<OcrMatcher.Word> words(BufferedImage img, String lang) {
        return pass(img, Objects.requireNonNull(lang), PSM_AUTO);
    }

    /**
     * A second reading as one uniform block: a screen mixes paragraphs with text on buttons and in fields, and the
     * layout pass drops some of the latter. Only asked for when the first reading did not find the text.
     */
    @Override
    public List<OcrMatcher.Word> more(BufferedImage img, String lang) {
        return pass(img, Objects.requireNonNull(lang), PSM_BLOCK);
    }

    private List<OcrMatcher.Word> pass(BufferedImage img, String lang, int psm) {
        List<Word> ws;
        try {
            ws = engine(lang, psm).getWords(img, ITessAPI.TessPageIteratorLevel.RIL_WORD);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("tesseract could not read the screen: " + e.getMessage(), e);
        }
        List<OcrMatcher.Word> out = new ArrayList<OcrMatcher.Word>();
        if (ws == null) return out;
        for (Word w : ws) {
            Rectangle r = w.getBoundingBox();
            if (r == null) continue;
            out.add(new OcrMatcher.Word(w.getText(), r.x, r.y, r.width, r.height, w.getConfidence()));
        }
        return out;
    }
}
