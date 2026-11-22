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
package com.gatf.executor.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ240c: config lookup and base-path anchoring for CLI runs. */
class ConfigPathsTest {

    @TempDir Path tmp;

    @Test
    void anAbsoluteConfigPathIsUsedAsIs() {
        File abs = tmp.resolve("p/cfg.json").toFile();
        assertThat(ConfigPaths.locate(abs.getPath(), "/somewhere/else")).isEqualTo(abs);
        assertThat(ConfigPaths.locate("cfg.json", tmp.toString())).isEqualTo(tmp.resolve("cfg.json").toFile());
        assertThat(ConfigPaths.locate(" cfg.json ", null)).isEqualTo(new File("cfg.json"));
    }

    @Test
    void unsetBasesDefaultToTheConfigFolder() throws Exception {
        Path proj = Files.createDirectories(tmp.resolve("proj/tests"));
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCaseDir("tests");
        assertThat(ConfigPaths.anchor(c, proj.getParent().toFile(), tmp.toFile(), null)).isNull();
        assertThat(c.getTestCasesBasePath()).isEqualTo(proj.getParent().toFile().getAbsolutePath());
        assertThat(c.getOutFilesBasePath()).isEqualTo(proj.getParent().toFile().getAbsolutePath());
    }

    @Test
    void relativeBasesResolveAgainstTheConfigFolderAndAbsoluteOnesAreKept() throws Exception {
        File dir = Files.createDirectories(tmp.resolve("proj")).toFile();
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCasesBasePath("./suite/../suite");
        c.setOutFilesBasePath(tmp.resolve("reports").toString());
        ConfigPaths.anchor(c, dir, tmp.toFile(), null);
        assertThat(c.getTestCasesBasePath()).isEqualTo(new File(dir.getAbsoluteFile(), "suite").getPath());
        assertThat(c.getOutFilesBasePath()).isEqualTo(tmp.resolve("reports").toString());
    }

    @Test
    void aTestDirOnlyUnderTheWorkingDirectoryKeepsTheWorkingDirectoryWithOneLine() throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("w"));
        Files.createDirectories(cwd.resolve("tests"));
        File cfgDir = Files.createDirectories(cwd.resolve("ci")).toFile();
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCaseDir("tests");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String note = ConfigPaths.anchor(c, cfgDir, cwd.toFile(), new PrintStream(b, true));
        assertThat(note).contains("using the working directory");
        assertThat(b.toString()).contains("tests");
        assertThat(c.getTestCasesBasePath()).isEqualTo(cwd.toFile().getAbsolutePath());
        assertThat(c.getOutFilesBasePath()).isEqualTo(cwd.toFile().getAbsolutePath());
    }

    @Test
    void theFallbackNeverAppliesWhenTheConfigFolderHasTheTestDirOrABaseIsSet() throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("w"));
        Files.createDirectories(cwd.resolve("tests"));
        Path cfgDir = Files.createDirectories(cwd.resolve("ci/tests")).getParent();
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCaseDir("tests");
        assertThat(ConfigPaths.anchor(c, cfgDir.toFile(), cwd.toFile(), null)).isNull();
        assertThat(c.getTestCasesBasePath()).isEqualTo(cfgDir.toFile().getAbsolutePath());

        GatfExecutorConfig d = new GatfExecutorConfig();
        d.setTestCaseDir("tests");
        d.setOutFilesBasePath("out-base");
        File empty = Files.createDirectories(tmp.resolve("empty")).toFile();
        assertThat(ConfigPaths.anchor(d, empty, cwd.toFile(), null)).isNull();
        assertThat(d.getTestCasesBasePath()).isEqualTo(empty.getAbsolutePath());
    }

    @Test
    void noWorkingDirectoryMeansNoFallback() throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("w2"));
        Files.createDirectories(cwd.resolve("tests"));
        File cfgDir = Files.createDirectories(cwd.resolve("ci")).toFile();
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setTestCaseDir("tests");
        assertThat(ConfigPaths.anchor(c, cfgDir, null, null)).isNull();
        assertThat(c.getTestCasesBasePath()).isEqualTo(cfgDir.getAbsolutePath());
    }

    @Test
    void nothingToAnchor() {
        assertThat(ConfigPaths.anchor(null, tmp.toFile(), tmp.toFile(), null)).isNull();
        GatfExecutorConfig c = new GatfExecutorConfig();
        assertThat(ConfigPaths.anchor(c, null, tmp.toFile(), null)).isNull();
        assertThat(c.getTestCasesBasePath()).isNull();
    }

    @Test
    void noTestMatchedIsARuntimeExceptionWithItsMessage() {
        RuntimeException e = new NoTestMatchedException("No API tests match grep \"x\"");
        assertThat(e).hasMessageContaining("grep");
    }
}
