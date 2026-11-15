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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.core.type.TypeReference;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;

/** Δ240: every {@code gatf import} flag, through {@link ImportCli#run} as {@code GatfCli} calls it. */
class Delta240ImportCliFlagsTest {

    static final String CURL = "curl https://a.example.test/users\ncurl https://b.example.test/orders\ncurl https://b.example.test/items\n";

    private ByteArrayOutputStream out, err;

    private int run(Path cwd, String... args) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return ImportCli.run(args, cwd.toFile(), new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() { return out.toString(StandardCharsets.UTF_8); }
    private String err() { return err.toString(StandardCharsets.UTF_8); }

    private static void copy(String res, Path to) throws Exception {
        try (InputStream in = Delta240ImportCliFlagsTest.class.getResourceAsStream("/imports/" + res)) {
            Files.write(to, in.readAllBytes());
        }
    }

    static List<TestCase> cases(Path xml) throws Exception {
        return WorkflowContextHandler.XOM.readValue(xml.toFile(), new TypeReference<List<TestCase>>() {});
    }

    @Test
    void outAndItsShortFormNameTheFile(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("calls.txt"), CURL);
        assertEquals(0, run(dir, "curl", "calls.txt", "--out", "sub/long.xml"), err());
        assertEquals(3, cases(dir.resolve("sub/long.xml")).size());
        assertTrue(out().contains("long.xml"), out());
        assertEquals(0, run(dir, "curl", "calls.txt", "-o", "short.xml"), err());
        assertEquals(3, cases(dir.resolve("short.xml")).size());
        assertEquals(1, run(dir, "curl", "calls.txt", "-o"));
        assertTrue(err().contains("-o needs a value"), err());
    }

