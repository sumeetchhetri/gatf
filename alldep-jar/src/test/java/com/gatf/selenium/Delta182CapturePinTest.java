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
package com.gatf.selenium;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Δ182 pin, capture family (EleScreenshotCommand, PrintPDFCommand, ReadImageTextCommand, ReadQRCodeBarCodeCommand, SaveImageCommand, ScreenshotCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182CapturePinTest {

    static String dump(Command c) {
        StringBuilder b = new StringBuilder(c.getClass().getSimpleName()).append('{').append(c.toCmd()).append(" => ").append(c.javacode()).append('}');
        if (c.children != null && !c.children.isEmpty()) {
            b.append('[');
            for (Command k : c.children) b.append(dump(k)).append(';');
            b.append(']');
        }
        return b.toString();
    }

    static String norm(String s) {
        return s == null ? null : s.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("[0-9]{10,}\\.png", "<n>.png");
    }

    static String run(String line) {
        Command.CommandState st = new Command.CommandState();
        try {
            Command c = Command.parse(new Object[] { line, 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
            return c == null ? "NULL" : norm(dump(c));
        } catch (Throwable t) {
            // a NullPointerException is pinned by type only: its helpful-NPE text depends on JVM flags
            return t instanceof NullPointerException ? "ERR:NullPointerException" : "ERR:" + t.getClass().getSimpleName() + ":" + norm(String.valueOf(t.getMessage()));
        }
    }

    static final String[][] ROWS = {
        { "ScreenshotCommand", "screenshot", "ScreenshotCommand{screenshot \"<n>.png\" => screenshotAsFile(get___d___(), evaluate(\"<n>.png\"));\n}" },
        { "ScreenshotCommand", "screenshot \"/path/to/image/file/file.png\"", "ScreenshotCommand{screenshot \"/path/to/image/file/file.png\" => screenshotAsFile(get___d___(), evaluate(\"/path/to/image/file/file.png\"));\n}" },
        { "EleScreenshotCommand", "ele-screenshot id@'eleid'", "EleScreenshotCommand{ele-screenshot \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());elementScreenshotAsFile(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\"));\n}" },
        { "EleScreenshotCommand", "ele-screenshot id@'eleid' '/path/to/image/file/file.png'", "EleScreenshotCommand{ele-screenshot \"/path/to/image/file/file.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());elementScreenshotAsFile(get___d___(), ___ce___.get(0), evaluate(\"/path/to/image/file/file.png\"));\n}" },
        { "SaveImageCommand", "imgsave id@'eleid'", "SaveImageCommand{imgsave \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());saveImageToFile(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\"));\n}" },
        { "SaveImageCommand", "imgsave id@'eleid' '/path/to/image/file/file.png'", "SaveImageCommand{imgsave \"/path/to/image/file/file.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());saveImageToFile(get___d___(), ___ce___.get(0), evaluate(\"/path/to/image/file/file.png\"));\n}" },
        { "SaveImageCommand", "imgsave image@'logo.png' '/path/to/image/file/logo-on-screen.png'", "SaveImageCommand{imgsave \"/path/to/image/file/logo-on-screen.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"logo.png\"), evaluate(\"\")}, new String[]{\"image\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector image@'logo.png' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector image@'logo.png' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());saveImageToFile(get___d___(), ___ce___.get(0), evaluate(\"/path/to/image/file/logo-on-screen.png\"));\n}" },
        { "ReadImageTextCommand", "readimgtext id@'eleid' somevar", "ReadImageTextCommand{readimgtext somevar \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"somevar\", readImageText(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadImageTextCommand", "ocr id@'eleid' somevar", "ReadImageTextCommand{readimgtext somevar \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"somevar\", readImageText(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadImageTextCommand", "readimgtext id@'eleid' captchatext '/path/to/image/file/file.png'", "ReadImageTextCommand{readimgtext captchatext \"/path/to/image/file/file.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"captchatext\", readImageText(get___d___(), ___ce___.get(0), evaluate(\"/path/to/image/file/file.png\")));\n}" },
        { "ReadImageTextCommand", "readimgtext image@'price-box.png' pricetext", "ReadImageTextCommand{readimgtext pricetext \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"price-box.png\"), evaluate(\"\")}, new String[]{\"image\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector image@'price-box.png' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector image@'price-box.png' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"pricetext\", readImageText(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadQRCodeBarCodeCommand", "readqrbar id@'eleid' somevar", "ReadQRCodeBarCodeCommand{readqrbar somevar \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"somevar\", readQrBarCode(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadQRCodeBarCodeCommand", "qrcode id@'eleid' somevar", "ReadQRCodeBarCodeCommand{readqrbar somevar \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"somevar\", readQrBarCode(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadQRCodeBarCodeCommand", "barcode id@'eleid' somevar", "ReadQRCodeBarCodeCommand{readqrbar somevar \"<n>.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"somevar\", readQrBarCode(get___d___(), ___ce___.get(0), evaluate(\"<n>.png\")));\n}" },
        { "ReadQRCodeBarCodeCommand", "readqrbar id@'eleid' captchatext '/path/to/image/file/file.png'", "ReadQRCodeBarCodeCommand{readqrbar captchatext \"/path/to/image/file/file.png\" => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"eleid\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'eleid' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'eleid' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\n___add_var__(\"captchatext\", readQrBarCode(get___d___(), ___ce___.get(0), evaluate(\"/path/to/image/file/file.png\")));\n}" },
        { "PrintPDFCommand", "printpdf '/path/to/page.pdf'", "PrintPDFCommand{printpdf \"/path/to/page.pdf\" => \nprintToPdf(___cw___, evaluate(\"/path/to/page.pdf\"), false, \"|\");\n}" },
        { "PrintPDFCommand", "printpdf '/path/to/page.pdf' text", "PrintPDFCommand{printpdf \"/path/to/page.pdf\" text => \nprintToPdf(___cw___, evaluate(\"/path/to/page.pdf\"), true, \"|\");\n}" },
        { "PrintPDFCommand", "printpdf '/path/to/page.pdf' text ;", "PrintPDFCommand{printpdf \"/path/to/page.pdf\" text ; => \nprintToPdf(___cw___, evaluate(\"/path/to/page.pdf\"), true, \";\");\n}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
