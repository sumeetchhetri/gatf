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
package com.gatf.log;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.log.RunConsole.Rec;
import com.gatf.log.RunConsole.Status;
import com.gatf.order.RunOrder;

/**
 * Δ240e: {@code gatf merge-reports} keeps a Δ230 browser-start failure ({@code <error type="BrowserStartFailure">}) a
 * JUnit error, as {@link CiReports} writes it (an {@code errors} attribute only when there are any), and carries Δ236's
 * {@code summary.shuffleSeed} into the merged JSON.
 */
class ReportMergerErrorsTest {

    @TempDir
    File tmp;

    @AfterEach
    void reset() {
        RunOrder.set(null);
        RunConsole.setShard(null);
    }

    private static Rec rec(String suite, String name, Status st, String error) {
        Rec r = new Rec(suite, name, suite + " \u203a " + name);
        r.attempts.add(st);
        r.millis = 10;
        r.error = error;
        return r;
    }

    private File shard(int i, Long seed, List<Rec> recs) throws Exception {
        File d = new File(tmp, "run" + i);
        d.mkdirs();
        RunOrder.set(seed);
        RunConsole.setShard(i + "/2");
        try {
            Files.write(new File(d, "gatf-junit.xml").toPath(), CiReports.junitXml(recs, 100L).getBytes(StandardCharsets.UTF_8));
            Files.write(new File(d, "gatf-results.json").toPath(), CiReports.json(recs, 100L).getBytes(StandardCharsets.UTF_8));
        } finally {
            RunOrder.set(null);
            RunConsole.setShard(null);
        }
        return d;
    }