    @Test
    void nameSetsTheDefaultFileName(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("calls.txt"), CURL);
        assertEquals(0, run(dir, "curl", "calls.txt"), err());
        String byDefault = out();
        assertEquals(0, run(dir, "curl", "calls.txt", "--name", "shop api"), err());
        String named = out();
        assertFalse(byDefault.equals(named), "the name changes the output file");
        assertTrue(named.matches("(?s).*Imported 3 test case\\(s\\) → .*shop.*"), named);
        assertTrue(byDefault.matches("(?s).*Imported 3 test case\\(s\\) → .*calls.*"), byDefault);
    }

    @Test
    void filterKeepsOnlyMatchingUrls(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("calls.txt"), CURL);
        assertEquals(0, run(dir, "curl", "calls.txt", "--filter", "b\\.example\\.test/orders", "-o", "f.xml"), err());
        List<TestCase> tcs = cases(dir.resolve("f.xml"));
        assertEquals(1, tcs.size());
        assertTrue((tcs.get(0).getBaseUrl() + tcs.get(0).getUrl()).contains("orders"), tcs.get(0).getUrl());
        assertTrue(out().contains("filtered=2"), out());
        // Δ240 finding: curl and postman ignored --filter (only har and flow applied it)
        Files.writeString(dir.resolve("p.json"), "{\"info\":{\"name\":\"p\"},\"item\":[{\"name\":\"a\",\"request\":\"https://a.example.test/users\"},"
                + "{\"name\":\"b\",\"request\":\"https://b.example.test/orders\"}]}");
        assertEquals(0, run(dir, "postman", "p.json", "--filter", "/users$", "-o", "p.xml"), err());
        assertEquals(1, cases(dir.resolve("p.xml")).size());
        assertEquals(1, run(dir, "curl", "calls.txt", "--filter", "nomatch", "-o", "none.xml"));
        assertTrue(err().contains("nothing to import"), err());
        assertEquals(1, run(dir, "curl", "calls.txt", "--filter", "(", "-o", "bad.xml"));
        assertTrue(err().contains("--filter is not a valid regular expression"), err());
        // har keeps its own filtering (unchanged)
        copy("recording.har", dir.resolve("r.har"));
        assertEquals(0, run(dir, "har", "r.har", "--filter", "/login", "-o", "h.xml"), err());
        assertEquals(1, cases(dir.resolve("h.xml")).size());
    }

    @Test
    void forceAndItsShortFormOverwriteOtherwiseExit1(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("calls.txt"), CURL);
        Files.writeString(dir.resolve("o.xml"), "keep");
        assertEquals(1, run(dir, "curl", "calls.txt", "-o", "o.xml"));
        assertTrue(err().contains("exists (use --force to overwrite)"), err());
        assertEquals("keep", Files.readString(dir.resolve("o.xml")));
        assertEquals(0, run(dir, "curl", "calls.txt", "-o", "o.xml", "--force"), err());
        assertEquals(3, cases(dir.resolve("o.xml")).size());
        Files.writeString(dir.resolve("o.xml"), "keep");
        assertEquals(0, run(dir, "curl", "calls.txt", "-o", "o.xml", "-f"), err());
        assertEquals(3, cases(dir.resolve("o.xml")).size());
    }

    @Test
    void negativeAddsNegativeOpenApiCases(@TempDir Path dir) throws Exception {
        copy("openapi/petstore-v3.yaml", dir.resolve("pet.yaml"));
        assertEquals(0, run(dir, "openapi", "pet.yaml", "-o", "plain.xml"), err());
        assertEquals(0, run(dir, "openapi", "pet.yaml", "-o", "neg.xml", "--negative"), err());
        List<TestCase> plain = cases(dir.resolve("plain.xml")), neg = cases(dir.resolve("neg.xml"));
        long negatives = neg.stream().filter(t -> String.valueOf(t.getDescription()).contains("@negative")).count();
        assertTrue(negatives > 0, "no @negative case");
        assertEquals(0, plain.stream().filter(t -> String.valueOf(t.getDescription()).contains("@negative")).count());
        assertEquals(plain.size() + negatives, neg.size());
        // ignored by the other types
        Files.writeString(dir.resolve("calls.txt"), CURL);
        assertEquals(0, run(dir, "curl", "calls.txt", "-o", "c.xml", "--negative"), err());
        assertEquals(3, cases(dir.resolve("c.xml")).size());
    }

    @Test
    void flowLoadFlagsReachEveryStepsPerfConfig(@TempDir Path dir) throws Exception {
        copy("recording.har", dir.resolve("network.har"));
        assertEquals(0, run(dir, "flow", "network.har", "--users", "7", "--duration", "45s", "--rate", "20", "--engine", "wrk2", "-o", "load.xml"), err());
        List<TestCase> tcs = cases(dir.resolve("load.xml"));
        assertFalse(tcs.isEmpty());
        for (TestCase tc : tcs) {
            assertEquals("wrk2", tc.getPerfConfig().getType(), tc.getName());
            assertEquals(7, tc.getPerfConfig().getConnections());
            assertEquals(45, tc.getPerfConfig().getDurationSeconds());
            assertEquals(20, tc.getPerfConfig().getRate());
        }
        String o = out();
        assertTrue(o.contains("concurrentUserSimulationNum=7") && o.contains("loadTestingTime=45000"), o);
        assertTrue(Files.isRegularFile(dir.resolve("load.users.xml")) || o.contains("also wrote"), o);
    }

    @Test
    void flowDefaultsToWperfkAndRejectsBadValues(@TempDir Path dir) throws Exception {
        copy("recording.har", dir.resolve("network.har"));
        assertEquals(0, run(dir, "flow", "network.har", "-o", "d.xml"), err());
        for (TestCase tc : cases(dir.resolve("d.xml"))) assertEquals("wperfk", tc.getPerfConfig().getType());
        assertEquals(0, run(dir, "flow", "network.har", "-o", "v.xml", "--engine", "VEGETA", "--users", "3"), err());
        for (TestCase tc : cases(dir.resolve("v.xml"))) {
            assertEquals("vegeta", tc.getPerfConfig().getType());
            assertEquals(3, tc.getPerfConfig().getConnections());
        }
        assertEquals(1, run(dir, "flow", "network.har", "-o", "x1.xml", "--engine", "jmeter"));
        assertTrue(err().contains("engine must be one of"), err());
        assertEquals(1, run(dir, "flow", "network.har", "-o", "x2.xml", "--users", "lots"));
        assertTrue(err().contains("users must be a number"), err());
        assertEquals(1, run(dir, "flow", "network.har", "-o", "x3.xml", "--duration", "0"));
        assertTrue(err().contains("duration must be"), err());
        assertEquals(1, run(dir, "flow", "network.har", "-o", "x4.xml", "--rate", "-1"));
        assertTrue(err().contains("rate must be"), err());
        assertFalse(Files.exists(dir.resolve("x1.xml")) || Files.exists(dir.resolve("x2.xml")) || Files.exists(dir.resolve("x3.xml")) || Files.exists(dir.resolve("x4.xml")));
    }

    @Test
    void unknownOptionsAndMissingInputsExit1WithUsage(@TempDir Path dir) {
        assertEquals(1, run(dir, "curl", "nope.txt"));
        assertTrue(err().contains("input not found") && err().contains("usage: gatf import"), err());
        assertEquals(1, run(dir, "curl", "x.txt", "--bogus"));
        assertTrue(err().contains("unknown option --bogus"), err());
        assertEquals(1, run(dir, "curl"));
        assertTrue(err().contains("type and input file are required"), err());
    }
}
