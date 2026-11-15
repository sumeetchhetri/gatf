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
package com.gatf.generator.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ240: the launcher-only commands ({@code ui}, {@code grid}, {@code tools}, {@code version}, {@code help}) of
 * {@code dist/bin/gatf}, run by {@code sh} against a fake JDK whose {@code java} prints the arguments it was given, so
 * what each command hands the jar is checked without a jar, Docker or a browser. The classes the launcher starts must
 * exist with a {@code main}, and {@code gatf.cmd} must start the same ones.
 */
class Delta240LauncherScriptTest {

    static final Path REPO = Paths.get(System.getProperty("user.dir")).getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get(".").toAbsolutePath().normalize();

    @TempDir
    Path tmp;
    Path home, jar, jdk;

    record Result(int rc, String out, String err) {
        /** The fake java's argument lines (ARG:<value>), in order. */
        List<String> args() {
            List<String> a = new ArrayList<String>();
            for (String l : out.split("\n")) if (l.startsWith("ARG:")) a.add(l.substring(4));
            return a;
        }
    }

    @BeforeEach
    void install() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().startsWith("windows"), "the POSIX launcher (gatf.cmd is checked by text)");
        Assumptions.assumeTrue(new File("/bin/sh").canExecute(), "no /bin/sh");
        home = Files.createDirectories(tmp.resolve("gatf"));
        Files.createDirectories(home.resolve("bin"));
        Files.copy(REPO.resolve("dist/bin/gatf"), home.resolve("bin/gatf"));
        Files.createDirectories(home.resolve("lib"));
        jar = Files.write(home.resolve("lib/gatf.jar"), new byte[0]);
        Files.writeString(home.resolve("VERSION"), "9.0\n");
        jdk = Files.createDirectories(tmp.resolve("jdk/bin"));
        Path java = jdk.resolve("java");
        Files.writeString(java, "#!/bin/sh\n"
                + "if [ \"$1\" = -version ]; then echo 'openjdk version \"21-fake\" 2026-01-01' >&2; echo 'second line' >&2; exit 0; fi\n"
                + "for a in \"$@\"; do echo \"ARG:$a\"; done\nexit ${FAKE_RC:-0}\n");
        assertTrue(java.toFile().setExecutable(true));
    }

    Result gatf(Map<String, String> env, String... args) throws Exception {
        return run(home.resolve("bin/gatf"), env, args);
    }

    Result run(Path script, Map<String, String> env, String... args) throws Exception {
        List<String> cmd = new ArrayList<String>(List.of("/bin/sh", script.toString()));
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(tmp.toFile());
        Map<String, String> e = pb.environment();
        e.remove("GATF_UI_HOST");
        e.remove("GATF_JAVA_OPTS");
        e.put("GATF_JAVA_HOME", jdk.getParent().toString());
        e.put("GATF_HOME", tmp.resolve("no-conf").toString());   // never read the developer's ~/.gatf/gatf.conf
        e.putAll(env);
        Path o = tmp.resolve("o.txt"), r = tmp.resolve("e.txt");
        Process p = pb.redirectOutput(o.toFile()).redirectError(r.toFile()).start();
        int rc = p.waitFor();
        return new Result(rc, Files.readString(o, StandardCharsets.UTF_8), Files.readString(r, StandardCharsets.UTF_8));
    }

    @Test
    void versionInEveryFormPrintsTheVersionFileAndTheFirstJavaLine() throws Exception {
        for (String v : new String[] { "version", "--version", "-v" }) {
            Result r = gatf(Map.of(), v);
            assertEquals(0, r.rc(), v);
            assertEquals("gatf 9.0\nopenjdk version \"21-fake\" 2026-01-01\n", r.out(), v);
        }
        Files.delete(home.resolve("VERSION"));
        assertTrue(gatf(Map.of(), "version").out().startsWith("gatf unknown\n"));
    }

    @Test
    void helpInEveryFormAndNoArgumentsPrintTheUsage() throws Exception {
        for (String[] h : new String[][] { { "help" }, { "-h" }, { "--help" }, {} }) {
            Result r = gatf(Map.of(), h);
            assertEquals(0, r.rc(), String.join(" ", h));
            assertTrue(r.out().startsWith("gatf 9.0\n"), r.out());
            for (String line : new String[] { "gatf ui [port] [dir]", "gatf tools install [tool...]", "gatf grid up|down|status [b]", "gatf version" }) {
                assertTrue(r.out().contains(line), line + " in " + r.out());
            }
            assertTrue(r.args().isEmpty(), "help never starts java");
        }
    }

    @Test
    void uiStartsTheConfigToolWithItsDefaults() throws Exception {
        assertEquals(List.of("-jar", jar.toString(), "-configtool", "9080", "127.0.0.1", "."), gatf(Map.of(), "ui").args());
        assertEquals(List.of("-jar", jar.toString(), "-configtool", "8081", "127.0.0.1", "/work/proj"), gatf(Map.of(), "ui", "8081", "/work/proj").args());
        assertEquals(List.of("-Xmx1g", "-Dk=v", "-jar", jar.toString(), "-configtool", "9080", "0.0.0.0", "."),
                gatf(Map.of("GATF_UI_HOST", "0.0.0.0", "GATF_JAVA_OPTS", "-Xmx1g -Dk=v"), "ui").args());
    }

    @Test
    void gridAndToolsStartTheirClassesWithTheRestOfTheArguments() throws Exception {
        assertEquals(List.of("-cp", jar.toString(), "com.gatf.selenium.SeleniumGrid", "up", "firefox"), gatf(Map.of(), "grid", "up", "firefox").args());
        assertEquals(List.of("-cp", jar.toString(), "com.gatf.selenium.SeleniumGrid", "status"), gatf(Map.of(), "grid", "status").args());
        String prov = "com.gatf.executor.ext.PerfToolProvisioner";
        assertEquals(List.of("-cp", jar.toString(), prov, "wperfk", "vegeta"), gatf(Map.of(), "tools", "install", "wperfk", "vegeta").args());
        assertEquals(List.of("-cp", jar.toString(), prov, "wrk2"), gatf(Map.of(), "tools", "wrk2").args(), "the install word is optional");
        assertEquals(List.of("-cp", jar.toString(), prov), gatf(Map.of(), "tools", "install").args());
        // the java process's exit code is the launcher's (grid status exits 1 when the grid is not ready)
        assertEquals(1, gatf(Map.of("FAKE_RC", "1"), "grid", "status").rc());
    }

    @Test
    void anythingElseGoesToTheJarUnchangedAndASymlinkedLauncherFindsItsHome() throws Exception {
        assertEquals(List.of("-jar", jar.toString(), "test", "cfg.json", "--grep", "a b"), gatf(Map.of(), "test", "cfg.json", "--grep", "a b").args());
        Path link = Files.createDirectories(tmp.resolve("usr/bin")).resolve("gatf");
        Files.createSymbolicLink(link, home.resolve("bin/gatf"));
        Result r = run(link, Map.of(), "-executor", "c.xml");
        assertEquals(List.of("-jar", jar.toString(), "-executor", "c.xml"), r.args(), r.err());
    }

    @Test
    void theClassesTheLaunchersStartExistAndGatfCmdStartsTheSameOnes() throws Exception {
        for (String c : new String[] { "com.gatf.selenium.SeleniumGrid", "com.gatf.executor.ext.PerfToolProvisioner", "com.gatf.generator.core.GatfCli" }) {
            assertTrue(java.lang.reflect.Modifier.isStatic(Class.forName(c).getMethod("main", String[].class).getModifiers()), c);
        }
        String cmd = Files.readString(REPO.resolve("dist/bin/gatf.cmd"), StandardCharsets.UTF_8);
        for (String s : new String[] { "com.gatf.selenium.SeleniumGrid", "com.gatf.executor.ext.PerfToolProvisioner", "-configtool %PORT% %GATF_UI_HOST%",
                "set \"PORT=9080\"", "set \"GATF_UI_HOST=127.0.0.1\"", "goto :version", "goto :usage" }) {
            assertTrue(cmd.contains(s), "gatf.cmd: " + s);
        }
    }
}
