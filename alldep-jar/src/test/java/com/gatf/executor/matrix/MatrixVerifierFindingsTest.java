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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.log.ReportMerger;
import com.gatf.selenium.SeleniumDriverConfig;

/** Δ175: regressions for the blind verifier's round-1 findings (M1–M4, minor 1–7). */
class MatrixVerifierFindingsTest {

    @TempDir
    File tmp;

    private static final ObjectMapper OM = new ObjectMapper();

    private GatfExecutorConfig config(String outDir) {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setSeleniumExecutor(true);
        SeleniumDriverConfig ch = new SeleniumDriverConfig(), ff = new SeleniumDriverConfig();
        ch.setName("chrome");
        ff.setName("firefox");
        c.setSeleniumDriverConfigs(new SeleniumDriverConfig[] { ch, ff });
        c.setOutFilesBasePath(tmp.getAbsolutePath());
        c.setOutFilesDir(outDir);
        return c;
    }

    private static PrintStream sink(ByteArrayOutputStream b) {
        return new PrintStream(b, true, StandardCharsets.UTF_8);
    }

    /** M1: an empty shard clears the previous run and writes an empty merged report. */
    @Test
    void anEmptyShardReplacesStaleResultsWithAnEmptyReport() throws Exception {
        MatrixRunnerTest.FakeChild c = new MatrixRunnerTest.FakeChild();
        c.crash = "none";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        MatrixRunner.run(config("out"), "browsers=chrome", null, null, new String[0], tmp, sink(b), sink(b), c);
        assertThat(OM.readTree(new File(tmp, "out/gatf-results.json")).path("tests")).hasSize(2);
        String spec = "browsers=chrome";
        String empty = MatrixSpec.shard(MatrixSpec.parse(spec, tmp, tmp, null).expand(), new com.gatf.executor.core.ShardSplitter(1, 2)).isEmpty() ? "1/2" : "2/2";
        MatrixRunner.Outcome o = MatrixRunner.run(config("out"), spec, empty, null, new String[0], tmp, sink(b), sink(b), c);
        assertThat(o.exitCode).isZero();
        JsonNode res = OM.readTree(new File(tmp, "out/gatf-results.json"));
        assertThat(res.path("tests")).isEmpty();
        assertThat(res.path("summary").path("shard").asText()).isEqualTo(empty);
        assertThat(new File(tmp, "out/matrix").list()).isEmpty();
        assertThat(new File(tmp, "out/gatf-junit.xml")).doesNotExist();
    }

    /** M2 + M4: a normal merge with its inputs inside the destination still copies them, and keeps no suite properties. */
    @Test
    void normalMergesAreUnchanged() throws Exception {
        for (String n : new String[] { "a", "b" }) {
            File d = new File(tmp, "reports/" + n);
            d.mkdirs();
            Files.writeString(new File(d, "gatf-results.json").toPath(), "{\"summary\":{\"total\":1,\"env\":\"" + (n.equals("a") ? "dev" : "prod") + "\"},"
                    + "\"tests\":[{\"suite\":\"s\",\"title\":\"t" + n + "\",\"status\":\"passed\"}]}");
            Files.writeString(new File(d, "gatf-junit.xml").toPath(), "<testsuites><testsuite name=\"s\"><properties><property name=\"gatf.env\" value=\""
                    + (n.equals("a") ? "dev" : "prod") + "\"/></properties><testcase name=\"t" + n + "\" classname=\"s\"/></testsuite></testsuites>");
        }
        ReportMerger.merge(List.of(new File(tmp, "reports/a"), new File(tmp, "reports/b")), new File(tmp, "reports"));
        assertThat(new File(tmp, "reports/shard-a")).isDirectory();
        assertThat(new File(tmp, "reports/shard-b")).isDirectory();
        JsonNode res = OM.readTree(new File(tmp, "reports/gatf-results.json"));
        assertThat(res.path("tests").get(0).path("shard").asText()).isEqualTo("shard-a");
        String junit = Files.readString(new File(tmp, "reports/gatf-junit.xml").toPath());
        assertThat(junit).doesNotContain("gatf.env").containsPattern("<testsuite[^>]*tests=\"2\"");
    }

