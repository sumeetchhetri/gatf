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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.ai.gen.GenFixtures;
import com.gatf.log.ReportMerger;
import com.gatf.mcp.McpCli;

/**
 * Δ240: the flags of {@code gatf plan}, {@code gatf generate}, {@code gatf mcp}, {@code gatf merge-reports} and the
 * {@code gatf test} short forms {@code -g} / {@code -u} that had no test, each through the command's own entry point.
 */
class Delta240CliFlagsTest {

    static final ObjectMapper OM = new ObjectMapper();

    static final class Io {
        final ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(o, true, StandardCharsets.UTF_8), err = new PrintStream(e, true, StandardCharsets.UTF_8);
        String out() { return o.toString(StandardCharsets.UTF_8); }
        String err() { return e.toString(StandardCharsets.UTF_8); }
    }

    static Path crawl(Path dir) throws Exception {
        Path f = dir.resolve("shop-coverage.json");
        try (InputStream in = Delta240CliFlagsTest.class.getResourceAsStream("/plan/shop-coverage.json")) {
            Files.write(f, in.readAllBytes());
        }
        return f;
    }

    static int plan(Path dir, Io io, String... args) {
        return PlanCli.run(args, dir.toFile(), io.out, io.err, f -> null);
    }

    // ---- gatf plan ----

    @Test
    void planHelpAndItsShortFormPrintTheUsageAndWriteNothing(@TempDir Path dir) throws Exception {
        crawl(dir);
        for (String h : new String[] { "--help", "-h" }) {
            Io io = new Io();
            assertEquals(0, plan(dir, io, "shop-coverage.json", h), h);
            assertTrue(io.out().contains("gatf plan <crawl-coverage.json>"), io.out());
            assertFalse(Files.exists(dir.resolve("shop-plan.json")), h + " wrote a plan");
        }
    }

