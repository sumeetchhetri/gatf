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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.report.ReportHandler;

/** Δ244e: the 6.0 CI failures that depended on the machine (file listing order) or on earlier tests (registered runs). */
class Delta244eCiFixesTest {

    @TempDir Path dir;

    @Test
    void anApiRunRowIsTheSuiteIndexWhateverTheListingOrder() throws Exception {
        File index = new File("index.html"), ta = new File("index-ta.html"), lrun = new File("LRun-index.html"), page = new File("a.html");
        for (List<File> order : List.of(Arrays.asList(ta, index), Arrays.asList(index, ta), Arrays.asList(lrun, ta, page, index))) {
            assertThat(GatfApiHandler.pickPrimaryReport(order).getName()).as("%s", order).isEqualTo("index.html");
        }
        assertThat(GatfApiHandler.pickPrimaryReport(Arrays.asList(ta, lrun)).getName()).isEqualTo("index-ta.html");
        assertThat(GatfApiHandler.pickPrimaryReport(Arrays.asList(new File("b.html"), page)).getName()).isEqualTo("a.html");
        assertThat(GatfApiHandler.pickPrimaryReport(Arrays.asList(new File("Run-1-selenium-index.html"), new File("selenium-index.html")))
                .getName()).isEqualTo("selenium-index.html");

        // the /api/reports row: an API run folder with both reports is typed API and points at index.data.json
        Path run = Files.createDirectories(dir.resolve("out/1700000000001"));
        Files.writeString(run.resolve("index-ta.html"), "<html/>");
        Files.writeString(run.resolve("index-ta.data.json"), "{\"type\":\"ta-report\"}");
        Files.writeString(run.resolve("index.html"), "<html/>");
        Files.writeString(run.resolve("index.data.json"), "{\"type\":\"api-report\"}");
        List<Map<String, Object>> reports = new ArrayList<Map<String, Object>>();
        GatfApiHandler.collectReports(dir.resolve("out").toFile(), dir.resolve("out").toFile(), reports, 0);
        assertThat(reports).hasSize(1);
        assertThat(String.valueOf(reports.get(0).get("dataUrl"))).endsWith("/1700000000001/index.data.json");
        assertThat(reports.get(0).get("type")).isEqualTo("API");
    }

    @Test
    void initCreatesAMissingOutFolderWhileAnotherRunIsRegistered() throws Exception {
        ReportHandler.pushPath(1L, 0, "1", "api");   // as an earlier run in the same JVM (server or test) leaves it
        try {
            Files.writeString(dir.resolve("gatf-config.xml"), "<gatf-execute-config/>", StandardCharsets.UTF_8);
            GatfExecutorConfig config = new GatfExecutorConfig();
            config.setTestCasesBasePath(dir.toString());
            config.setTestCaseDir("tests");
            config.setOutFilesBasePath(dir.toString());
            config.setOutFilesDir("out");
            Files.createDirectories(dir.resolve("tests"));
            AcceptanceTestContext ctx = new AcceptanceTestContext();
            ctx.setGatfExecutorConfig(config);
            ctx.validateAndInit(true);   // was: "Testcase out file directory not found..." (NPE on the missing folder's listing)
            assertThat(dir.resolve("out")).isDirectory();
        } finally {
            ReportHandler.clearPaths();
        }
    }
}
