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

/** Δ201: the seleasy {@code db seed|restore|teardown|snapshot|diff} steps parse and generate the DbSteps call. */
class DbFixtureCommandTest {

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
        String name = "dbfx" + Integer.toHexString(script.hashCode()) + ".sel";
        Files.write(tests.resolve(name), ("open chrome\n" + script + "\n").getBytes(StandardCharsets.UTF_8));
        return Command.read(ctx.getResourceFile(name), new ArrayList<String>(), ctx).javacode();
    }

    @Test
    void everyStepGeneratesOneTracedDbStepsCall(@TempDir Path proj) throws Exception {
        String java = javaFor(proj, "db seed shopdb \"fixtures/orders.json\" into orders tables orders(id), payments\n"
                + "db snapshot shopdb tables orders,payments as before\n"
                + "db diff before expect inserted orders 1, updated payments 1\n"
                + "db restore shopdb tables orders\n"
                + "db teardown \"${dsn}\"");
        assertThat(java).contains("__traceAction__(\"db\", com.gatf.db.fixture.DbSteps.run(get___cxt___(), __streamOwner__(), \"seed\", "
                + "new String[]{\"dsn\", evaluate(\"shopdb\"), \"file\", evaluate(\"fixtures/orders.json\"), \"into\", \"orders\", \"tables\", \"orders(id),payments\"}));");
        assertThat(java).contains("\"snapshot\", new String[]{\"dsn\", evaluate(\"shopdb\"), \"tables\", \"orders,payments\", \"name\", \"before\"}");
        assertThat(java).contains("\"diff\", new String[]{\"name\", \"before\", \"expect\", \"inserted orders == 1, updated payments == 1\"}");
        assertThat(java).contains("\"restore\", new String[]{\"dsn\", evaluate(\"shopdb\"), \"tables\", \"orders\"}");
        assertThat(java).contains("\"teardown\", new String[]{\"dsn\", evaluate(\"${dsn}\")}");
    }

    @Test
    void aQuoteInTheFileNameStaysInsideTheJavaLiteral(@TempDir Path proj) throws Exception {
        String java = javaFor(proj, "db seed shopdb 'odd\"name.json'");
        assertThat(java).contains("evaluate(\"odd\\\"name.json\")");
    }

    @Test
    void mistakesAreParseErrors(@TempDir Path proj) {
        assertThatThrownBy(() -> javaFor(proj, "db diff before expect added orders 1")).isInstanceOf(Command.GatfSelCodeParseError.class);
        assertThatThrownBy(() -> javaFor(proj, "db snapshot shopdb tables orders")).isInstanceOf(Command.GatfSelCodeParseError.class);
        assertThatThrownBy(() -> javaFor(proj, "db seed shopdb")).isInstanceOf(Command.GatfSelCodeParseError.class);
    }

    @Test
    void sampleCommandsParse() {
        for (String s : DbFixtureCommand.toSampleSelCmd()) {
            String t = s.trim();
            if (t.startsWith("db ") && !t.contains("{")) {
                assertThat(com.gatf.db.fixture.DbStepSpec.parse(t.substring(3)).toCmd()).as(t).isNotEmpty();
            }
        }
    }
}
