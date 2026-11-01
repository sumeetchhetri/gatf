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
package com.gatf.executor.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfWriter;
import com.itextpdf.layout.Document;
import com.itextpdf.layout.element.Table;

import au.com.bytecode.opencsv.CSVWriter;

class SelReportRowsTest {

    private final List<String> keys = Arrays.asList("login (1)", "login (1) [logged in]", "row [a] (2)", "row [a] (2) [ok]", "null [top]", "x [y]");

    @Test
    void scriptRowIsTheWholeScript() {
        assertThat(SelReportRows.name("-", keys)).isEqualTo("(whole script)");
        assertThat(SelReportRows.status("-", keys, true)).isEqualTo("SUCCESS");
        assertThat(SelReportRows.status("-", keys, false)).isEqualTo("FAILED");
    }

    @Test
    void checkpointsAreChecksOfTheirSubtest() {
        assertThat(SelReportRows.name("login (1) [logged in]", keys)).isEqualTo("login (1) › check: logged in");
        assertThat(SelReportRows.status("login (1) [logged in]", keys, true)).isEqualTo("SUCCESS");
        assertThat(SelReportRows.status("login (1) [logged in]", keys, false)).isEqualTo("WARNING");
        assertThat(SelReportRows.name("row [a] (2) [ok]", keys)).isEqualTo("row [a] (2) › check: ok");
        assertThat(SelReportRows.name("null [top]", keys)).isEqualTo("(whole script) › check: top");
    }

    /** 6.0.x: warnings per owner (the script's under "-"); a passed owner with any is DEGRADED. */
    @Test
    void warnCheckpointsMakeTheirOwnerDegraded() {
        Map<String, Boolean> rows = new LinkedHashMap<>();
        rows.put("login (1) [logged in]", true);    // a pass checkpoint: no warning
        rows.put("login (1)", true);
        rows.put("row [a] (2) [slow]", false);      // a warn of a data-driven subtest whose name has brackets
        rows.put("row [a] (2)", true);
        rows.put("null [banner missing]", false);   // a warn outside any subtest: the script's
        rows.put("x [y]", true);                    // a subtest, not a checkpoint
        Map<String, List<String>> w = SelReportRows.warnings(rows, b -> b);
        assertThat(w).containsOnlyKeys("row [a] (2)", "-");
        assertThat(w.get("row [a] (2)")).containsExactly("slow");
        assertThat(w.get("-")).containsExactly("banner missing");
        assertThat(SelReportRows.isCheck("row [a] (2) [slow]", rows.keySet())).isTrue();
        assertThat(SelReportRows.isCheck("x [y]", rows.keySet())).isFalse();
        assertThat(SelReportRows.status(true, w.get("row [a] (2)"))).isEqualTo("DEGRADED");
        assertThat(SelReportRows.status(true, w.get("login (1)"))).isEqualTo("SUCCESS");
        assertThat(SelReportRows.status(false, w.get("row [a] (2)"))).isEqualTo("FAILED");   // a failure wins over warnings
        assertThat(SelReportRows.status(null, null)).isEqualTo("UNKNOWN");
    }

    @Test
    void subtestsKeepTheirNameAndNotRunIsUnknown() {
        assertThat(SelReportRows.name("login (1)", keys)).isEqualTo("login (1)");
        assertThat(SelReportRows.name("x [y]", keys)).isEqualTo("x [y]"); // a subtest whose own name ends in brackets
        assertThat(SelReportRows.status("x [y]", keys, false)).isEqualTo("FAILED");
        assertThat(SelReportRows.status("login (1)", keys, null)).isEqualTo("UNKNOWN");
        assertThat(SelReportRows.checkOwner("login (1)", keys)).isNull();
    }

    @Test
    void csvAndPdfRowsUseTheLabelsAndStatuses() throws Exception {
        StringWriter sw = new StringWriter();
        CSVWriter csv = new CSVWriter(sw);
        Document doc = new Document(new PdfDocument(new PdfWriter(new ByteArrayOutputStream())));
        Table t = ReportHandler.TestFileReporter.start("run", true, doc, csv);
        ReportHandler.TestFileReporter.addSubTest(1, "local", 1, "t.sel", SelReportRows.name("-", keys), "1.2s", SelReportRows.status("-", keys, false), "boom", "f.html", "p1", t, doc, csv);
        ReportHandler.TestFileReporter.addSubTest(2, "local", 1, "t.sel", SelReportRows.name("login (1) [logged in]", keys), "0s", SelReportRows.status("login (1) [logged in]", keys, false), null, "g.html", "p2", t, doc, csv);
        ReportHandler.TestFileReporter.addSubTest(3, "local", 1, "t.sel", SelReportRows.name("later (1)", keys), "0s", SelReportRows.UNKNOWN, "Skipped", null, "p3", t, doc, csv);
        doc.add(t);
        doc.close();
        csv.flush();
        String out = sw.toString();
        assertThat(out).contains("\"S.No\",\"Node\",\"Run.No\",\"Session\",\"Sub Test Name\",\"Execution Time\",\"Status\",\"Message\"");
        assertThat(out).contains("\"1\",\"local\",\"1\",\"t.sel\",\"(whole script)\",\"1.2s\",\"FAILED\",\"boom\"");
        assertThat(out).contains("\"login (1) › check: logged in\",\"0s\",\"WARNING\",\"\"");
        assertThat(out).contains("\"later (1)\",\"0s\",\"UNKNOWN\",\"Skipped\"");
        assertThat(out).doesNotContain("\"-\"").doesNotContain("\"true\"").doesNotContain("\"false\"");
    }

    @Test
    void checkpointsFollowTheirSubtest() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : new String[] { "ok1 (1)", "null [top]", "chk (1) [a]", "chk (1) [b]", "chk (1)", "row [x] (1) [y]", "row [x] (1)", "never" }) m.put(k, 0);
        assertThat(SelReportRows.ordered(m).stream().map(Map.Entry::getKey).collect(Collectors.toList()))
                .containsExactly("ok1 (1)", "null [top]", "chk (1)", "chk (1) [a]", "chk (1) [b]", "row [x] (1)", "row [x] (1) [y]", "never");
    }

    @Test
    void ownerIsTheLongestRunningRowNeverAPlaceholder() {
        List<String> k = Arrays.asList("row", "row [a] (1)", "row [a] (1) [ok]", "checkout", "checkout [guest]", "pay (1) ", "pay (1)  [done]");
        assertThat(SelReportRows.name("row [a] (1) [ok]", k)).isEqualTo("row [a] (1) › check: ok");
        assertThat(SelReportRows.checkOwner("checkout [guest]", k)).isNull(); // two not-run placeholders
        assertThat(SelReportRows.status("checkout [guest]", k, null)).isEqualTo("UNKNOWN");
        assertThat(SelReportRows.checkOwner("pay (1)  [done]", k)).isEqualTo("pay (1) "); // data-driven name with a trailing space
        assertThat(SelReportRows.name("chk (1) [msg [x]]", Arrays.asList("chk (1)"))).isEqualTo("chk (1) › check: msg [x]");
    }
}
