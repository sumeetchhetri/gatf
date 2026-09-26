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
package com.gatf.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ197: the schedules file (strict binding, validation) and the opt-in service start. */
class ScheduleServiceTest {

    static File write(Path root, String json) throws Exception {
        Path f = root.resolve(ScheduleService.FILE);
        Files.write(f, json.getBytes(StandardCharsets.UTF_8));
        return f.toFile();
    }

    @Test
    void validFileBinds(@TempDir Path root) throws Exception {
        File f = write(root, "{\"historyKeep\": 20, \"schedules\": [{\"id\": \"nightly-api\", \"cron\": \"0 2 * * *\", \"timezone\": \"Asia/Kolkata\","
                + "\"config\": \"gatf-config.xml\", \"files\": [\"smoke.xml\"], \"tag\": \"smoke\", \"overlap\": \"QUEUE\","
                + "\"triggers\": {\"webhook\": {\"secret\": \"env:GATF_HOOK_SECRET\", \"github\": true},"
                + "\"fileDrop\": {\"dir\": \"drops\", \"glob\": \"*.ready\"}, \"gitRef\": {\"repo\": \"https://github.com/acme/app.git\", \"ref\": \"main\"}}}]}");
        ScheduleService.SchedulesFile sf = ScheduleService.read(f);
        assertThat(sf.historyKeep).isEqualTo(20);
        ScheduleSpec s = sf.schedules.get(0);
        assertThat(s.overlap).isEqualTo(ScheduleSpec.OverlapPolicy.QUEUE);
        assertThat(s.triggers.webhook.github).isTrue();
        assertThat(s.triggers.gitRef.pollSeconds).isEqualTo(60);
        assertThat(s.triggerKinds()).containsExactly("cron", "webhook", "fileDrop", "gitRef");
    }

    /** The example on the how-to page must load as is. */
    @Test
    void docsExampleIsAValidSchedulesFile(@TempDir Path root) throws Exception {
        Path page = null;
        for (Path base = Path.of("").toAbsolutePath(); base != null && page == null; base = base.getParent()) {
            Path p = base.resolve("docs/how-to/schedules-and-triggers.md");
            if (Files.isRegularFile(p)) page = p;
        }
        assertThat(page).as("docs/how-to/schedules-and-triggers.md").isNotNull();
        String md = new String(Files.readAllBytes(page), StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("```json title=\"gatf-schedules.json\"\\n([\\s\\S]*?)```").matcher(md);
        assertThat(m.find()).isTrue();
        ScheduleService.SchedulesFile sf = ScheduleService.read(write(root, m.group(1)));
        assertThat(sf.schedules).extracting(s -> s.id).containsExactly("nightly-api", "deploy-smoke");
    }

    @Test
    void everyProblemIsReported(@TempDir Path root) throws Exception {
        File f = write(root, "{\"schedules\": [{\"id\": \"a\", \"cron\": \"0 25 * * *\", \"timezone\": \"Mars/Base\"},"
                + "{\"id\": \"a\", \"triggers\": {\"webhook\": {\"secret\": \"hunter2hunter2hunter2\"}}},"
                + "{\"id\": \"-bad id\", \"pluginType\": \"generator\"}, {\"id\": \"g\", \"triggers\": {\"gitRef\": {\"repo\": \"--upload-pack=x\", \"pollSeconds\": 1}}}]}");
        assertThatThrownBy(() -> ScheduleService.read(f)).hasMessageContaining("hour").hasMessageContaining("unknown timezone")
                .hasMessageContaining("duplicate schedule id").hasMessageContaining("never the secret itself")
                .hasMessageContaining("id must match").hasMessageContaining("pluginType").hasMessageContaining("needs a cron expression")
                .hasMessageContaining("must not start with -").hasMessageContaining("pollSeconds must be at least 10")
                .hasMessageNotContaining("hunter2");
    }

    @Test
    void unknownPropertiesAreRefused(@TempDir Path root) throws Exception {
        File f = write(root, "{\"schedules\": [{\"id\": \"a\", \"crom\": \"@daily\"}]}");
        assertThatThrownBy(() -> ScheduleService.read(f)).hasMessageContaining("crom");
    }

    @Test
    void noFileMeansDisabledAndABadFileCarriesItsError(@TempDir Path root) throws Exception {
        List<String> log = new ArrayList<>();
        ScheduleService none = ScheduleService.start(root.toFile(), (s, r) -> RunLauncher.Outcome.passed(), log::add);
        assertThat(none.enabled()).isFalse();
        assertThat(none.loadError()).isNull();
        assertThat(log).isEmpty();
        write(root, "{\"schedules\": [{\"id\": \"a\"}]}");
        ScheduleService bad = ScheduleService.start(root.toFile(), (s, r) -> RunLauncher.Outcome.passed(), log::add);
        assertThat(bad.enabled()).isFalse();
        assertThat(bad.loadError()).contains("needs a cron expression");
        assertThat(log).anyMatch(l -> l.contains("not started"));
    }

    @Test
    void validFileStartsAndRunsANowFire(@TempDir Path root) throws Exception {
        write(root, "{\"schedules\": [{\"id\": \"a\", \"cron\": \"@yearly\"}]}");
        List<String> ran = new java.util.concurrent.CopyOnWriteArrayList<>();
        ScheduleService svc = ScheduleService.start(root.toFile(), (s, r) -> {
            ran.add(s.id);
            return RunLauncher.Outcome.passed();
        }, l -> {});
        try {
            assertThat(svc.enabled()).isTrue();
            svc.scheduler().fire("a", RunRecord.Trigger.MANUAL, "test");
            long until = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < until && svc.scheduler().history().list("a", 1).get(0).status != RunRecord.Status.PASSED) {
                Thread.sleep(20);
            }
            assertThat(ran).containsExactly("a");
            assertThat(root.resolve(ScheduleService.HISTORY_FILE)).exists();
        } finally {
            svc.stop();
        }
    }
}