    @Test
    void planOutAndMdNameTheTwoFiles(@TempDir Path dir) throws Exception {
        crawl(dir);
        Io io = new Io();
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "--out", "plans/p.json", "--md", "notes/p-readme.md"), io.err());
        assertEquals("gatf-test-plan", OM.readTree(dir.resolve("plans/p.json").toFile()).path("format").asText());
        assertTrue(Files.readString(dir.resolve("notes/p-readme.md")).length() > 0);
        assertFalse(Files.exists(dir.resolve("plans/p.md")), "--md replaces the default markdown name");
        // without --md the markdown goes beside the json, with its name
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "--out", "plans/q.json"), io.err());
        assertTrue(Files.isRegularFile(dir.resolve("plans/q.md")));
        Io bad = new Io();
        assertEquals(1, plan(dir, bad, "shop-coverage.json", "--md"));
        assertTrue(bad.err().contains("--md needs a value") || bad.err().contains("needs a value"), bad.err());
    }

    @Test
    void planForceShortFormOverwrites(@TempDir Path dir) throws Exception {
        crawl(dir);
        Io io = new Io();
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai"), io.err());
        Files.writeString(dir.resolve("shop-plan.md"), "stale");
        assertEquals(1, plan(dir, io, "shop-coverage.json", "--no-ai"));
        assertEquals("stale", Files.readString(dir.resolve("shop-plan.md")));
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "-f"), io.err());
        assertFalse(Files.readString(dir.resolve("shop-plan.md")).equals("stale"));
    }

    @Test
    void planCoverageRunIsReadAndANoteSaysWhenItCannotBe(@TempDir Path dir) throws Exception {
        crawl(dir);
        Io io = new Io();
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "--coverage-run", "no-such-run", "-o", "a.json"), io.err());
        assertTrue(Files.readString(dir.resolve("a.json")).contains("coverage run folder not found"), Files.readString(dir.resolve("a.json")));
        Files.createDirectories(dir.resolve("empty-run"));
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "--coverage-run", "empty-run", "-o", "b.json"), io.err());
        String b = Files.readString(dir.resolve("b.json"));
        assertTrue(b.contains("no visited-page data") || b.contains("'tested' is unknown"), b);
        // without the flag the plan says no run was given (and never that a folder is missing)
        assertEquals(0, plan(dir, io, "shop-coverage.json", "--no-ai", "-o", "c.json"), io.err());
        String c = Files.readString(dir.resolve("c.json"));
        assertTrue(c.contains("no coverage run given") && !c.contains("folder not found"), c);
        assertFalse(Files.readString(dir.resolve("a.json")).contains("no coverage run given"), "--coverage-run was given");
    }

    // ---- gatf generate ----

    static Path project(Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("proj"));
        Files.write(root.resolve("shop-plan.json"), GenFixtures.shopPlanJson().getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("gatf-config.json"), "{}".getBytes(StandardCharsets.UTF_8));
        return root;
    }

    static int gen(Path root, Io io, List<File> opened, String... args) {
        return GenerateCli.run(args, root.toFile(), io.out, io.err, f -> { opened.add(f); return null; }, (r, c) -> new GenFixtures.FakeGate(), false);
    }

    @Test
    void generateHelpAndItsShortFormPrintTheUsageAndWriteNothing(@TempDir Path dir) throws Exception {
        Path root = project(dir);
        for (String h : new String[] { "--help", "-h" }) {
            Io io = new Io();
            assertEquals(0, gen(root, io, new ArrayList<File>(), "shop-plan.json", h), h);
            assertTrue(io.out().contains("gatf generate"), io.out());
            assertFalse(Files.exists(root.resolve("tests")), h + " wrote scripts");
        }
    }

    @Test
    void generateOutAndForceShortFormAndAiAfterNoAi(@TempDir Path dir) throws Exception {
        Path root = project(dir);
        Io io = new Io();
        List<File> opened = new ArrayList<File>();
        assertEquals(0, gen(root, io, opened, "shop-plan.json", "--out", "ui/long", "--no-ai"), io.err());
        assertTrue(opened.isEmpty(), "--no-ai never opens the AI client");
        assertTrue(io.out().contains("AI: off"), io.out());
        assertTrue(Files.list(root.resolve("ui/long")).count() > 0);
        assertFalse(Files.exists(root.resolve("tests/generated")), "--out replaces the default folder");
        // -f overwrites; without it an existing script exits 1
        Io again = new Io();
        assertEquals(1, gen(root, again, new ArrayList<File>(), "shop-plan.json", "--out", "ui/long", "--no-ai"));
        assertTrue(again.err().contains("use --force"), again.err());
        assertEquals(0, gen(root, again, new ArrayList<File>(), "shop-plan.json", "--out", "ui/long", "-f", "--no-ai"), again.err());
        // --ai cancels an earlier --no-ai: the AI client is asked for
        Io ai = new Io();
        List<File> opened2 = new ArrayList<File>();
        assertEquals(0, gen(root, ai, opened2, "shop-plan.json", "-o", "ui/ai", "--no-ai", "--ai"), ai.err());
        assertEquals(1, opened2.size(), "--ai after --no-ai opens the client");
        assertFalse(ai.out().contains("AI: off"), ai.out());
        // the output folder must stay inside the project
        Io outside = new Io();
        assertEquals(1, gen(root, outside, new ArrayList<File>(), "shop-plan.json", "-o", "../elsewhere", "--no-ai"));
        assertTrue(outside.err().contains("must be inside the project root"), outside.err());
        assertFalse(Files.exists(dir.resolve("elsewhere")));
    }

    // ---- gatf mcp ----

    static final String LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}\n"
            + "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}\n";

    /** McpCli points System.out at stderr and sets the console target (its stdout is the protocol): put both back. */
    static int mcp(Io io, String input, File cwd, String... args) {
        PrintStream sysOut = System.out;
        String target = System.getProperty("gatf.console.target");
        try {
            return McpCli.run(args, cwd, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), io.out, io.err);
        } finally {
            System.setOut(sysOut);
            if (target == null) System.clearProperty("gatf.console.target");
            else System.setProperty("gatf.console.target", target);
        }
    }

    @Test
    void mcpHelpAndItsShortFormGoToStderrAndExit0(@TempDir Path dir) {
        for (String h : new String[] { "--help", "-h" }) {
            Io io = new Io();
            assertEquals(0, mcp(io, "", dir.toFile(), h), h);
            assertTrue(io.err().contains(McpCli.USAGE), io.err());
            assertEquals("", io.out(), "nothing on the protocol channel");
        }
    }

    @Test
    void mcpRootInEveryFormServesThatFolder(@TempDir Path dir) throws Exception {
        Path proj = Files.createDirectories(dir.resolve("proj"));
        for (String[] args : new String[][] { { "--root", proj.toString() }, { "-r", proj.toString() }, { "--root=" + proj } }) {
            Io io = new Io();
            assertEquals(0, mcp(io, LIST, dir.toFile(), args), String.join(" ", args) + ": " + io.err());
            assertTrue(io.err().contains("tools for " + proj.toFile().getAbsolutePath()), io.err());
            List<String> names = new ArrayList<String>();
            for (String line : io.out().split("\n")) {
                if (line.isBlank()) continue;
                JsonNode r = OM.readTree(line);
                if (r.path("id").asInt() == 2) for (JsonNode t : r.at("/result/tools")) names.add(t.path("name").asText());
            }
            assertTrue(names.contains("list_tests") && names.contains("lint") && names.contains("run"), names.toString());
        }
        Io missing = new Io();
        assertEquals(1, mcp(missing, LIST, dir.toFile(), "--root", dir.resolve("nope").toString()));
        assertTrue(missing.err().contains("not a directory"), missing.err());
        Io unknown = new Io();
        assertEquals(1, mcp(unknown, LIST, dir.toFile(), "--bogus"));
        assertTrue(unknown.err().contains("unknown option --bogus"), unknown.err());
    }

    // ---- gatf merge-reports ----

    static File shard(Path dir, String name) throws Exception {
        File d = Files.createDirectories(dir.resolve(name)).toFile();
        Files.writeString(new File(d, "gatf-results.json").toPath(), "{\"summary\":{},\"tests\":[]}");
        Files.writeString(new File(d, "gatf-junit.xml").toPath(), "<testsuites tests=\"0\" failures=\"0\"></testsuites>");
        return d;
    }

    @Test
    void mergeReportsOutInEveryFormDefaultMergedReport(@TempDir Path dir) throws Exception {
        shard(dir, "s1");
        shard(dir, "s2");
        String[][] forms = { { "--out", "long" }, { "--out=eq" }, { "-o", "short" }, {} };
        String[] dests = { "long", "eq", "short", "merged-report" };
        for (int i = 0; i < forms.length; i++) {
            List<String> args = new ArrayList<String>(List.of("s1", "s2"));
            args.addAll(List.of(forms[i]));
            Io io = new Io();
            assertEquals(0, ReportMerger.run(args.toArray(new String[0]), dir.toFile(), io.out, io.err), io.err());
            File dest = dir.resolve(dests[i]).toFile();
            for (String f : new String[] { "gatf-results.json", "gatf-junit.xml", "index.html" }) {
                assertTrue(new File(dest, f).isFile(), dests[i] + "/" + f);
            }
            assertTrue(io.out().contains("into " + dest.getAbsolutePath()), io.out());
        }
        Io bad = new Io();
        assertEquals(1, ReportMerger.run(new String[] { "s1", "-o" }, dir.toFile(), bad.out, bad.err));
        assertTrue(bad.err().contains("-o needs a value"), bad.err());
    }

    // ---- gatf test short forms ----

    @Test
    void testShortGrepAndUpdateSnapshots() {
        TestCommandArgs a = TestCommandArgs.parse(new String[] { "cfg.xml", "-g", "login", "-g", "checkout", "-u" }, new File("."));
        assertEquals(List.of("login", "checkout"), a.grep);
        assertTrue(a.updateSnapshots);
        TestCommandArgs b = TestCommandArgs.parse(new String[] { "cfg.xml", "-g", "cart" }, new File("."));
        assertEquals(List.of("cart"), b.grep);
        assertEquals(null, b.updateSnapshots, "without -u the config decides");
        assertEquals(TestCommandArgs.parse(new String[] { "cfg.xml", "--grep", "x", "--update-snapshots" }, new File(".")).grep,
                TestCommandArgs.parse(new String[] { "cfg.xml", "-g", "x", "-u" }, new File(".")).grep);
        // the short forms take no "=value" (only --long=value does), and -g needs its value
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> TestCommandArgs.parse(new String[] { "cfg.xml", "-g=cart" }, new File(".")));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> TestCommandArgs.parse(new String[] { "cfg.xml", "-g" }, new File(".")));
    }
}
