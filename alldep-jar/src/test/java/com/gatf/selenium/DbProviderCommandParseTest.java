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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;

/** Δ184: the seleasy data-source commands parse and generate the calls the DbProvider adapters expect. */
class DbProviderCommandParseTest {

    private static String javaFor(Path proj, String script) throws Exception {
        Path tests = proj.resolve("tests");
        Files.createDirectories(tests);
        Path cfg = proj.resolve("gatf-config.xml");
        if (!Files.exists(cfg)) {
            Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), cfg);
        }
        GatfExecutorConfig config = Command.getConfig(cfg.toString(), proj.toString());
        config.setTestCasesBasePath(proj.toString());
        config.setOutFilesBasePath(proj.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        String name = "db" + Integer.toHexString(script.hashCode()) + ".sel";
        Files.write(tests.resolve(name), ("open chrome\n" + script + "\n").getBytes(StandardCharsets.UTF_8));
        return Command.read(ctx.getResourceFile(name), new ArrayList<String>(), ctx).javacode();
    }

    @Test
    void mongoLoopParsesWithFieldsThenVariables(@TempDir Path proj) throws Exception {
        String java = javaFor(proj, "#mongo mongodb orders '{\"customer\": \":customer\"}' \"id,status\" \"orderId,orderStatus\"\n{\n\texec @print(@orderId)\n}");
        // getMongoProviderTestDataMap(name, dsn, query, collection, documentFields, variables)
        assertThat(java).containsPattern("getMongoProviderTestDataMap\\(\"[^\"]+\", \"mongodb\", evaluate\\(\"\\{\\\\\"customer\\\\\": \\\\\":customer\\\\\"\\}\"\\), \"orders\", \"id,status\", \"orderId,orderStatus\"\\)");
    }

    @Test
    void mongoLoopArityAndJsonAreChecked(@TempDir Path proj) {
        assertThatThrownBy(() -> javaFor(proj, "#mongo mongodb orders '{}' \"id\"\n{\n\texec @print(@id)\n}")).isInstanceOf(Command.GatfSelCodeParseError.class);
        assertThatThrownBy(() -> javaFor(proj, "#mongo mongodb orders '{bad' \"id\" \"id\"\n{\n\texec @print(@id)\n}")).isInstanceOf(Command.GatfSelCodeParseError.class);
    }

    @Test
    void sqlLoopAndDsqKeepTheBindMarkerForRunTime(@TempDir Path proj) throws Exception {
        String java = javaFor(proj, "#sql shopdb \"select id from orders where customer = :customer\" \"id\"\n{\n\texec @print(@id)\n}\ndsq shopdb \"delete from orders where customer = :customer\"");
        assertThat(java).contains("getSQLProviderTestDataMap(").contains("evaluate(\"select id from orders where customer = :customer\")");
        assertThat(java).contains("executeQuery(\"shopdb\", evaluate(\"delete from orders where customer = :customer\"));");
    }
}