    private static String attr(String xml, String tag, String suite, String name) {
        String el = suite == null ? xml.replaceAll("(?s).*?(<" + tag + "\\b[^>]*>).*", "$1")
                : xml.replaceAll("(?s).*?(<" + tag + "\\b[^>]*name=\"" + java.util.regex.Pattern.quote(suite) + "\"[^>]*>).*", "$1");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\s" + name + "=\"(\\d+)\"").matcher(el);
        return m.find() ? m.group(1) : null;
    }

    @Test
    void aBrowserStartFailureStaysAJunitErrorAfterTheMerge() throws Exception {
        String startFail = com.gatf.selenium.BrowserStartFailure.PREFIX + "chrome binary not found";
        File a = shard(1, null, List.of(rec("a.sel", "[chrome]", Status.FAILED, startFail), rec("b.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, null, List.of(rec("c.sel", "[chrome]", Status.FAILED, "assert failed"), rec("d.sel", "[chrome]", Status.PASSED, null)));
        String one = Files.readString(new File(a, "gatf-junit.xml").toPath());
        assertThat(attr(one, "testsuites", null, "errors")).as("CiReports itself: %s", one).isEqualTo("1");

        File dest = new File(tmp, "merged");
        ReportMerger.Summary s = ReportMerger.merge(List.of(a, b), dest);
        String xml = Files.readString(new File(dest, "gatf-junit.xml").toPath());
        assertThat(xml).contains("type=\"BrowserStartFailure\"");
        assertThat(attr(xml, "testsuites", null, "errors")).as(xml).isEqualTo("1");
        assertThat(attr(xml, "testsuites", null, "failures")).as(xml).isEqualTo("1");
        assertThat(attr(xml, "testsuite", "a.sel", "errors")).as(xml).isEqualTo("1");
        assertThat(attr(xml, "testsuite", "a.sel", "failures")).as(xml).isEqualTo("0");
        assertThat(attr(xml, "testsuite", "c.sel", "failures")).as(xml).isEqualTo("1");
        assertThat(attr(xml, "testsuite", "c.sel", "errors")).as("no errors attribute without errors: %s", xml).isNull();
        assertThat(attr(xml, "testsuite", "b.sel", "errors")).as(xml).isNull();
        assertThat(s.junitFailures).isEqualTo(1);
        assertThat(s.junitErrors).isEqualTo(1);
    }

    @Test
    void noErrorsAttributeWhenNoShardHasOne() throws Exception {
        File a = shard(1, null, List.of(rec("a.sel", "[chrome]", Status.FAILED, "x")));
        File b = shard(2, null, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        String xml = Files.readString(new File(dest, "gatf-junit.xml").toPath());
        assertThat(xml).doesNotContain("errors=");
    }

    @Test
    void onlyABrowserStartFailureStillFailsTheMergeExitCode() throws Exception {
        File a = shard(1, null, List.of(rec("a.sel", "[chrome]", Status.FAILED, com.gatf.selenium.BrowserStartFailure.PREFIX + "grid down")));
        new File(a, "gatf-results.json").delete();   // JUnit only: the JSON cannot carry the failure
        File b = shard(2, null, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int rc = ReportMerger.run(new String[] { a.getPath(), b.getPath(), "-o", new File(tmp, "m").getPath() }, tmp,
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(out, true, StandardCharsets.UTF_8));
        assertThat(rc).as(out.toString(StandardCharsets.UTF_8)).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theShuffleSeedIsKeptWhenEveryShardHasTheSameOne() throws Exception {
        File a = shard(1, 42L, List.of(rec("a.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, 42L, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        Map<String, Object> m = new ObjectMapper().readValue(new File(dest, "gatf-results.json"), Map.class);
        Map<String, Object> summary = (Map<String, Object>) m.get("summary");
        assertThat(((Number) summary.get("shuffleSeed")).longValue()).isEqualTo(42L);
        assertThat(summary).doesNotContainKey("shuffleSeeds");
    }

    @Test
    @SuppressWarnings("unchecked")
    void differentSeedsAreListedPerShard() throws Exception {
        File a = shard(1, 42L, List.of(rec("a.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, 7L, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        Map<String, Object> summary = (Map<String, Object>) new ObjectMapper().readValue(new File(dest, "gatf-results.json"), Map.class).get("summary");
        assertThat(summary).doesNotContainKey("shuffleSeed");
        Map<String, Object> seeds = (Map<String, Object>) summary.get("shuffleSeeds");
        assertThat(seeds).hasSize(2);
        assertThat(seeds.values().stream().map(v -> ((Number) v).longValue())).containsExactly(42L, 7L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aShardWithoutASeedMeansTheSeedsDiffer() throws Exception {
        File a = shard(1, 42L, List.of(rec("a.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, null, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        Map<String, Object> summary = (Map<String, Object>) new ObjectMapper().readValue(new File(dest, "gatf-results.json"), Map.class).get("summary");
        assertThat(summary).doesNotContainKey("shuffleSeed");
        assertThat((Map<String, Object>) summary.get("shuffleSeeds")).hasSize(2).containsValue(null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aJunitOnlyShardHasNoKnownSeed() throws Exception {
        File a = shard(1, 42L, List.of(rec("a.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, 42L, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        new File(b, "gatf-results.json").delete();
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        Map<String, Object> summary = (Map<String, Object>) new ObjectMapper().readValue(new File(dest, "gatf-results.json"), Map.class).get("summary");
        assertThat(summary).doesNotContainKey("shuffleSeed");
        assertThat((Map<String, Object>) summary.get("shuffleSeeds")).hasSize(2).containsValue(null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void noSeedNoKey() throws Exception {
        File a = shard(1, null, List.of(rec("a.sel", "[chrome]", Status.PASSED, null)));
        File b = shard(2, null, List.of(rec("b.sel", "[chrome]", Status.PASSED, null)));
        File dest = new File(tmp, "merged");
        ReportMerger.merge(List.of(a, b), dest);
        Map<String, Object> summary = (Map<String, Object>) new ObjectMapper().readValue(new File(dest, "gatf-results.json"), Map.class).get("summary");
        assertThat(summary).doesNotContainKeys("shuffleSeed", "shuffleSeeds");
    }
}
