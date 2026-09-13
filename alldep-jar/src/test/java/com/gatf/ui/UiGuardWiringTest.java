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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * Δ188: execute() blocks forever, so the real server start cannot run in a unit test. This pins the wiring that
 * UiGuardIT relies on: the policy is configured, and guardAll runs after the last addHttpHandler and before start().
 */
class UiGuardWiringTest {

    static String src(String rel) throws Exception {
        Path p = Paths.get("src/main/java/com/gatf/ui", rel);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    void executeGuardsEveryHandlerBeforeStart() throws Exception {
        String s = src("GatfConfigToolUtil.java");
        int exec = s.indexOf("public void execute()");
        int end = s.indexOf("protected static void createServerApiAndIssueTrackingApiFilesIfNotExists", exec);
        assertThat(exec).isPositive();
        String body = s.substring(exec, end > exec ? end : s.length());
        int guard = body.indexOf("UiGuard.guardAll(server.getServerConfiguration())");
        int start = body.indexOf("server.start()");
        int lastAdd = body.lastIndexOf("addHttpHandler(");
        assertThat(guard).as("guardAll is called in execute()").isPositive();
        assertThat(guard).as("guardAll runs before start()").isLessThan(start);
        assertThat(guard).as("guardAll runs after the last addHttpHandler").isGreaterThan(lastAdd);
        assertThat(body).contains("configureUiSecurity(ipAddress, port, authSrc==null)");
    }

    @Test
    void noWildcardCorsLeftInTheServer() throws Exception {
        for (String f : new String[] {"GatfConfigToolUtil.java", "GatfApiHandler.java", "GatfReportsHandler.java", "GatfImportHandler.java",
                "GatfCrawlHandler.java", "GatfRecordHandler.java", "GatfTestCaseFilesHandler.java", "GatfMiscHandler.java"}) {
            assertThat(src(f)).as(f).doesNotContain("\"Access-Control-Allow-Origin\", \"*\"");
        }
        String atc = new String(Files.readAllBytes(Paths.get("src/main/java/com/gatf/executor/core/AcceptanceTestContext.java")), StandardCharsets.UTF_8);
        assertThat(atc).doesNotContain("\"Access-Control-Allow-Origin\", \"*\"");
    }
}
