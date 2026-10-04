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
package com.gatf.executor.matrix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.executor.env.EnvProfiles;
import com.gatf.selenium.SeleniumDriverConfig;

/** Δ175: the child side: browser, data and out dir of one matrix row. */
class MatrixRowOverlayTest {

    @TempDir
    File tmp;

    @AfterEach
    void clear() {
        System.clearProperty(MatrixRowOverlay.PROPERTY);
        MatrixRowOverlay.reset();
        EnvProfiles.reset();
    }

    private static SeleniumDriverConfig driver(String name) {
        SeleniumDriverConfig d = new SeleniumDriverConfig();
        d.setName(name);
        d.setDriverName("webdriver." + name + ".driver");
        return d;
    }

    private static GatfExecutorConfig config() {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setSeleniumExecutor(true);
        c.setSeleniumDriverConfigs(new SeleniumDriverConfig[] { driver("chrome"), driver("firefox") });
        c.setOutFilesBasePath("/somewhere");
        c.setOutFilesDir("out");
        return c;
    }

    private File rowFile(MatrixRow r) throws Exception {
        File f = new File(tmp, "row.json");
        new ObjectMapper().writeValue(f, MatrixRowOverlay.Row.toJson(r, new File(tmp, "out/matrix")));
        return f;
    }

    @Test
    void withoutThePropertyEverythingIsANoOp() {
        GatfExecutorConfig c = config();
        MatrixRowOverlay.apply(c);
        assertThat(c.getSeleniumDriverConfigs()).hasSize(2);
        assertThat(c.getOutFilesDir()).isEqualTo("out");
        GatfTestDataConfig t = new GatfTestDataConfig();
        assertThat(MatrixRowOverlay.withRowData(c, t)).isSameAs(t);
        assertThat(t.getGlobalVariables()).isNull();
        assertThat(MatrixRowOverlay.withRowData(c, null)).isNull();
        assertThat(MatrixRowOverlay.active()).isNull();
    }

    @Test
    void theRowKeepsItsBrowserItsOutDirAndItsData() throws Exception {
        Map<String, String> data = new LinkedHashMap<String, String>();
        data.put("user", "alice");
        data.put("baseUrl", "https://row.example");
        MatrixRow r = new MatrixRow(0, "staging", "FireFox", "1", data);
        System.setProperty(MatrixRowOverlay.PROPERTY, rowFile(r).getAbsolutePath());

        GatfExecutorConfig c = config();
        GatfTestDataConfig t = new GatfTestDataConfig();
        Map<String, String> g = new LinkedHashMap<String, String>();
        g.put("user", "default");
        g.put("keep", "me");
        t.setGlobalVariables(g);
        c.setGatfTestDataConfig(t);
        // through EnvProfiles.apply, as the executor calls it (no profiles declared: only the row overlay)
        EnvProfiles.apply(c);
        assertThat(c.getSeleniumDriverConfigs()).extracting(SeleniumDriverConfig::getName).containsExactly("firefox");
        assertThat(c.getOutFilesBasePath()).isEqualTo(new File(tmp, "out/matrix").getAbsolutePath());
        assertThat(c.getOutFilesDir()).isEqualTo("row-staging.FireFox.r1");
        assertThat(c.getGatfTestDataConfig().getGlobalVariables()).containsEntry("user", "alice").containsEntry("keep", "me")
                .containsEntry("baseUrl", "https://row.example").containsEntry("matrixRow", "staging.FireFox.r1")
                .containsEntry("matrixLabel", "staging/FireFox/row 1");

        // a testDataConfigFile replaces the inline data config later: the AcceptanceTestContext hook adds the row again
        GatfTestDataConfig fromFile = new GatfTestDataConfig();
        GatfTestDataConfig merged = MatrixRowOverlay.withRowData(c, fromFile);
        assertThat(merged.getGlobalVariables()).containsEntry("user", "alice");
        assertThat(c.getGatfTestDataConfig()).isSameAs(merged);
        // no data config at all: one is made
        assertThat(MatrixRowOverlay.withRowData(c, null).getGlobalVariables()).containsKey("matrixRow");
    }

    @Test
    void anUnknownBrowserFailsTheRowBeforeAnyTest() throws Exception {
        System.setProperty(MatrixRowOverlay.PROPERTY, rowFile(new MatrixRow(0, null, "safari", null, null)).getAbsolutePath());
        assertThatThrownBy(() -> MatrixRowOverlay.apply(config())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no seleniumDriverConfigs entry named 'safari'").hasMessageContaining("chrome, firefox");
    }

    @Test
    void aTamperedOrMissingRowFileIsRefused() throws Exception {
        File f = new File(tmp, "bad.json");
        Files.writeString(f.toPath(), "{\"id\":\"../../etc\",\"outBase\":\"/tmp\",\"outDir\":\"row-x\"}");
        System.setProperty(MatrixRowOverlay.PROPERTY, f.getAbsolutePath());
        assertThatThrownBy(MatrixRowOverlay::active).hasMessageContaining("unsafe id");
        MatrixRowOverlay.reset();
        Files.writeString(f.toPath(), "{\"id\":\"ok\",\"outBase\":\"/tmp\",\"outDir\":\"../x\"}");
        assertThatThrownBy(MatrixRowOverlay::active).hasMessageContaining("unsafe id");
        System.setProperty(MatrixRowOverlay.PROPERTY, new File(tmp, "missing.json").getAbsolutePath());
        assertThatThrownBy(MatrixRowOverlay::active).hasMessageContaining("not readable");
    }
}
