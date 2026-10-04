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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/** Δ193: image@ / ocr@ in seleasy: accepted by the transpiler, checked at compile time, and handed to the runtime as written. */
class VisionParseTest {

    @TempDir
    Path tmp;

    private Command read(String sel) throws Exception {
        Files.createDirectories(tmp.resolve("tests"));
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), tmp.resolve("gatf-config.xml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.write(tmp.resolve("tests/t.sel"), sel.getBytes(StandardCharsets.UTF_8));
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        File f = ctx.getResourceFile("t.sel");
        return Command.read(f, new ArrayList<String>(), ctx);
    }

    @Test
    void screenLocatorsTranspileWithTheirOptions() throws Exception {
        String java = read("open chrome\ngoto 'http://localhost/'\nclick image@'pay.png'\nclick ocr@'Pay now'\n"
                + "type 'alice' image@'name-field.png'[threshold=0.8]\nhover ocr@'=Menu'[conf=70]\n"
                + "readimgtext image@'price-box.png' price\nimgsave ocr@'/total:?/i' 'total.png'\n?? ocr@'Order placed'\n").javacode();
        assertTrue(java.contains("new String[]{\"image\", \"\"}"), java);
        assertTrue(java.contains("evaluate(\"pay.png\")"), java);
        assertTrue(java.contains("evaluate(\"Pay now\")"), "a quoted text with a space stays one locator");
        assertTrue(java.contains("evaluate(\"'name-field.png'[threshold=0.8]\")"), "options after the quote reach the runtime");
        assertTrue(java.contains("evaluate(\"'=Menu'[conf=70]\")"), java);
        assertTrue(java.contains("readImageText(get___d___(), ___ce___.get(0), "), java);
        assertTrue(java.contains("saveImageToFile(get___d___(), ___ce___.get(0), evaluate(\"total.png\"))"), java);
    }

    @Test
    void malformedScreenLocatorsFailAtCompileTimeWithTheLine() throws Exception {
        assertParseError("open chrome\nclick image@'pay.png'[threshold=3]\n", "image@'pay.png'[threshold=3]: [threshold] must be between 0.05 and 1", 2);
        assertParseError("open chrome\ngoto 'http://x/'\nclick ocr@'Pay'[size=2]\n", "unknown option [size]", 3);
        assertParseError("open chrome\nclick ocr@'/x*/'\n", "matches empty text", 2);
        assertParseError("open chrome\nclick image@'a b.png' [threshold=0.8]\n", "write the options right after the locator, with no space", 2);
        assertParseError("open chrome\nclick image@[threshold=0.8]\n", "empty image path", 2);
    }

    private void assertParseError(String sel, String part, int line) {
        Command.GatfSelCodeParseError e = assertThrows(Command.GatfSelCodeParseError.class, () -> read(sel));
        List<Command.GatfSelCodeParseError> all = e.multiple.isEmpty() ? java.util.Collections.singletonList(e) : e.multiple;
        StringBuilder seen = new StringBuilder();
        for (Command.GatfSelCodeParseError x : all) {
            Object[] d = x.getDetails();
            seen.append(java.util.Arrays.toString(d)).append('\n');
            if (String.valueOf(d[3]).contains(part) && String.valueOf(d[1]).equals(String.valueOf(line))) return;
        }
        throw new AssertionError("no parse error '" + part + "' at line " + line + " in:\n" + seen);
    }

    @Test
    void runtimeVariablesAreCheckedWhenTheyResolve() throws Exception {
        String java = read("open chrome\nclick image@'${btn}'[threshold=${t}]\n").javacode();
        assertTrue(java.contains("${btn}"), java);
    }
}
