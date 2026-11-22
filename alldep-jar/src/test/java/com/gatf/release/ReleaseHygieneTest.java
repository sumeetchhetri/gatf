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
package com.gatf.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ181: the release/CI follow-ups from Δ163d–m, each pinned by a check on the files CI and the release run: actions on
 * v5+ (Node 20 deprecation), v-prefixed release tags, one distribution zip, Dependabot on selenium.version, and the
 * smoke script on sample-project/tests. The two shell scripts are run for real when bash (and zip) are present.
 * Δ229: X.Y release tags (6.0), the release comparator and the X.0 rename check (tools/release/x0-rename.mjs).
 */
class ReleaseHygieneTest {

    static final Path REPO = Paths.get(System.getProperty("user.dir")).getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get(".").toAbsolutePath().normalize();

    static String read(String rel) throws IOException {
        return new String(Files.readAllBytes(REPO.resolve(rel)), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    static boolean has(String tool) {
        for (String d : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            if (Files.isExecutable(Paths.get(d, tool))) return true;
        }
        return false;
    }

    /** Runs a command in the repo; returns exit code + "\n" + combined output. */
    static String run(File dir, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "timed out: " + Arrays.toString(cmd));
        return p.exitValue() + "\n" + out;
    }

    @Test
    void everyActionsStepIsOnV5OrLater() throws IOException {
        Pattern uses = Pattern.compile("uses:\\s*(actions/[\\w-]+)@v(\\d+)");
        List<String> old = new ArrayList<String>();
        int n = 0;
        try (Stream<Path> w = Files.list(REPO.resolve(".github/workflows"))) {
            for (Path f : (Iterable<Path>) w.filter(p -> p.toString().endsWith(".yml"))::iterator) {
                Matcher m = uses.matcher(read(REPO.relativize(f).toString()));
                while (m.find()) {
                    n++;
                    // upload-pages-artifact has its own numbering (v3 wraps upload-artifact v4); every other actions/* is >= v5
                    int min = m.group(1).equals("actions/upload-pages-artifact") ? 3 : 5;
                    if (Integer.parseInt(m.group(2)) < min) old.add(f.getFileName() + ": " + m.group());
                }
            }
        }
        assertTrue(n > 20, "found only " + n + " actions/* steps");
        assertTrue(old.isEmpty(), "Node 20 actions left: " + old);
    }

    @Test
    void releaseTagsMayBeVPrefixedAndResolveToTheBareVersion() throws Exception {
        String wf = read(".github/workflows/ci-release.yml");
        assertTrue(wf.contains("- '[0-9]+.[0-9]+.[0-9]+'") && wf.contains("- 'v[0-9]+.[0-9]+.[0-9]+'"), "both tag forms trigger the release");
        assertTrue(wf.contains("tools/release/release-tag.sh"), "the workflow resolves the tag with the tested script");
        // verifier round: the resolver comes from the run's own commit (re-running a release of a tag older than the
        // script must work), and a UI release on the v tag is moved to the canonical tag rather than duplicated
        assertTrue(wf.contains("ref: ${{ github.sha }}\n        path: .release-tools"), "resolver checked out from github.sha");
        assertTrue(wf.contains("bash .release-tools/tools/release/release-tag.sh"));
        assertTrue(wf.contains("gh release edit \"$PUSHED\" --repo \"$GITHUB_REPOSITORY\" --tag \"$TAG\""), "one release per version");
        assertFalse(wf.contains("TAG=\"${{ github.event.inputs.tag }}\""), "the dispatch input reaches the shell through env, not inline");

        // Δ229 (D-15): releases are X.Y (6.0), a patch release X.Y.Z (6.0.1); both forms and their v aliases trigger
        for (String f : new String[] { "[0-9]+.[0-9]+", "v[0-9]+.[0-9]+" }) assertTrue(wf.contains("- '" + f + "'"), f);
        assertTrue(wf.contains("npm version \"${{ steps.tag.outputs.semver }}\""), "the extension is versioned X.Y.0 for tag X.Y");
        String site = read(".github/workflows/docs-site.yml");
        assertTrue(site.contains("- '[0-9]+.[0-9]+'") && site.contains("- '[0-9]+.[0-9]+.[0-9]+'"), "the docs site deploys on both forms");
        assertTrue(site.contains("node ../tools/release/version.mjs newest $(git tag --list '[0-9]*.[0-9]*')"), "latest tag by the tested comparator");

        Assumptions.assumeTrue(has("bash"), "bash not on PATH");
        File repo = REPO.toFile();
        // { input, GITHUB_REF, tag, pushed, semver }
        String[][] ok = { { "5.1.0", "", "5.1.0", "5.1.0", "5.1.0" }, { "v5.1.0", "", "5.1.0", "v5.1.0", "5.1.0" },
                { "", "refs/tags/v12.0.3", "12.0.3", "v12.0.3", "12.0.3" }, { "", "refs/tags/5.0.1", "5.0.1", "5.0.1", "5.0.1" },
                { "7.0", "refs/tags/5.0.0", "7.0", "7.0", "7.0.0" }, { "", "refs/tags/v7.0", "7.0", "v7.0", "7.0.0" },
                { "v5.1", "", "5.1", "v5.1", "5.1.0" }, { "", "refs/tags/6.0.1", "6.0.1", "6.0.1", "6.0.1" },
                { "10.0", "", "10.0", "10.0", "10.0.0" } };
        for (String[] c : ok) {
            String r = run(repo, "bash", "tools/release/release-tag.sh", c[0], c[1]);
            assertEquals("0\ntag=" + c[2] + "\npushed=" + c[3] + "\nsemver=" + c[4] + "\n", r, Arrays.toString(c));
        }
        for (String bad : new String[] { "5", "v5", "05.0", "6.00", "7.0.0.1", "6.0-rc1", "5.1.0-rc1", "vv5.1.0", "V5.1.0",
                "5.1.0\nrm -rf x", "6.0\nrm -rf x", "", "refs/heads/master", "x5.1.0", "6.0." }) {
            String r = run(repo, "bash", "tools/release/release-tag.sh", bad, "");
            assertTrue(r.startsWith("1\n") && r.contains("not a version tag"), "[" + bad + "] -> " + r);
        }
    }

    /** Δ229: the release comparator (6.0 < 6.0.1 < 6.1 < 7.0) and the X.0 rename script, by their node tests. */
    @Test
    void releaseVersionComparatorAndRenameScript() throws Exception {
        Assumptions.assumeTrue(has("node"), "node not on PATH");
        String r = run(REPO.toFile(), "node", "--test", "--test-reporter=tap", "tools/release/version.test.mjs", "tools/release/x0-rename.test.mjs");
        // TAP pinned: newer Node defaults to the spec reporter ("ℹ fail 0"), so "# fail 0" was never printed there
        assertTrue(r.startsWith("0\n") && r.contains("# fail 0"), r);
    }

    /** Δ229: once the tree is renamed (the parent pom says 6.0), nothing outside history spells the release with
     *  three parts again (x0-rename.mjs --check). Before the rename (the merge applies the script last, TIER6.md) the check is skipped. */
    @Test
    void noSixZeroZeroOutsideHistoryOnceRenamed() throws Exception {
        Assumptions.assumeTrue(Pattern.compile("<artifactId>gatf-parent</artifactId>\\s*<version>6\\.0</version>").matcher(read("pom.xml")).find(),
                "tree not renamed to 6.0 yet");
        Assumptions.assumeTrue(has("node") && has("git"), "node/git not on PATH");
        String r = run(REPO.toFile(), "node", "tools/release/x0-rename.mjs", "--check");
        assertTrue(r.startsWith("0\n"), r);
    }

    @Test
    void theReleaseShipsOneDistributionZip() throws Exception {
        String wf = read(".github/workflows/ci-release.yml");
        assertFalse(wf.contains("gatf-$TAG.zip"), "no versioned copy of the zip is uploaded");
        assertTrue(wf.contains("gatf.zip gatf.zip.sha256"), "gatf.zip stays: the online installers fetch it");
        assertFalse(read("website/src/pages/downloads.jsx").contains("gatf-${tag}.zip"), "the Downloads page links gatf.zip only");
        assertTrue(read("dist/install.sh").contains("$base/gatf.zip"));
        assertTrue(read("dist/install.ps1").contains("$base/gatf.zip"));
    }

    @Test
    void buildDistProducesOnlyGatfZip(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(has("bash") && has("zip"), "bash/zip not on PATH");
        Path jar = tmp.resolve("gatf-alldep.jar");
        Files.write(jar, new byte[] { 'P', 'K', 5, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 });
        Path out = tmp.resolve("dist");
        String r = run(REPO.toFile(), "bash", "dist/build-dist.sh", jar.toString(), "9.8.7", out.toString());
        assertTrue(r.startsWith("0\n"), r);
        TreeSet<String> files = new TreeSet<String>();
        try (Stream<Path> l = Files.list(out)) { l.filter(Files::isRegularFile).forEach(p -> files.add(p.getFileName().toString())); }
        assertEquals(new TreeSet<String>(Arrays.asList("gatf.zip", "gatf.zip.sha256", "install.sh", "install.ps1")), files);
        try (ZipFile z = new ZipFile(out.resolve("gatf.zip").toFile())) {
            assertTrue(z.getEntry("gatf-9.8.7/lib/gatf.jar") != null, "the zip holds gatf-<ver>/ as before");
            assertTrue(z.getEntry("gatf-9.8.7/install.sh") != null);
            assertTrue(z.getEntry("gatf-9.8.7/VERSION") != null);
        }
        String sha = new String(Files.readAllBytes(out.resolve("gatf.zip.sha256")), StandardCharsets.UTF_8);
        assertTrue(sha.matches("[0-9a-f]{64}\\s+gatf\\.zip\\s*"), sha);
    }

    @Test
    void dependabotWatchesTheSeleniumVersionProperty() throws IOException {
        String d = read(".github/dependabot.yml");
        assertTrue(d.contains("package-ecosystem: maven"), d);
        assertTrue(d.contains("dependency-name: \"org.seleniumhq.selenium:*\""), d);
        String pom = read("pom.xml");
        assertTrue(pom.contains("<selenium.version>"), "the property Dependabot bumps");
        Matcher m = Pattern.compile("<groupId>org\\.seleniumhq\\.selenium</groupId>\\s*<artifactId>([^<]+)</artifactId>\\s*<version>([^<]+)</version>").matcher(pom);
        int n = 0;
        while (m.find()) {
            n++;
            // Δ214: no CDP binding is declared (GATF's CdpClient speaks CDP by method name)
            assertFalse(m.group(1).startsWith("selenium-devtools-"), m.group(1) + ": GATF ships no CDP binding (Δ214)");
            assertEquals("${selenium.version}", m.group(2), m.group(1) + " must use the shared property (one Dependabot PR)");
        }
        assertTrue(n >= 1);
        assertFalse(pom.contains("<selenium.devtools."), "no CDP binding version property (Δ214)");
    }

    @Test
    void theSmokeScriptLintsSampleProjectTests() throws IOException {
        String s = read("tools/smoke/run-smoke.sh");
        Matcher old = Pattern.compile("(^|[\\s\"'(])sample/").matcher(s);
        if (old.find()) fail("run-smoke.sh still uses the deleted sample/ folder: " + s.substring(old.start(), Math.min(s.length(), old.start() + 40)));
        assertTrue(s.contains("SAMPLES=\"sample-project/tests\""), "lints and runs sample-project/tests");
        assertFalse(read("tools/smoke/sel-lint.py").contains("\"sample\" / \"*.sel\""), "the linter's default is not sample/ either");
        assertFalse(Files.exists(REPO.resolve("sample")), "sample/ is gone");
        try (Stream<Path> w = Files.walk(REPO.resolve("sample-project/tests"))) {
            assertTrue(w.anyMatch(p -> p.toString().endsWith(".sel")), "there are scripts to lint");
        }
        try (Stream<Path> top = Files.list(REPO.resolve("sample-project/tests"))) {
            assertTrue(top.anyMatch(p -> p.toString().endsWith(".sel")), "the RUN stage copies the standalone top-level scripts");
        }
    }
}
