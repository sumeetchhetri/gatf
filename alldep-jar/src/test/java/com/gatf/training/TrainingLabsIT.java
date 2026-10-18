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
package com.gatf.training;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ206: the training labs run green, and a broken lab fails. Runs tools/training/TrainingLabs.java (the same runner the
 * Training labs workflow uses with --ui) over every lab that needs no browser: each solution must meet its lab.json,
 * each start state must not. GATF runs from the shaded jar when the build has made one, else from this test's class
 * path. The load labs use the recorded engine output and the shell-script engine, so the run needs a POSIX shell.
 */
class TrainingLabsIT {

    static final Path REPO = Paths.get("").toAbsolutePath().getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get("").toAbsolutePath();

    @Test
    void everyLabSolutionRunsGreenAndNoStartStateDoes() throws Exception {
        Result r = runner("check");
        assertEquals(0, r.exit, r.out);
        assertTrue(r.out.contains("ok    foundations-api/solution"), r.out);
        assertTrue(r.out.contains("ok    workflow-data/start is not green yet"), r.out);
        // Δ206a: the six wave-2 modules are written: two console labs and two headless labs run here too
        assertTrue(r.out.contains("ok    database-testing/solution"), r.out);
        assertTrue(r.out.contains("ok    data-matrices/solution"), r.out);
        assertTrue(r.out.contains("ok    live-load-view/solution"), r.out);
        assertTrue(r.out.contains("ok    notifications/solution"), r.out);
        assertTrue(r.out.contains("ok    notifications/start is not green yet"), r.out);
        assertTrue(r.out.contains(" 0 stub(s): ok"), r.out);
    }

    /** The point of running labs in CI: a solution that no longer meets its lab.json fails the build. */
    @Test
    void aBrokenLabFailsTheCheck(@TempDir Path tmp) throws Exception {
        Path labs = tmp.resolve("labs");
        copy(REPO.resolve("sample-project/training/foundations-api"), labs.resolve("foundations-api"));
        Path shop = labs.resolve("foundations-api/solution/tests/shop.xml");
        String xml = new String(Files.readAllBytes(shop), StandardCharsets.UTF_8);
        // the unknown product now "expects" a 200: the training shop answers 404, so one case fails
        String broken = xml.replace("<expectedResCode>404</expectedResCode>", "<expectedResCode>200</expectedResCode>");
        assertTrue(!broken.equals(xml), "the fixture edit did not apply");
        Files.write(shop, broken.getBytes(StandardCharsets.UTF_8));

        Result r = runner("check", "--labs", labs.toString());
        assertEquals(1, r.exit, r.out);
        assertTrue(r.out.contains("FAIL  foundations-api/solution"), r.out);
        assertTrue(r.out.contains("4 passed, expected 5"), r.out);
    }

    /** A learner's verify of the untouched start folder says what is missing and exits 1. */
    @Test
    void verifyReportsAnUnfinishedLab() throws Exception {
        Result r = runner("verify", "foundations-api");
        assertEquals(1, r.exit, r.out);
        assertTrue(r.out.contains("not yet: foundations-api"), r.out);
        assertTrue(r.out.contains("1 passed, expected 5"), r.out);
    }

    record Result(int exit, String out) {}

    static Result runner(String... args) throws Exception {
        Assumptions.assumeTrue(!System.getProperty("os.name", "").toLowerCase().contains("win"), "the load labs' recorded engine is a shell script");
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new ArrayList<>(List.of(java, REPO.resolve("tools/training/TrainingLabs.java").toString()));
        cmd.addAll(Arrays.asList(args));
        File jar = shadedJar();
        if (jar != null) cmd.addAll(List.of("--jar", jar.getAbsolutePath()));
        else cmd.addAll(List.of("--cp", System.getProperty("java.class.path")));
        if (!Arrays.asList(args).contains("--labs")) cmd.addAll(List.of("--labs", REPO.resolve("sample-project/training").toString()));
        Path log = Files.createTempFile("training-labs", ".log");
        try {
            Process p = new ProcessBuilder(cmd).directory(REPO.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            assertTrue(p.waitFor(20, TimeUnit.MINUTES), "TrainingLabs timed out");
            String out = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
            System.out.println("[training-labs] " + String.join(" ", args) + "\n" + out);
            return new Result(p.exitValue(), out);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** The shaded jar the package phase made (failsafe runs after it), or null in a run without one. */
    static File shadedJar() {
        File[] js = REPO.resolve("alldep-jar/target").toFile()
                .listFiles((d, n) -> n.matches("gatf-alldep-jar-.*\\.jar") && !n.matches(".*-(sources|javadoc)\\.jar"));
        if (js == null || js.length == 0) return null;
        Arrays.sort(js, Comparator.comparingLong(File::lastModified).reversed());
        return js[0];
    }

    static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> w = Files.walk(from)) {
            for (Path p : w.sorted().collect(Collectors.toList())) {
                Path d = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else {
                    Files.createDirectories(d.getParent());
                    Files.copy(p, d);
                }
            }
        }
    }
}