    /** M3: a provider axis at the docs reader's cap is refused, not silently cut. */
    @Test
    void aProviderAtTheReadCapIsRefused() {
        List<Map<String, String>> rows = new ArrayList<Map<String, String>>();
        for (int i = 0; i < com.gatf.docs.DataRows.MAX_ROWS; i++) rows.add(Map.of("u", "u" + i));
        assertThatThrownBy(() -> MatrixSpec.parse("{\"maxRows\":1000,\"data\":{\"provider\":\"big\"}}", tmp, tmp, n -> rows))
                .hasMessageContaining("use data.file");
    }

    /** Minor 1: a data column can't hide matrixRow / matrixLabel. */
    @Test
    void dataColumnsDontShadowTheMatrixVariables() {
        Map<String, String> d = new LinkedHashMap<String, String>();
        d.put("matrixRow", "evil");
        d.put("matrixLabel", "evil");
        MatrixRow r = new MatrixRow(0, null, "chrome", "1", d);
        MatrixRowOverlay.Row row = new MatrixRowOverlay.Row();
        row.id = r.id;
        row.label = r.label;
        row.data.putAll(r.data);
        GatfTestDataConfig t = MatrixRowOverlay.withRowData(null, null, row);
        assertThat(t.getGlobalVariables()).containsEntry("matrixRow", "chrome.r1").containsEntry("matrixLabel", "chrome/row 1");
    }

    /** Minor 3: idColumn values "2" and "r2" are different rows. */
    @Test
    void idColumnValuesThatLookLikeRowNumbersDontClash() {
        MatrixSpec m = MatrixSpec.parse("{\"idColumn\":\"k\",\"data\":{\"rows\":[{\"k\":\"2\"},{\"k\":\"r2\"}]}}", tmp, tmp, null);
        assertThat(m.expand()).extracting(x -> x.id).containsExactly("2", "r2");
    }

    /** Minor 4: control characters never reach the console or break the JUnit tagging. */
    @Test
    void controlCharactersInAKeyAreDefused() throws Exception {
        MatrixRow r = new MatrixRow(0, null, null, "a\u0007b\u001b[31m", null, false);
        assertThat(r.label).doesNotContain("\u0007").doesNotContain("\u001b");
        File d = new File(tmp, r.dirName());
        d.mkdirs();
        Files.writeString(new File(d, "gatf-results.json").toPath(), "{\"summary\":{},\"tests\":[]}");
        Files.writeString(new File(d, "gatf-junit.xml").toPath(), "<testsuites><testsuite name=\"s\"><testcase name=\"t\" classname=\"s\"/></testsuite></testsuites>");
        MatrixResults.tag(d, r, 0, 1);
        assertThat(Files.readString(new File(d, "gatf-junit.xml").toPath())).contains("gatf.matrix.row").contains("[row a?b?[31m] s");
    }

    /** Minor 5: JUnit but no JSON: both files say the row failed. */
    @Test
    void junitWithoutJsonIsReplacedSoTheReportsAgree() throws Exception {
        MatrixRow r = new MatrixRow(0, null, "chrome", null, null);
        File d = new File(tmp, r.dirName());
        d.mkdirs();
        Files.writeString(new File(d, "gatf-junit.xml").toPath(), "<testsuites failures=\"0\"><testsuite name=\"s\" failures=\"0\"><testcase name=\"t\" classname=\"s\"/></testsuite></testsuites>");
        assertThat(MatrixResults.tag(d, r, 1, 5)).isFalse();
        assertThat(Files.readString(new File(d, "gatf-junit.xml").toPath())).contains("failures=\"1\"").contains("wrote no results");
        assertThat(OM.readTree(new File(d, "gatf-results.json")).path("summary").path("failed").asInt()).isEqualTo(1);
    }

    /** Minor 6: the timeout key is read and checked. */
    @Test
    void rowTimeoutIsParsedAndBounded() {
        assertThat(MatrixSpec.parse("{\"browsers\":[\"c\"],\"rowTimeoutMinutes\":30}", tmp, tmp, null).rowTimeoutMinutes).isEqualTo(30);
        assertThat(MatrixSpec.parse("browsers=c", tmp, tmp, null).rowTimeoutMinutes).isZero();
        assertThatThrownBy(() -> MatrixSpec.parse("{\"browsers\":[\"c\"],\"rowTimeoutMinutes\":-1}", tmp, tmp, null)).hasMessageContaining("0..1440");
    }

