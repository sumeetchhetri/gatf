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
package com.gatf.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.matrix.MatrixResults;
import com.gatf.executor.matrix.MatrixRow;
import com.gatf.executor.matrix.MatrixSpec;
import com.gatf.log.ReportMerger;

/**
 * Δ175 (Δ190a): {@code gatf docs --data-rows expand} expands cases into one per matrix row from a matrix run's merged
 * {@code gatf-results.json}: records that carry {@code matrixRow} are matched by their row label; {@code table} keeps one case and shows
 * the rows as run-matrix columns.
 */
class MatrixRunRowsTest {

    @TempDir
    Path dir;

    private static TestDoc doc(String type, String source, String name) {
        TestDoc d = new TestDoc();
        d.type = type;
        d.source = source;
        d.name = name;
        d.title = name == null ? source : name;
        d.module = TestDocsGenerator.module(source);
        return d;
    }

    /** A real matrix-run output: rows tagged by MatrixResults and merged by ReportMerger, as gatf test --matrix does. */
    private Path matrixRun() throws Exception {
        MatrixSpec spec = MatrixSpec.parse("{\"profiles\":[\"dev\",\"staging\"],\"data\":{\"rows\":[{\"u\":\"a\"},{\"u\":\"b\"}]}}", dir.toFile(), dir.toFile(), null);
        List<MatrixRow> rows = spec.expand();
        File out = dir.resolve("out").toFile();
        List<File> dirs = new ArrayList<File>();
        for (MatrixRow r : rows) {
            File rd = new File(out, "matrix/" + r.dirName());
            rd.mkdirs();
            boolean fail = r.id.equals("staging.r2");
            Files.writeString(new File(rd, "gatf-results.json").toPath(), "{\"summary\":{\"total\":1},\"tests\":["
                    + "{\"suite\":\"ui/pay.sel\",\"name\":\"[chrome] card\",\"title\":\"t\",\"status\":\"" + (fail ? "failed" : "passed") + "\",\"error\":"
                    + (fail ? "\"boom\"" : "null") + "}]}");
            MatrixResults.tag(rd, r, fail ? 1 : 0, 1);
            dirs.add(rd);
        }
        ReportMerger.merge(dirs, out, null);
        return out.toPath().resolve("gatf-results.json");
    }

    @Test
    void expandGivesOneCasePerMatrixRowWithItsStatus() throws Exception {
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir.resolve("docs");
        o.resultsFile = matrixRun();
        o.dataRows = "expand";
        List<TestDoc> docs = new ArrayList<TestDoc>(List.of(doc("UI", "ui/pay.sel", "card"), doc("UI", "ui/other.sel", "x")));
        TestDocsGenerator.Model md = TestDocsGenerator.model(docs, o);
        assertThat(md.docs).extracting(d -> d.title + "=" + d.status).containsExactly(
                "card [dev/chrome/row 1]=passed", "card [dev/chrome/row 2]=passed",
                "card [staging/chrome/row 1]=passed", "card [staging/chrome/row 2]=failed",
                "x=not run");
        // stable, distinct ids per row (derived from the variant, not the position)
        assertThat(md.docs.subList(0, 4)).extracting(d -> d.id).doesNotHaveDuplicates();
        List<String> before = new ArrayList<String>();
        for (TestDoc d : md.docs) before.add(d.id);
        List<TestDoc> reordered = new ArrayList<TestDoc>(List.of(doc("UI", "ui/other.sel", "x"), doc("UI", "ui/pay.sel", "card")));
        List<String> after = new ArrayList<String>();
        for (TestDoc d : TestDocsGenerator.model(reordered, o).docs) after.add(d.id);
        assertThat(after).containsExactlyInAnyOrderElementsOf(before);
        assertThat(md.runMatrix.get(0)).containsExactly("Test Case ID", "Title", "dev/chrome/row 1", "dev/chrome/row 2", "staging/chrome/row 1", "staging/chrome/row 2");
    }

    @Test
    void tableKeepsOneCaseAndShowsRowsAsRunMatrixColumns() throws Exception {
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir.resolve("docs");
        o.resultsFile = matrixRun();
        TestDocsGenerator.Model md = TestDocsGenerator.model(new ArrayList<TestDoc>(List.of(doc("UI", "ui/pay.sel", "card"))), o);
        assertThat(md.docs).hasSize(1);
        assertThat(md.docs.get(0).status).isEqualTo("failed");
        assertThat(md.runMatrix.get(0)).hasSize(6);
        assertThat(md.runMatrix.get(1)).endsWith("passed", "passed", "passed", "failed");
    }

    @Test
    void aNormalRunGivesNoMatrixRows() throws Exception {
        Path res = dir.resolve("plain.json");
        Files.writeString(res, "{\"tests\":[{\"suite\":\"ui/pay.sel\",\"name\":\"[chrome] card\",\"status\":\"passed\"}]}");
        assertThat(MatrixRunRows.fromResults(res)).isSameAs(DataRows.MatrixRows.NONE);
        assertThat(MatrixRunRows.fromResults(dir.resolve("missing.json"))).isSameAs(DataRows.MatrixRows.NONE);
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir.resolve("docs");
        o.resultsFile = res;
        o.dataRows = "expand";
        assertThat(TestDocsGenerator.model(new ArrayList<TestDoc>(List.of(doc("UI", "ui/pay.sel", "card"))), o).docs).hasSize(1);
    }

    @Test
    void namedMatrixAxesKeepRowsApartAsVariants() throws Exception {
        // Δ218: rows that differ only by a named axis are two variants, spelled like the row's label
        List<MatrixRow> rows = MatrixSpec.parse("{\"profiles\":[\"dev\"],\"axes\":{\"client\":[\"web\",\"partner\"]},\"data\":{\"rows\":[{\"p\":\"1\"}]}}",
                dir.toFile(), dir.toFile(), null).expand();
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        List<String> variants = new ArrayList<String>();
        for (MatrixRow r : rows) {
            String json = "{\"suite\":\"s\",\"name\":\"n\",\"profile\":\"dev\",\"axes\":{\"client\":\"" + r.axes.get("client") + "\"},\"row\":\"" + r.dataKey + "\"}";
            String v = TestDocsGenerator.variant(om.readTree(json));
            assertThat(v).isEqualTo(r.label);
            variants.add(v);
        }
        assertThat(variants).containsExactly("dev/client=web/row 1", "dev/client=partner/row 1");
        assertThat(TestDocsGenerator.variant(om.readTree("{\"name\":\"n\",\"axes\":{\"os\":\"mac\"}}"))).isEqualTo("os=mac");
    }
}
