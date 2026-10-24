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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.env.EnvProfile;
import com.gatf.log.ReportMerger;
import com.gatf.secret.Redactor;
import com.gatf.selenium.SeleniumDriverConfig;

/**
 * Δ175 R2: a small suite over a 3×2 matrix with a fake child launcher (it writes what a real {@code gatf test} child
 * writes: gatf-results.json, gatf-junit.xml, a trace zip). Covers: 6 rows run, one failing and one crashing row don't
 * stop the others, the merged report groups by row, the shard split is deterministic and merge-reports keeps rows apart.
 */
class MatrixRunnerTest {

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
        c.setProfiles(new EnvProfile[] { new EnvProfile("dev", null), new EnvProfile("staging", null), new EnvProfile("prod", null) });
        c.setTestCasesBasePath(tmp.getAbsolutePath());
        c.setOutFilesBasePath(tmp.getAbsolutePath());
        c.setOutFilesDir(outDir);
        return c;
    }

    /** A fake child: writes a real-shaped out dir for the row; staging/firefox fails checkout, prod/chrome crashes. */
    static final class FakeChild implements MatrixRunner.Launcher {
        final List<List<String>> calls = new ArrayList<List<String>>();
        final List<File> rowFiles = new ArrayList<File>();
        String crash = "prod.chrome", fail = "staging.firefox";

        @Override
        public int run(List<String> args, File rowFile, File cwd) throws Exception {
            calls.add(args);
            rowFiles.add(rowFile);
            JsonNode row = OM.readTree(rowFile);
            String id = row.get("id").asText();
            if (id.equals(crash)) throw new IllegalStateException("JVM died");
            File out = new File(row.get("outBase").asText(), row.get("outDir").asText());
            out.mkdirs();
            String b = row.path("browser").asText("chrome");
            File trace = new File(out, "1700/trace-login.zip");
            trace.getParentFile().mkdirs();
            Files.write(trace.toPath(), new byte[] { 'P', 'K' });
            boolean f = id.equals(fail);
            String json = "{\"summary\":{\"total\":2,\"passed\":" + (f ? 1 : 2) + ",\"failed\":" + (f ? 1 : 0) + ",\"flaky\":0,\"skipped\":0,\"durationMs\":5,"
                    + "\"workers\":1,\"shard\":null,\"env\":\"" + row.path("profile").asText() + "\"},\"tests\":["
                    + "{\"suite\":\"ui/shop.sel\",\"name\":\"[" + b + "] login\",\"title\":\"ui/shop.sel › [" + b + "] login\",\"status\":\"passed\",\"attempts\":1,"
                    + "\"durationMs\":2,\"error\":null,\"softFailures\":0,\"tags\":[],\"attachments\":[\"" + trace.getAbsolutePath().replace('\\', '/') + "\"]},"
                    + "{\"suite\":\"ui/shop.sel\",\"name\":\"[" + b + "] checkout\",\"title\":\"ui/shop.sel › [" + b + "] checkout\",\"status\":\"" + (f ? "failed" : "passed")
                    + "\",\"attempts\":1,\"durationMs\":3,\"error\":" + (f ? "\"total mismatch\"" : "null") + ",\"softFailures\":0,\"tags\":[],\"attachments\":[]}]}";
            Files.writeString(new File(out, "gatf-results.json").toPath(), json);
            Files.writeString(new File(out, "gatf-junit.xml").toPath(), "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testsuites name=\"gatf\" tests=\"2\" failures=\""
                    + (f ? 1 : 0) + "\" skipped=\"0\" time=\"0.005\">\n  <testsuite name=\"ui/shop.sel\" tests=\"2\" failures=\"" + (f ? 1 : 0) + "\" skipped=\"0\" time=\"0.005\">\n"
                    + "    <testcase name=\"[" + b + "] login\" classname=\"ui/shop.sel\" time=\"0.002\"/>\n"
                    + "    <testcase name=\"[" + b + "] checkout\" classname=\"ui/shop.sel\" time=\"0.003\"" + (f ? "><failure message=\"total mismatch\">x</failure></testcase>\n" : "/>\n")
                    + "  </testsuite>\n</testsuites>\n");
            return f ? 1 : 0;
        }
    }

    private static PrintStream sink(ByteArrayOutputStream b) {
        return new PrintStream(b, true, StandardCharsets.UTF_8);
    }

    @Test
    void threeByTwoRunsSixRowsGroupsThemAndAFailingRowNeverStopsTheOthers() throws Exception {
        File stale = new File(tmp, "out/matrix/row-old.row");
        stale.mkdirs();
        FakeChild child = new FakeChild();
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        MatrixRunner.Outcome o = MatrixRunner.run(config("out"), "profiles=dev,staging,prod;browsers=chrome,firefox", null, null,
                new String[] { "cfg.json", "--matrix", "profiles=dev,staging,prod;browsers=chrome,firefox", "--retries", "1" }, tmp, sink(out), sink(err), child);

        assertThat(child.calls).hasSize(6);                     // every row ran, after the failing one and after the crash
        assertThat(o.exitCode).isEqualTo(1);
        assertThat(o.exitCodes).containsEntry("staging.firefox", 1).containsEntry("prod.chrome", 1).containsEntry("dev.chrome", 0);
        assertThat(stale).doesNotExist();                       // a previous matrix's rows are gone
        for (File f : child.rowFiles) assertThat(f).doesNotExist();   // the row files (data values) are deleted

        // the child arguments: no --matrix / --shard, the row's --env, json + junit reporters, the user's other flags
        assertThat(child.calls.get(0)).containsExactly("cfg.json", "--retries", "1", "--reporter", "junit,json", "--env", "dev");

        File dir = new File(tmp, "out");
        JsonNode res = OM.readTree(new File(dir, "gatf-results.json"));
        JsonNode m = res.path("summary").path("matrix");
        assertThat(m.path("total").asInt()).isEqualTo(6);
        assertThat(m.path("rows")).hasSize(6);
        assertThat(m.path("axes").toString()).isEqualTo("[\"profile\",\"browser\"]");
        assertThat(res.path("tests")).hasSize(11);              // 5 rows × 2 tests + the crashed row's record
        assertThat(res.path("summary").path("failed").asInt()).isEqualTo(2);
        Set<String> rows = new HashSet<String>();
        for (JsonNode t : res.path("tests")) {
            rows.add(t.path("matrixRow").asText());
            assertThat(t.path("shard").asText()).isEqualTo("matrix/row-" + t.path("matrixRow").asText());
            for (JsonNode a : t.path("attachments")) assertThat(a.asText()).startsWith("matrix/row-" + t.path("matrixRow").asText() + "/");
        }
        assertThat(rows).hasSize(6);
        JsonNode crashed = null;
        for (JsonNode t : res.path("tests")) if (t.path("matrixRow").asText().equals("prod.chrome")) crashed = t;
        assertThat(crashed.path("status").asText()).isEqualTo("failed");
        assertThat(crashed.path("error").asText()).contains("wrote no results");
        assertThat(crashed.path("profile").asText()).isEqualTo("prod");

        // JUnit: one suite per row and file, so CI lists rows apart
        String junit = Files.readString(new File(dir, "gatf-junit.xml").toPath());
        assertThat(junit).contains("[staging/firefox] ui/shop.sel").contains("[dev/chrome] ui/shop.sel").contains("gatf.matrix.row");
        assertThat(junit).containsPattern("<testsuites[^>]*failures=\"2\"");   // the failing row + the crashed row
        assertThat(junit).contains("[prod/chrome] matrix").contains("matrix row prod.chrome");

        // the console's merged index lists each row in place (no copies)
        JsonNode idx = OM.readTree(new File(dir, "index.data.json"));
        assertThat(idx.path("shards")).hasSize(6);
        assertThat(idx.path("shards").get(0).path("name").asText()).isEqualTo("matrix/row-dev.chrome");
        assertThat(idx.path("shards").get(0).path("summary").path("matrixLabel").asText()).isEqualTo("dev/chrome");
        assertThat(new File(dir, "shard-1")).doesNotExist();
        assertThat(dir.list()).noneMatch(n -> n.startsWith("shard-"));

        String console = out.toString(StandardCharsets.UTF_8);
        assertThat(console).contains("Matrix run: 6 row(s), cartesian").contains("FAILED staging/firefox").contains("1 row(s) wrote no results");
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("row prod.chrome did not start");
    }

    @Test
    void aShardedRunSplitsRowsDeterministicallyAndMergeReportsKeepsThemApart() throws Exception {
        FakeChild c1 = new FakeChild(), c2 = new FakeChild(), again = new FakeChild();
        c1.crash = c2.crash = again.crash = "none";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String spec = "profiles=dev,staging,prod;browsers=chrome,firefox";
        MatrixRunner.Outcome s1 = MatrixRunner.run(config("out1"), spec, "1/2", null, new String[0], tmp, sink(b), sink(b), c1);
        MatrixRunner.Outcome s2 = MatrixRunner.run(config("out2"), spec, "2/2", null, new String[0], tmp, sink(b), sink(b), c2);
        MatrixRunner.Outcome s1b = MatrixRunner.run(config("out1b"), "profiles=prod,staging,dev;browsers=firefox,chrome", "1/2", null, new String[0], tmp, sink(b), sink(b), again);
        Set<String> a = new HashSet<String>(s1.exitCodes.keySet()), bb = new HashSet<String>(s2.exitCodes.keySet());
        assertThat(a).doesNotContainAnyElementsOf(bb);
        Set<String> all = new HashSet<String>(a);
        all.addAll(bb);
        assertThat(all).hasSize(6);
        assertThat(s1b.exitCodes.keySet()).isEqualTo(a);        // same rows for shard 1 whatever the order of the axis values
        assertThat(Math.abs(a.size() - bb.size())).isLessThanOrEqualTo(1);
        assertThat(OM.readTree(new File(tmp, "out1/gatf-results.json")).path("summary").path("shard").asText()).isEqualTo("1/2");

        ReportMerger.Summary m = ReportMerger.merge(List.of(new File(tmp, "out1"), new File(tmp, "out2")), new File(tmp, "merged"));
        assertThat(m.total).isEqualTo(12);                     // 6 rows × 2 tests: rows never collapse into one record
        JsonNode merged = OM.readTree(new File(tmp, "merged/gatf-results.json"));
        Set<String> rows = new HashSet<String>();
        for (JsonNode t : merged.path("tests")) {
            rows.add(t.path("matrixRow").asText());
            for (JsonNode att : t.path("attachments")) assertThat(new File(tmp, "merged/" + att.asText())).isFile();
        }
        assertThat(rows).hasSize(6);
        assertThat(new File(tmp, "merged/shard-1-of-2/matrix")).isDirectory();
    }

    @Test
    void anEmptyShardRunsNothingAndPasses() throws Exception {
        FakeChild c = new FakeChild();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        MatrixRunner.Outcome o = MatrixRunner.run(config("out"), "browsers=chrome", "2/2", null, new String[0], tmp, sink(b), sink(b), c);
        assertThat(c.calls).isEmpty();
        assertThat(o.exitCode).isZero();
        assertThat(b.toString(StandardCharsets.UTF_8)).contains("received no rows");
    }

    @Test
    void dataValuesAndSecretsNeverReachTheReportsOrTheConsole() throws Exception {
        String secret = "mx-" + UUID.randomUUID();
        Redactor.register(secret);
        FakeChild c = new FakeChild();
        c.crash = "none";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String spec = "{\"browsers\":[\"chrome\"],\"data\":{\"rows\":[{\"user\":\"u1\",\"password\":\"" + secret + "\"},{\"user\":\"u2\",\"password\":\"plain-pw-42\"}]}}";
        MatrixRunner.Outcome o = MatrixRunner.run(config("out"), spec, null, null, new String[0], tmp, sink(out), sink(out), c);
        assertThat(o.exitCode).isZero();
        assertThat(o.rows).extracting(r -> r.id).containsExactly("chrome.r1", "chrome.r2");
        StringBuilder all = new StringBuilder(out.toString(StandardCharsets.UTF_8));
        for (String f : new String[] { "gatf-results.json", "gatf-junit.xml", "index.data.json", "matrix/row-chrome.r1/gatf-results.json" }) {
            all.append(Files.readString(new File(tmp, "out/" + f).toPath()));
        }
        assertThat(all.toString()).doesNotContain(secret).doesNotContain("plain-pw-42");
        assertThat(OM.readTree(new File(tmp, "out/gatf-results.json")).path("tests").get(0).path("row").asText()).isEqualTo("1");
    }

    @Test
    void badMatricesFailBeforeAnyRow() {
        FakeChild c = new FakeChild();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        assertThatThrownBy(() -> MatrixRunner.run(config("out"), "profiles=dev", null, "staging", new String[0], tmp, sink(b), sink(b), c))
                .hasMessageContaining("--env can't be combined");
        assertThatThrownBy(() -> MatrixRunner.run(config("out"), "profiles=qa", null, null, new String[0], tmp, sink(b), sink(b), c))
                .hasMessageContaining("unknown environment profile 'qa'");
        assertThatThrownBy(() -> MatrixRunner.run(config("out"), "browsers=safari", null, null, new String[0], tmp, sink(b), sink(b), c))
                .hasMessageContaining("not a seleniumDriverConfigs name");
        GatfExecutorConfig api = config("out");
        api.setSeleniumExecutor(false);
        assertThatThrownBy(() -> MatrixRunner.run(api, "browsers=chrome", null, null, new String[0], tmp, sink(b), sink(b), c))
                .hasMessageContaining("need a UI (seleasy) config");
        assertThat(c.calls).isEmpty();
        assertThat(new File(tmp, "out/matrix")).doesNotExist();
    }

    @Test
    void cliEntryReportsErrorsAsExitOne() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        MatrixRunner.Outcome o = MatrixRunner.run("missing.json", "browsers=chrome", null, null, new String[0], tmp, sink(b), sink(b));
        assertThat(o.exitCode).isEqualTo(1);
        assertThat(b.toString(StandardCharsets.UTF_8)).contains("config not found");
    }

    @Test
    void childArgsDropMatrixAndShardAndFixTheReporters() {
        MatrixRow r = new MatrixRow(0, "dev", "chrome", null, null);
        assertThat(MatrixRunner.childArgs(new String[] { "--matrix=m.json", "--shard", "1/2", "--reporter", "github,docs", "--grep", "x" }, r))
                .containsExactly("--grep", "x", "--reporter", "junit,json,github", "--env", "dev");
        assertThat(MatrixRunner.childArgs(new String[] { "--reporter=none", "--shard=2/3", "--matrix", "a=b" }, new MatrixRow(0, null, "chrome", null, null)))
                .containsExactly("--reporter", "junit,json");
        assertThat(MatrixRunner.childArgs(new String[] { "--reporter", "json" }, new MatrixRow(0, null, "chrome", null, null)))
                .containsExactly("--reporter", "junit,json");
    }

    @Test
    void pairwiseRunWithNamedAxesAndExclusionsReportsTheCartesianCountAndRunsEveryRow() throws Exception {
        // Δ218: profiles × browsers × a named axis, pairwise, staging/firefox excluded
        File spec = new File(tmp, "pw.json");
        Files.writeString(spec.toPath(), "{\"mode\":\"pairwise\",\"profiles\":[\"dev\",\"staging\",\"prod\"],\"browsers\":[\"chrome\",\"firefox\"],"
                + "\"axes\":{\"client\":[\"web\",\"mobile\"]},\"exclude\":[{\"profile\":\"staging\",\"browser\":\"firefox\"}]}");
        FakeChild child = new FakeChild();
        child.crash = "none";
        child.fail = "none";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MatrixRunner.Outcome o = MatrixRunner.run(config("out"), "pw.json", null, null, new String[0], tmp, sink(out), sink(out), child);
        String console = out.toString(StandardCharsets.UTF_8);
        assertThat(console).contains(" row(s), pairwise (cartesian 12, seed 1), profiles dev,staging,prod, browsers chrome,firefox, client web,mobile");
        assertThat(o.exitCode).isEqualTo(0);
        assertThat(child.calls).hasSize(o.rows.size());
        assertThat(o.rows.size()).isBetween(6, 9);
        for (MatrixRow r : o.rows) assertThat(r.id).doesNotStartWith("staging.firefox");
        for (File f : child.rowFiles) assertThat(f).doesNotExist();
        JsonNode m = OM.readTree(new File(tmp, "out/gatf-results.json")).path("summary").path("matrix");
        assertThat(m.path("mode").asText()).isEqualTo("pairwise");
        assertThat(m.path("cartesian").asLong()).isEqualTo(12);
        assertThat(m.path("axes").toString()).isEqualTo("[\"profile\",\"browser\",\"client\"]");
        assertThat(m.path("rows").get(0).path("axes").path("client").asText()).isIn("web", "mobile");
    }
}
