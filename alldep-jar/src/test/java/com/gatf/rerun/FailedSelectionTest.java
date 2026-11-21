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
package com.gatf.rerun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.TestFilter;

/** Δ235: FailedSelection over fixture reports (results JSON and JUnit XML). */
class FailedSelectionTest {

    static Path fixture(String name) throws Exception {
        return Paths.get(FailedSelectionTest.class.getResource("/rerun/" + name).toURI());
    }

    static List<String> titles(FailedSelection s) {
        List<String> out = new ArrayList<String>();
        for (FailedSelection.Item it : s.items) out.add(it.title());
        return out;
    }

    @Test
    void jsonSelectsFailedTestsOnlyNotFlakyWarnedOrSkipped() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.FAILED);
        assertEquals("json", s.format);
        assertEquals(11, s.total);
        assertEquals(Arrays.asList("users.xml › Get user", "orders.xml › List (page 2)", "[chrome] › ui/shop.sel",
                "[chrome] › ui/shop.sel › cart (1)"), titles(s));
        assertEquals(Arrays.asList("ui/shop.sel"), s.scripts());
        assertEquals(Arrays.asList("users.xml", "orders.xml"), s.apiFiles());
        // the failing subtest also fails its script's row: one UI test, not two
        assertEquals(3, s.count());
        assertTrue(s.describe().startsWith("3 failed tests (2 API cases, 1 UI script) from "), s.describe());
    }

    @Test
    void warnedModeAlsoSelectsWarnedAndPreRenameDegradedTests() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.WARNED);
        assertTrue(titles(s).contains("[chrome] › ui/profile.sel"), titles(s).toString());
        assertEquals(5, s.items.size());
        assertTrue(s.describe().contains("failed or warned"));
    }

    @Test
    void modeParsing() {
        assertEquals(FailedSelection.Mode.FAILED, FailedSelection.Mode.of(null));
        assertEquals(FailedSelection.Mode.FAILED, FailedSelection.Mode.of(" Failed "));
        assertEquals(FailedSelection.Mode.WARNED, FailedSelection.Mode.of("warned"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FailedSelection.Mode.of("degraded"));
        assertTrue(e.getMessage().contains("failed or warned"));
    }

    @Test
    void subtestRowsKeepTheFailedAndNotRunSubtestsOfAScript() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.FAILED);
        Map<String, Set<String>> rows = s.subtestRows();
        assertEquals(Collections.singleton("ui/shop.sel"), rows.keySet());
        // cart failed, checkout never ran after it; search passed
        assertEquals(new LinkedHashSet<String>(Arrays.asList("cart (1)", "checkout")), rows.get("ui/shop.sel"));
    }

    @Test
    void aScriptRowWithNoFailedSubtestMeansTheWholeScript() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.WARNED);
        assertTrue(s.subtestRows().get("ui/profile.sel").isEmpty());
    }

    @Test
    void focusPatternsMatchExactlyTheSelectedTitlesAsTestFilterBuildsThem() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.FAILED);
        TestFilter f = new TestFilter(null, null, null).focusing(s.focusPatterns());
        assertTrue(f.matches(TestFilter.apiTitle("users.xml", "Get user", null)));
        assertTrue(f.matches(TestFilter.apiTitle("users.xml", "Get user", "needs @smoke data")));   // description tags appended
        assertFalse(f.matches(TestFilter.apiTitle("users.xml", "Get users", null)));                // a longer name is another case
        assertFalse(f.matches(TestFilter.apiTitle("users.xml", "Get user x", null)));
        assertFalse(f.matches(TestFilter.apiTitle("other/users.xml", "Get user", null)));
        assertTrue(f.matches(TestFilter.apiTitle("orders.xml", "List (page 2)", null)));            // regex metacharacters are literal
        assertFalse(f.matches(TestFilter.apiTitle("orders.xml", "List page 2", null)));
        assertTrue(f.matches(TestFilter.selTitle("ui/shop.sel", Arrays.asList("@checkout"))));
        assertFalse(f.matches(TestFilter.selTitle("ui/shop.sel.bak", null)));
        assertFalse(f.matches(TestFilter.selTitle("old/ui/shop.sel", null)));
        assertFalse(f.matches(TestFilter.selTitle("ui/login.sel", null)));
        for (String p : s.focusPatterns()) {
            for (char c : p.toCharArray()) assertTrue(c < 128 || c == '›', "command-line safe: " + p);
        }
    }

    @Test
    void anApiFileInASubfolderMatchesWithEitherSeparator(@TempDir Path dir) throws Exception {
        String js = "{\"tests\": [{\"suite\": \"sub\\\\a.xml\", \"name\": \"x\", \"status\": \"failed\"}]}";
        FailedSelection s = FailedSelection.read(Files.write(dir.resolve("r.json"), js.getBytes(StandardCharsets.UTF_8)), FailedSelection.Mode.FAILED);
        TestFilter f = new TestFilter(null, null, null).focusing(s.focusPatterns());
        assertTrue(f.matches(TestFilter.apiTitle("sub\\a.xml", "x", null)), "Windows: the title keeps the OS separator");
        assertTrue(f.matches(TestFilter.apiTitle("sub/a.xml", "x", null)));
        assertFalse(f.matches(TestFilter.apiTitle("subXa.xml", "x", null)));
    }

    @Test
    void focusAndsWithTheUsersGrep() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-mixed.json"), FailedSelection.Mode.FAILED);
        TestFilter f = new TestFilter(Arrays.asList("orders"), null, null).focusing(s.focusPatterns());
        assertTrue(f.matches(TestFilter.apiTitle("orders.xml", "List (page 2)", null)));
        assertFalse(f.matches(TestFilter.apiTitle("users.xml", "Get user", null)));
    }

    @Test
    void junitFailuresErrorsAndWarnedStatuses() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("junit-mixed.xml"), FailedSelection.Mode.FAILED);
        assertEquals("junit", s.format);
        assertEquals(7, s.total);
        // <failure type="degraded"> (a strict --fail-on-degraded run) is a warned test, not a failed one
        assertEquals(Arrays.asList("users.xml › Get user", "[chrome] › ui/profile.sel › edit (1)"), titles(s));
        assertEquals(Arrays.asList("ui/profile.sel"), s.scripts());   // backslashes normalised
        assertEquals(new LinkedHashSet<String>(Arrays.asList("edit (1)", "delete")), s.subtestRows().get("ui/profile.sel"));

        FailedSelection w = FailedSelection.read(fixture("junit-mixed.xml"), FailedSelection.Mode.WARNED);
        assertEquals(Arrays.asList("users.xml › Get user", "[chrome] › ui/profile.sel", "[chrome] › ui/profile.sel › edit (1)",
                "[chrome] › ui/profile.sel › strict (1)"), titles(w));
    }

    @Test
    void aGreenReportSelectsNothing() throws Exception {
        FailedSelection s = FailedSelection.read(fixture("results-green.json"), FailedSelection.Mode.WARNED);
        assertTrue(s.isEmpty());
        assertEquals(0, s.count());
        assertTrue(s.focusPatterns().isEmpty());
    }

    @Test
    void missingAndMalformedReports(@TempDir Path dir) throws Exception {
        assertThrows(NoSuchFileException.class, () -> FailedSelection.read(dir.resolve("gatf-results.json"), FailedSelection.Mode.FAILED));
        Path bad = Files.write(dir.resolve("gatf-results.json"), "{ not json".getBytes(StandardCharsets.UTF_8));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FailedSelection.read(bad, FailedSelection.Mode.FAILED));
        assertTrue(e.getMessage().contains("not a GATF results JSON"), e.getMessage());
        Path other = Files.write(dir.resolve("other.json"), "{\"a\": 1}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> FailedSelection.read(other, FailedSelection.Mode.FAILED));
        Path html = Files.write(dir.resolve("report.xml"), "<html><body/></html>".getBytes(StandardCharsets.UTF_8));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> FailedSelection.read(html, FailedSelection.Mode.FAILED)).getMessage().contains("root <html>"));
    }

    @Test
    void junitWithADoctypeIsRefusedSoNoEntityIsExpanded(@TempDir Path dir) throws Exception {
        Path secret = Files.write(dir.resolve("secret.txt"), "TOPSECRET".getBytes(StandardCharsets.UTF_8));
        String xml = "<?xml version=\"1.0\"?>\n<!DOCTYPE testsuites [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]>\n"
                + "<testsuites><testsuite name=\"a.xml\"><testcase name=\"&x;\" classname=\"a.xml\"><failure/></testcase></testsuite></testsuites>";
        Path j = Files.write(dir.resolve("gatf-junit.xml"), xml.getBytes(StandardCharsets.UTF_8));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> FailedSelection.read(j, FailedSelection.Mode.FAILED));
        assertFalse(e.getMessage().contains("TOPSECRET"));
    }

    @Test
    void aMergedShardReportListingATestTwiceSelectsItOnce(@TempDir Path dir) throws Exception {
        String js = "{\"tests\": [{\"suite\": \"a.xml\", \"name\": \"x\", \"status\": \"failed\"}, {\"suite\": \"a.xml\", \"name\": \"x\", \"status\": \"failed\"},"
                + " {\"suite\": \"a.xml\", \"name\": \"y\", \"status\": \"timedOut\"}]}";
        Path p = Files.write(dir.resolve("gatf-results.json"), ("﻿" + js).getBytes(StandardCharsets.UTF_8));
        FailedSelection s = FailedSelection.read(p, FailedSelection.Mode.FAILED);
        assertEquals(2, s.items.size());
        assertEquals(2, s.count());
    }

    @Test
    void subtestNamesLoseOnlyTheBrowserPrefix() {
        assertEquals("login (1)", FailedSelection.subtestOf("[chrome] login (1)"));
        assertEquals("a [b] (1)", FailedSelection.subtestOf("[firefox] a [b] (1)"));
        assertEquals(null, FailedSelection.subtestOf("[chrome]"));
        assertEquals(null, FailedSelection.subtestOf("[chrome] -"));
    }

    @Test
    void sameSubtestFailingInTwoBrowsersCountsPerBrowser(@TempDir Path dir) throws Exception {
        String js = "{\"tests\": [{\"suite\": \"s.sel\", \"name\": \"[chrome]\", \"status\": \"failed\"}, {\"suite\": \"s.sel\", \"name\": \"[chrome] a (1)\", \"status\": \"failed\"},"
                + " {\"suite\": \"s.sel\", \"name\": \"[firefox]\", \"status\": \"failed\"}, {\"suite\": \"s.sel\", \"name\": \"[firefox] a (1)\", \"status\": \"failed\"}]}";
        FailedSelection s = FailedSelection.read(Files.write(dir.resolve("r.json"), js.getBytes(StandardCharsets.UTF_8)), FailedSelection.Mode.FAILED);
        assertEquals(2, s.count());
        assertEquals(Collections.singleton("a (1)"), s.subtestRows().get("s.sel"));
    }
}
