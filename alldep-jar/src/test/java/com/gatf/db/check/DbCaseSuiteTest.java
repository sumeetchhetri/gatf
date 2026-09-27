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
package com.gatf.db.check;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Δ185: {@code caseType="db"} cases in a whole API run ({@code doExecute}): loaded from a case file, kept by the suite
 * ordering (it used to drop every case without a url unless it was SOAP or gRPC), run, and counted.
 */
class DbCaseSuiteTest {

    static final String URL = "jdbc:h2:mem:dbsuite185;DB_CLOSE_DELAY=-1";

    @TempDir
    Path root;

    @Test
    void dbCasesRunInAWholeSuite() throws Exception {
        try (Connection c = DriverManager.getConnection(URL, "sa", "Suite185-pw"); Statement st = c.createStatement()) {
            st.execute("create table orders(id int primary key, status varchar(20))");
            st.execute("insert into orders values (1, 'PAID'), (2, 'NEW')");
            String abs = root.toAbsolutePath().toString();
            Path tests = Files.createDirectories(root.resolve("tests"));
            Files.createDirectories(root.resolve("out"));
            ObjectNode cfg = WorkflowContextHandler.OM.createObjectNode();
            cfg.put("baseUrl", "http://127.0.0.1:9");
            cfg.put("testCaseDir", "tests");
            cfg.put("outFilesDir", "out");
            cfg.put("enabled", true);
            cfg.put("authEnabled", false);
            cfg.put("soapAuthEnabled", false);
            cfg.put("loadTestingReportSamples", 3);
            cfg.put("loadTestingTime", 0);
            cfg.put("concurrentUserRampUpTime", 0);
            cfg.put("concurrentUserSimulationNum", 0);
            cfg.put("httpConnectionTimeout", 5000);
            cfg.put("httpRequestTimeout", 5000);
            ObjectNode data = cfg.putObject("gatfTestDataConfig");
            ObjectNode ds = ((ArrayNode) data.putArray("dataSourceList")).addObject();
            ds.put("dataSourceName", "shopdb");
            ds.put("dataSourceClass", "com.gatf.executor.dataprovider.SQLDatabaseTestDataSource");
            ds.putArray("args").add(URL).add("org.h2.Driver").add("sa").add("Suite185-pw");
            Files.writeString(root.resolve("gatf-config.json"), WorkflowContextHandler.OM.writeValueAsString(cfg));
            Files.writeString(tests.resolve("data.xml"), "<TestCases>\n"
                    + "  <TestCase caseType=\"db\">\n    <name>paid orders exist</name>\n    <dbAssertions>\n      <DbAssertion>\n"
                    + "        <dataSource>shopdb</dataSource>\n        <query>select status from orders where status = 'PAID'</query>\n"
                    + "        <rows>&gt;= 1</rows>\n      </DbAssertion>\n    </dbAssertions>\n  </TestCase>\n"
                    + "  <TestCase caseType=\"db\">\n    <name>no new orders left</name>\n    <dbAssertions>\n      <DbAssertion>\n"
                    + "        <dataSource>shopdb</dataSource>\n        <query>select id from orders where status = 'NEW'</query>\n"
                    + "        <rows>== 0</rows>\n      </DbAssertion>\n    </dbAssertions>\n  </TestCase>\n"
                    + "</TestCases>\n", StandardCharsets.UTF_8);

            GatfExecutorConfig run = WorkflowContextHandler.OM.readValue(root.resolve("gatf-config.json").toFile(), GatfExecutorConfig.class);
            run.setTestCasesBasePath(abs);
            run.setOutFilesBasePath(abs);
            assertThatThrownBy(() -> new GatfTestCaseExecutorUtil().doExecute(run, null))
                    .hasMessage("1 testcases have failed");   // "no new orders left" finds order 2

            StringBuilder all = new StringBuilder();
            try (Stream<Path> files = Files.walk(root.resolve("out"))) {
                for (Path p : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    if (p.toString().endsWith(".json") || p.toString().endsWith(".xml")) all.append(Files.readString(p, StandardCharsets.UTF_8));
                }
            }
            assertThat(all).contains("paid orders exist").contains("no new orders left").contains("expected rows == 0, got 1");
            assertThat(all.toString()).doesNotContain("Suite185-pw");
        }
    }
}
