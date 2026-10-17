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

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ193: tesseract aborts the whole JVM (SIGSEGV) on a language it has no data for, so the language data is looked up
 * before the engine starts and a missing file is a clear error. No native library is needed for these checks.
 */
class TesseractOcrTest {

    @TempDir
    Path tmp;

    @Test
    void findsEveryLanguageOfAPlusList() throws Exception {
        Path td = Files.createDirectories(tmp.resolve("tessdata"));
        Files.write(td.resolve("eng.traineddata"), new byte[] { 1 });
        Files.write(td.resolve("deu.traineddata"), new byte[] { 1 });
        assertEquals(td.toString(), TesseractOcr.dataDir(td.toString(), null, "eng+deu", true, new String[0]));
        // a prefix that holds a tessdata folder works too
        assertEquals(td.toString(), TesseractOcr.dataDir(tmp.toString(), null, "eng", true, new String[0]));
        // TESSDATA_PREFIX when nothing is configured
        assertEquals(td.toString(), TesseractOcr.dataDir(null, td.toString(), "deu", true, new String[0]));
        // the usual install locations, for ocr@
        assertEquals(td.toString(), TesseractOcr.dataDir(null, null, "eng", true, new String[] { tmp.resolve("nope").toString(), td.toString() }));
    }

    @Test
    void aMissingLanguageIsAnErrorNotACrash() throws Exception {
        Path td = Files.createDirectories(tmp.resolve("tessdata"));
        Files.write(td.resolve("eng.traineddata"), new byte[] { 1 });
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> TesseractOcr.dataDir(td.toString(), null, "eng+zzz", true, new String[0]));
        assertTrue(e.getMessage().startsWith("no tesseract language data for 'eng+zzz' (looked for <lang>.traineddata in " + td), e.getMessage());
        assertThrows(IllegalStateException.class, () -> TesseractOcr.dataDir(null, null, "eng", true, new String[] { tmp.resolve("x").toString() }));
        // a configured path is checked for the ocr / readimgtext commands too
        assertThrows(IllegalStateException.class, () -> TesseractOcr.dataDir(tmp.resolve("missing").toString(), null, "eng", false, new String[0]));
    }

    @Test
    void theCommandsKeepTesseractsOwnLookupWhenNothingIsConfigured() {
        assertNull(TesseractOcr.dataDir(null, null, "eng", false, new String[] { "/nowhere" }));
        assertNull(TesseractOcr.dataDir(null, " ", "eng", false, new String[0]));
    }

    /** Wave-3 merge (found by Δ206a): readimgtext uses a usual install location that has the data, never ./eng.traineddata. */
    @Test
    void theCommandsUseAUsualLocationThatHasTheData() throws Exception {
        Path td = Files.createDirectories(tmp.resolve("share/tessdata"));
        Files.write(td.resolve("eng.traineddata"), new byte[] { 1 });
        assertEquals(td.toString(), TesseractOcr.dataDir(null, null, "eng", false, new String[] { "/nowhere", tmp.resolve("share").toString() }));
        assertNull(TesseractOcr.dataDir(null, null, "deu", false, new String[] { tmp.resolve("share").toString() }));
    }

    @Test
    void anUnknownLanguageThroughTheEngineFailsBeforeTheNativeCall() throws Exception {
        Path td = Files.createDirectories(tmp.resolve("tessdata"));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new TesseractOcr(td.toString()).words(new java.awt.image.BufferedImage(10, 10, java.awt.image.BufferedImage.TYPE_INT_RGB), "zzz"));
        assertTrue(e.getMessage().contains("no tesseract language data for 'zzz'"), e.getMessage());
    }
}
