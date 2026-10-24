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
package com.gatf.selenium.cdp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ216: Selenium's JUL warning "Unable to find CDP implementation matching NNN" is not shown in a GATF run (JUL routed
 * to log4j as GatfCli does, the shipped log4j2.properties), and -Dgatf.cdp.versionWarning=warn shows it again. Runs
 * the real CdpVersionFinder in a child JVM, since the JUL log manager is fixed once per JVM. Also checks the weekly
 * Chrome-dev workflow.
 */
class CdpVersionWarningTest {

    static final String MSG = "Unable to find CDP implementation matching";

    /** The child JVM: what a local ChromeDriver does on a Chrome with no selenium-devtools binding. */
    public static final class Child {
        public static void main(String[] a) {
            new org.openqa.selenium.devtools.CdpVersionFinder().match("153.0.7727.0");
            System.out.flush();
        }
    }

    private static String run(Path dir, String... props) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-Djava.util.logging.manager=org.apache.logging.log4j.jul.LogManager");
        cmd.add("-Dlog4j2.configurationFile=classpath:log4j2.properties");
        cmd.add("-Dgatf.log.dir=" + dir);
        for (String p : props) cmd.add(p);
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(Child.class.getName());
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().remove("JAVA_TOOL_OPTIONS");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).as(out).isZero();
        File log = dir.resolve("gatf.log").toFile();
        return out + (log.exists() ? new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8) : "");
    }

    @Test
    void theCdpVersionWarningIsOffByDefaultAndCanBeShown(@TempDir Path dir) throws Exception {
        String quiet = run(dir.resolve("a"));
        assertThat(quiet).doesNotContain(MSG);
        String shown = run(dir.resolve("b"), "-Dgatf.cdp.versionWarning=warn");
        assertThat(shown).contains(MSG + " 153");
    }

    @Test
    void theWeeklyDevChannelJobRunsBothProtocolsAndFailsVisibly() throws Exception {
        Path repo = Paths.get(System.getProperty("user.dir")).getFileName().toString().equals("alldep-jar")
                ? Paths.get(System.getProperty("user.dir")).getParent() : Paths.get(System.getProperty("user.dir"));
        String wf = new String(Files.readAllBytes(repo.resolve(".github/workflows/cdp-dev-channel.yml")), StandardCharsets.UTF_8);
        assertThat(wf).contains("schedule:").contains("- cron: '23 4 * * 1'").contains("workflow_dispatch:");
        assertThat(wf).contains("image: selenium/standalone-chrome:dev");
        assertThat(wf).contains("tools/smoke/trace-e2e.sh --protocol cdp").contains("tools/smoke/trace-e2e.sh --protocol bidi");
        assertThat(wf).contains("gh issue create").contains("exit 1");
        assertThat(wf).doesNotContainPattern("uses:\\s*actions/[\\w-]+@(main|master|v[0-4])\\b");   // pinned, Node 24 actions
        assertThat(wf).contains("permissions:\n  contents: read\n  issues: write");
    }
}
