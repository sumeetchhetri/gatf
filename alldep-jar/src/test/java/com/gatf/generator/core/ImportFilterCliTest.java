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

import com.gatf.executor.core.TestCase;

/**
 * Δ240e: {@code gatf import --filter} for openapi, swagger, jmeter and playwright, through {@link ImportCli#run} as
 * {@code GatfCli} calls it (it was ignored for those four). API types: a regex find on each case's full URL, with the
 * {@code filtered} stat; playwright: on the test title (describe titles joined by " / ").
 */
class ImportFilterCliTest {

    private ByteArrayOutputStream out, err;

    private int run(Path cwd, String... args) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return ImportCli.run(args, cwd.toFile(), new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() { return out.toString(StandardCharsets.UTF_8); }
    private String err() { return err.toString(StandardCharsets.UTF_8); }

    private static void copy(String res, Path to) throws Exception {
        try (InputStream in = ImportFilterCliTest.class.getResourceAsStream("/imports/" + res)) {
            Files.write(to, in.readAllBytes());
        }
    }

    private static String full(TestCase tc) {
        return (tc.getBaseUrl() == null ? "" : tc.getBaseUrl()) + tc.getUrl();
    }

    private void apiType(Path dir, String type, String file, String filter) throws Exception {
        assertEquals(0, run(dir, type, file, "-o", "all.xml", "--force"), err());
        List<TestCase> all = Delta240ImportCliFlagsTest.cases(dir.resolve("all.xml"));
        long matching = all.stream().filter(t -> java.util.regex.Pattern.compile(filter).matcher(full(t)).find()).count();
        assertTrue(matching > 0 && matching < all.size(), type + ": the fixture has matching and other cases (" + matching + "/" + all.size() + ")");

        assertEquals(0, run(dir, type, file, "--filter", filter, "-o", "some.xml", "--force"), err());
        List<TestCase> some = Delta240ImportCliFlagsTest.cases(dir.resolve("some.xml"));
        assertEquals(matching, some.size(), type + ": only the matching cases");
        for (TestCase t : some) assertTrue(java.util.regex.Pattern.compile(filter).matcher(full(t)).find(), full(t));
        assertTrue(out().contains("filtered=" + (all.size() - matching)), out());

        assertEquals(1, run(dir, type, file, "--filter", "no-such-path-anywhere", "-o", "none.xml", "--force"));
        assertTrue(err().contains("nothing to import"), err());
        assertFalse(Files.exists(dir.resolve("none.xml")));
        assertEquals(1, run(dir, type, file, "--filter", "(", "-o", "bad.xml", "--force"));
        assertTrue(err().contains("--filter is not a valid regular expression"), err());
    }

    @Test
    void openapiAppliesTheFilter(@TempDir Path dir) throws Exception {
        copy("openapi/petstore-v3.yaml", dir.resolve("petstore-v3.yaml"));
        apiType(dir, "openapi", "petstore-v3.yaml", "/store/");
        // the full URL: the spec's server origin is in front of each case's path
        assertEquals(0, run(dir, "openapi", "petstore-v3.yaml", "--filter", "^https://petstore3\\.swagger\\.io/.*/store/", "-o", "host.xml", "--force"), err());
        assertEquals(Delta240ImportCliFlagsTest.cases(dir.resolve("some.xml")).size(), Delta240ImportCliFlagsTest.cases(dir.resolve("host.xml")).size());
    }

    @Test
    void swaggerAppliesTheFilter(@TempDir Path dir) throws Exception {
        copy("openapi/petstore-v2.json", dir.resolve("petstore-v2.json"));
        apiType(dir, "swagger", "petstore-v2.json", "/user");
    }

    @Test
    void jmeterAppliesTheFilter(@TempDir Path dir) throws Exception {
        copy("sample-plan.jmx", dir.resolve("plan.jmx"));
        apiType(dir, "jmeter", "plan.jmx", "/api/users");
        // the filtered-out login sampler's own assertions/extractors are not reported as unconverted
        assertEquals(0, run(dir, "jmeter", "plan.jmx", "--filter", "/api/users", "-o", "u.xml", "--force"), err());
        assertFalse(out().contains("/auth/login"), out());
    }

    @Test
    void playwrightFiltersOnTheTestTitle(@TempDir Path dir) throws Exception {
        copy("login.spec.ts", dir.resolve("login.spec.ts"));
        assertEquals(0, run(dir, "playwright", "login.spec.ts", "-o", "all.sel"), err());
        String all = Files.readString(dir.resolve("all.sel"));
        assertTrue(all.contains("walk-in registration") && all.contains("user can sign in"), all);

        assertEquals(0, run(dir, "playwright", "login.spec.ts", "--filter", "walk-in", "-o", "one.sel"), err());
        String one = Files.readString(dir.resolve("one.sel"));
        assertTrue(one.contains("subtest \"walk-in registration\""), one);
        assertFalse(one.contains("user can sign in"), one);
        assertTrue(out().contains("filtered=1"), out());

        assertEquals(1, run(dir, "playwright", "login.spec.ts", "--filter", "no-such-test", "-o", "none.sel"));
        assertTrue(err().contains("nothing to import"), err());
        assertEquals(1, run(dir, "playwright", "login.spec.ts", "--filter", "[", "-o", "bad.sel"));
        assertTrue(err().contains("--filter is not a valid regular expression"), err());
    }

    @Test
    void aPlaywrightFileWithoutTestWrappersIsOneTestNamedByTheSuite(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("flow.spec.ts"), "await page.goto('https://example.test/');\n");
        assertEquals(1, run(dir, "playwright", "flow.spec.ts", "--filter", "checkout", "-o", "x.sel"));
        assertTrue(err().contains("nothing to import"), err());
        assertEquals(0, run(dir, "playwright", "flow.spec.ts", "--filter", "flow", "-o", "y.sel"), err());
    }

    @Test
    void theCliUsageDoesNotPromiseAUrlOnlyFilter() {
        assertFalse(ImportCli.USAGE.contains("<url-regex>"), ImportCli.USAGE);
        assertTrue(ImportCli.USAGE.contains("--filter <regex>"), ImportCli.USAGE);
    }
}
