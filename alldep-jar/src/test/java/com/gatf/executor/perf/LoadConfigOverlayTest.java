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
package com.gatf.executor.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.GatfExecutorConfig;

/** Δ168 (Δ144): a flow load test's load settings, applied to one run only. */
class LoadConfigOverlayTest {

    @TempDir
    File tmp;

    private File write(String name, String s) throws Exception {
        File f = new File(tmp, name);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    static final String OK = "{\"loadTestingEnabled\":true,\"concurrentUserSimulationNum\":7,\"loadTestingTime\":40000,\"concurrentUserRampUpTime\":0}";

    @Test
    void onlyLoadKeysWithSaneValues() throws Exception {
        Map<String, Object> m = LoadConfigOverlay.parse(OK, "f");
        assertEquals(Boolean.TRUE, m.get("loadTestingEnabled"));
        assertEquals(7L, m.get("concurrentUserSimulationNum"));
        assertTrue(err("{\"baseUrl\":\"http://evil\"}").contains("'baseUrl' is not a load setting"));
        assertTrue(err("[1]").contains("expected a JSON object"));
        assertTrue(err("{").contains("not JSON"));
        assertTrue(err("{\"loadTestingEnabled\":\"yes\"}").contains("true or false"));
        assertTrue(err("{\"concurrentUserSimulationNum\":0}").contains("1..100000"));
        assertTrue(err("{\"concurrentUserSimulationNum\":1.5}").contains("whole number"));
        assertTrue(err("{\"loadTestingReportSamples\":101}").contains("1..100"));
        assertTrue(err("{\"concurrentUserRampUpTime\":-1}").contains("0.."));
        assertEquals(0, LoadConfigOverlay.parse("{}", "f").size());
    }

    private static String err(String json) {
        return assertThrows(IllegalArgumentException.class, () -> LoadConfigOverlay.parse(json, "f")).getMessage();
    }

    @Test
    void applyChangesTheRunsConfigObjectAndFillsUnboxedDefaults() throws Exception {
        GatfExecutorConfig c = new GatfExecutorConfig();
        LoadConfigOverlay.apply(LoadConfigOverlay.parse(OK, "f"), c);
        assertTrue(c.isLoadTestingEnabled());
        assertEquals(7, c.getConcurrentUserSimulationNum());
        assertEquals(40000L, c.getLoadTestingTime());
        assertEquals(0L, c.getConcurrentUserRampUpTime());
        assertEquals(3, c.getLoadTestingReportSamples());
        assertTrue(c.getRepeatSuiteExecutionNum() != null);
    }

    @Test
    void theSidecarOfAOneFileSelectionAppliesAndNothingElseDoes() throws Exception {
        File dir = new File(tmp, "tests");
        write("tests/flow-load.users.xml", "<TestCases/>");
        write("tests/flow-load.users.loadconfig", OK);
        write("tests/other.xml", "<TestCases/>");
        assertEquals(new File(dir, "flow-load.users.loadconfig").getAbsoluteFile(), LoadConfigOverlay.sidecarFor(new File(dir, "flow-load.users.xml")));

        GatfExecutorConfig c = new GatfExecutorConfig();
        assertNull(LoadConfigOverlay.apply(c, null, dir));                                   // run everything
        assertNull(LoadConfigOverlay.apply(c, Arrays.asList("flow-load.users.xml", "other.xml"), dir));
        assertNull(LoadConfigOverlay.apply(c, Collections.singletonList("other.xml"), dir));
        assertEquals(Arrays.asList("other.xml"), LoadConfigOverlay.applyForRun(c, Arrays.asList("other.xml"), dir));
        assertFalse(c.isLoadTestingEnabled());
        LoadConfigOverlay.Applied a = LoadConfigOverlay.apply(c, Collections.singletonList("flow-load.users.xml"), dir);
        assertEquals(Collections.singletonList("flow-load.users.xml"), a.files);
        String note = a.note;
        assertTrue(note.contains("flow-load.users.loadconfig applied to this run only"), note);
        assertTrue(c.isLoadTestingEnabled());
        assertEquals(7, c.getConcurrentUserSimulationNum());

        write("tests/bad.xml", "<TestCases/>");
        write("tests/bad.loadconfig", "{\"outFilesDir\":\"/\"}");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> LoadConfigOverlay.apply(new GatfExecutorConfig(), Collections.singletonList("bad.xml"), dir)).getMessage()
                .contains("'outFilesDir' is not a load setting"));
    }

    @Test
    void theCliFlagIsValidatedThenAppliedOnce() throws Exception {
        write("u.loadconfig", OK);
        LoadConfigOverlay.useForRun(null, tmp);   // no flag: nothing pending
        assertNull(LoadConfigOverlay.apply(new GatfExecutorConfig(), null, null));
        LoadConfigOverlay.useForRun("u.loadconfig", tmp);
        GatfExecutorConfig c = new GatfExecutorConfig();
        LoadConfigOverlay.Applied a = LoadConfigOverlay.apply(c, null, null);   // no test dir: the whole run
        assertNull(a.files);
        assertEquals(7, c.getConcurrentUserSimulationNum());
        assertNull(LoadConfigOverlay.apply(new GatfExecutorConfig(), null, null));   // consumed
        assertTrue(assertThrows(IllegalArgumentException.class, () -> LoadConfigOverlay.useForRun(" ", tmp)).getMessage().contains("needs a file"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> LoadConfigOverlay.useForRun("missing.loadconfig", tmp))
                .getMessage().contains("does not exist"));
        assertNull(LoadConfigOverlay.apply(new GatfExecutorConfig(), null, null));   // a refused flag leaves nothing pending
        // the parser accepts it (and shows it in the help)
        com.gatf.generator.core.TestCommandArgs t = com.gatf.generator.core.TestCommandArgs.parse(new String[] { "--load-config=u.loadconfig", "cfg.xml" }, tmp);
        assertEquals("u.loadconfig", t.loadConfig);
        assertTrue(com.gatf.generator.core.TestCommandArgs.USAGE.contains("[--load-config file]"));
    }

    @Test
    void aSidecarOutsideTheTestDirIsIgnoredAndUiSuitesAreNotNarrowed() throws Exception {
        File dir = new File(tmp, "tests");
        write("tests/a.xml", "<TestCases/>");
        write("outside/x.xml", "<TestCases/>");
        write("outside/x.loadconfig", OK);
        assertNull(LoadConfigOverlay.apply(new GatfExecutorConfig(), Collections.singletonList("../outside/x.xml"), dir));
        File lc = write("tests/f.users.loadconfig", OK);
        write("tests/f.users.xml", "<TestCases/>");
        LoadConfigOverlay.useForRun(lc.getAbsolutePath(), null);
        GatfExecutorConfig ui = new GatfExecutorConfig();
        ui.setSeleniumExecutor(true);
        assertNull(LoadConfigOverlay.applyForRun(ui, null, dir));
        assertTrue(ui.isLoadTestingEnabled());
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCasesBasePath(tmp.getAbsolutePath());
        c.setTestCaseDir("tests");
        assertEquals(dir.getAbsoluteFile(), LoadConfigOverlay.testCaseDir(c).getAbsoluteFile());
        c.setTestCaseDir(null);
        assertNull(LoadConfigOverlay.testCaseDir(c));
    }

    @Test
    void theCliFlagRunsOnlyItsCompanionFileInsideTheTestDir() throws Exception {
        File dir = new File(tmp, "tests");
        write("tests/load/flow-load.xml", "<TestCases/>");
        write("tests/load/flow-load.users.xml", "<TestCases/>");
        File lc = write("tests/load/flow-load.users.loadconfig", OK);
        LoadConfigOverlay.useForRun(lc.getAbsolutePath(), null);
        List<String> sel = LoadConfigOverlay.applyForRun(new GatfExecutorConfig(), null, dir);
        assertEquals(Collections.singletonList("load" + File.separator + "flow-load.users.xml"), sel);
        // an explicit selection is kept
        LoadConfigOverlay.useForRun(lc.getAbsolutePath(), null);
        assertEquals(Collections.singletonList("x.xml"), LoadConfigOverlay.applyForRun(new GatfExecutorConfig(), Collections.singletonList("x.xml"), dir));
        // outside the test dir, or no companion: the whole run
        File out = write("elsewhere/u.loadconfig", OK);
        LoadConfigOverlay.useForRun(out.getAbsolutePath(), null);
        assertNull(LoadConfigOverlay.applyForRun(new GatfExecutorConfig(), null, dir));
        assertNull(LoadConfigOverlay.companionIn(lc, null));
    }
}
