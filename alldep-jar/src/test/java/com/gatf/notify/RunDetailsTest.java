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
package com.gatf.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ198: failed tests, profile and attachments from the run's CI results. */
class RunDetailsTest {

    @TempDir
    Path out;

    @Test
    void readsFailedTestsAndProfileFromFreshResults() throws Exception {
        long since = System.currentTimeMillis();
        Files.writeString(out.resolve("gatf-results.json"), "{\"summary\":{\"env\":\"qa\"},\"tests\":["
                + "{\"suite\":\"a.sel\",\"name\":\"n1\",\"title\":\"login\",\"status\":\"failed\",\"error\":\"no element\"},"
                + "{\"suite\":\"\",\"name\":\"n2\",\"title\":\"\",\"status\":\"failed\",\"error\":null},"
                + "{\"suite\":\"a.sel\",\"name\":\"n3\",\"title\":\"ok\",\"status\":\"passed\",\"error\":null},"
                + "{\"suite\":\"a.sel\",\"name\":\"n4\",\"title\":\"flaky\",\"status\":\"flaky\",\"error\":null}]}");
        Files.writeString(out.resolve("gatf-junit.xml"), "<testsuites/>");
        RunDetails d = RunDetails.fromOutDir(out.toFile(), since, null);
        assertThat(d.failedTests).extracting(f -> f.name).containsExactly("a.sel › login", "");
        assertThat(d.failedTests.get(0).error).isEqualTo("no element");
        assertThat(d.failedTests.get(1).error).isNull();
        assertThat(d.profile).isEqualTo("qa");
        assertThat(d.attachments).extracting(File::getName).containsExactly("gatf-results.json", "gatf-junit.xml");
        assertThat(RunDetails.fromOutDir(out.toFile(), since, "prod").profile).isEqualTo("prod");
    }

    /**
     * Δ240f: the kernel stamps files from a coarse clock that trails the wall clock by a tick; a run that started in a
     * second's first ms and wrote its results at once had a file "older" than the run (the NotifyAcceptanceTest flake).
     */
    @Test
    void aFileStampedByTheCoarseClockJustBeforeTheStartStillCounts() throws Exception {
        File json = out.resolve("gatf-results.json").toFile();
        Files.writeString(json.toPath(), "{\"tests\":[{\"status\":\"failed\",\"title\":\"now\"}]}");
        long second = (System.currentTimeMillis() / 1000L - 5) * 1000L;
        long since = second + 1;                          // the run started 1 ms into a second
        assertThat(json.setLastModified(second - 4)).isTrue();   // the file clock still said the previous second
        assertThat(RunDetails.fresh(json, since)).isTrue();
        assertThat(RunDetails.fromOutDir(out.toFile(), since, null).attachments).extracting(File::getName).containsExactly("gatf-results.json");
        // the slack is bounded: 100 ms before the run's second, never more
        assertThat(json.setLastModified(second - RunDetails.MTIME_SLACK_MS)).isTrue();
        assertThat(RunDetails.fresh(json, since)).isTrue();
        assertThat(RunDetails.fresh(json, second + 999)).isTrue();
        assertThat(json.setLastModified(second - RunDetails.MTIME_SLACK_MS - 1)).isTrue();
        assertThat(RunDetails.fresh(json, since)).isFalse();
        assertThat(json.setLastModified(second - 2000)).isTrue();
        assertThat(RunDetails.fresh(json, since)).isFalse();
        assertThat(RunDetails.fresh(json, since + 999)).isFalse();
    }

    @Test
    void staleUnreadableOrHugeFilesGiveNothing() throws Exception {
        File json = out.resolve("gatf-results.json").toFile();
        Files.writeString(json.toPath(), "{\"tests\":[{\"status\":\"failed\",\"title\":\"old\"}]}");
        json.setLastModified(System.currentTimeMillis() - 60_000);
        assertThat(RunDetails.fromOutDir(out.toFile(), System.currentTimeMillis() - 1000, null).failedTests).isEmpty();
        Files.writeString(json.toPath(), "{not json");
        RunDetails d = RunDetails.fromOutDir(out.toFile(), 0, null);
        assertThat(d.failedTests).isEmpty();
        assertThat(d.profile).isNull();
        Files.write(json.toPath(), new byte[(int) (RunDetails.MAX_FILE_BYTES + 1)]);
        assertThat(RunDetails.fromOutDir(out.toFile(), 0, null).attachments).isEmpty();
        assertThat(RunDetails.fromOutDir(null, 0, " ").profile).isNull();
        assertThat(RunDetails.fromOutDir(out.resolve("missing").toFile(), 0, null).failedTests).isEmpty();
    }
}