    /** Minor 7: option values are consumed as TestCommandArgs reads them, even when they look like flags. */
    @Test
    void childArgsKeepOptionValuesThatLookLikeFlags() {
        MatrixRow r = new MatrixRow(0, null, "chrome", null, null);
        assertThat(MatrixRunner.childArgs(new String[] { "--grep", "--shard", "--tag", "smoke", "--shard", "1/2" }, r))
                .containsExactly("--grep", "--shard", "--tag", "smoke", "--reporter", "junit,json");
        assertThat(MatrixRunner.childArgs(new String[] { "--focus", "--matrix", "--env", "dev" }, r))
                .containsExactly("--focus", "--matrix", "--env", "dev", "--reporter", "junit,json");
    }

    /** Round 2: an XML-invalid or bidi character in a key never breaks the merged report. */
    @Test
    void xmlInvalidCharactersInAKeyKeepTheMergedReport() throws Exception {
        MatrixRunnerTest.FakeChild c = new MatrixRunnerTest.FakeChild();
        c.crash = "none";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        MatrixRunner.Outcome o = MatrixRunner.run(config("outx"), "{\"idColumn\":\"k\",\"browsers\":[\"chrome\"],\"data\":{\"rows\":[{\"k\":\"a\\uFFFEb\"},{\"k\":\"c\\u202Ed\"},{\"k\":\"e\\uD800f\"}]}}",
                null, null, new String[0], tmp, sink(b), sink(b), c);
        assertThat(o.exitCode).isZero();
        assertThat(o.rows).extracting(r -> r.label).containsExactly("chrome/row a?b", "chrome/row c?d", "chrome/row e?f");
        String junit = Files.readString(new File(tmp, "outx/gatf-junit.xml").toPath());
        assertThat(junit).contains("[chrome/row a?b]").contains("[chrome/row c?d]");
        assertThat(OM.readTree(new File(tmp, "outx/gatf-results.json")).path("tests")).hasSize(6);
    }

    /** Round 2: a corrupt row JUnit is a warning in a matrix run: the merged JSON and index are still written. */
    @Test
    void anUnmergeableRowJunitStillLeavesTheMergedJson() throws Exception {
        File out = new File(tmp, "o");
        File d = new File(out, "matrix/row-x");
        d.mkdirs();
        Files.writeString(new File(d, "gatf-results.json").toPath(), "{\"summary\":{},\"tests\":[{\"suite\":\"s\",\"title\":\"t\",\"status\":\"passed\"}]}");
        Files.writeString(new File(d, "gatf-junit.xml").toPath(), "<testsuites><testsuite name=\"s\">");
        ReportMerger.Summary s = ReportMerger.merge(List.of(d), out, null, true);
        assertThat(s.total).isEqualTo(1);
        assertThat(s.warnings).anyMatch(w -> w.contains("gatf-junit.xml not merged"));
        assertThat(new File(out, "index.data.json")).isFile();
        assertThatThrownBy(() -> ReportMerger.merge(List.of(d), new File(tmp, "o2"), null, false)).isInstanceOf(java.io.IOException.class);
    }

    /** Round 2 (minor 6): a row past its timeout is killed with its child processes and reports 124. */
    @Test
    void aTimedOutRowIsKilledWithItsChildren() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(new File("/bin/sh").canExecute());
        Process p = new ProcessBuilder("/bin/sh", "-c", "sleep 60 & sleep 60; wait").start();
        java.util.List<ProcessHandle> kids = new java.util.ArrayList<ProcessHandle>();
        for (int i = 0; i < 50 && kids.isEmpty(); i++) {
            Thread.sleep(50);
            p.descendants().forEach(kids::add);
        }
        long t0 = System.currentTimeMillis();
        assertThat(MatrixRunner.await(p, 300)).isEqualTo(MatrixRunner.TIMED_OUT);
        assertThat(System.currentTimeMillis() - t0).isLessThan(20_000);
        assertThat(p.isAlive()).isFalse();
        for (ProcessHandle k : kids) {
            k.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(k.isAlive()).isFalse();
        }
        Process ok = new ProcessBuilder("/bin/sh", "-c", "exit 3").start();
        assertThat(MatrixRunner.await(ok, 10_000)).isEqualTo(3);
        assertThat(MatrixRunner.await(new ProcessBuilder("/bin/sh", "-c", "exit 0").start(), 0)).isZero();
    }
}
