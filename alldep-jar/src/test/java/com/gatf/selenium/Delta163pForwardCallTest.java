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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/**
 * Δ163p: a {@code @call} written before its subtest's definition is registered like any other call, so when an earlier
 * step fails and the call is never reached, the report still lists the subtest (as not run) instead of omitting it.
 */
class Delta163pForwardCallTest {

    @TempDir
    Path tmp;

    private String gen(String sel) throws Exception {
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
        return Command.read(f, new ArrayList<String>(), ctx).javacode();
    }

    private static int count(String s, String sub) {
        int n = 0;
        for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1)) n++;
        return n;
    }

    @Test
    void forwardCallIsRegisteredLikeABackwardOne() throws Exception {
        String fwd = gen("open chrome\n?? css@\"body\"\n@call \"later\"\nsubtest \"later\"\n{\n    ?? css@\"body\"\n}\n");
        assertThat(count(fwd, "addSubTest(\"later\")")).isEqualTo(1);
        String back = gen("open chrome\nsubtest \"earlier\"\n{\n    ?? css@\"body\"\n}\n?? css@\"body\"\n@call \"earlier\"\n");
        assertThat(count(back, "addSubTest(\"earlier\")")).isEqualTo(1);
    }

    @Test
    void forwardCallInsideABlockAndTwiceIsRegisteredPerCall() throws Exception {
        String code = gen("open chrome\nif ?? css@\"body\"\n{\n    @call \"s\"\n}\n@call \"s\"\nsubtest \"s\"\n{\n    ?? css@\"body\"\n}\n");
        assertThat(count(code, "addSubTest(\"s\")")).isEqualTo(2);
    }

    @Test
    void forwardCallToAFuncIsNotASubtest() throws Exception {
        String code = gen("open chrome\n@call \"f\"\nfunc \"f\"\n{\n    ?? css@\"body\"\n}\n");
        assertThat(code).doesNotContain("addSubTest(\"f\")");
    }

    @Test
    void callToAMissingSubtestStillFails() {
        assertThatThrownBy(() -> gen("open chrome\n@call \"nope\"\n")).hasMessageContaining("nope");
    }

    @Test
    void forwardCallsInElseIfAndElseAreRegistered() throws Exception {
        // verifier round: mergeIfElses moves else-if / else out of children before resolveForward runs
        String code = gen("open chrome\n? id@'a'\n{\n    click id@'a'\n}\nelse ifnot id@'b'\n{\n    @call \"s1\"\n}\n:\n{\n    @call \"s2\"\n}\n"
                + "subtest \"s1\"\n{\n    ?? css@\"body\"\n}\nsubtest \"s2\"\n{\n    ?? css@\"body\"\n}\n");
        assertThat(count(code, "addSubTest(\"s1\")")).isEqualTo(1);
        assertThat(count(code, "addSubTest(\"s2\")")).isEqualTo(1);
    }

    @Test
    void aSessionBoundCallRegistersOnlyInItsSession() throws Exception {
        // verifier round: registering everywhere and dropping the placeholder in every session once it ran hid an
        // unbound subtest that a later session never reached; session-bound calls now register where they can run
        String code = gen("open chrome\nopen chrome s2\n@call \"a\"\n@call \"u\"\nsubtest \"a\" s2\n{\n    ?? css@\"body\"\n}\nsubtest \"u\"\n{\n    ?? css@\"body\"\n}\n");
        assertThat(code).contains("addSubTest(\"a\", \"s2\", -1);").contains("addSubTest(\"u\");");
        assertThat(code).contains("matchesSessionId(\"s2\", -1)");
    }
}
