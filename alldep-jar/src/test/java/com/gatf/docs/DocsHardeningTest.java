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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.TestCase;

/** Δ190 blind-verifier round: secrets on every path, unique IDs, cycles and fan-out, skeleton edge cases. */
class DocsHardeningTest {

    @TempDir
    Path dir;

    static final String S = "S3CR3T_value_42";

    @Test
    void noSecretReachesAnyOutputFromAnyPath() throws Exception {
        Files.createDirectories(dir.resolve("data"));
        Files.writeString(dir.resolve("data/users.csv"), "alice," + S + "\n");
        Path sel = dir.resolve("login.sel");
        Files.writeString(sel, "// Login @REQ-1\nopen chrome\ngoto https://admin:" + S + "@shop.test/?token=" + S + "&page=1\n"
                + "curl -H \"Authorization: Bearer " + S + "\" https://api.test/x?api_key=" + S + "\n"
                + "type \"" + S + "\" id@'password'\n"
                + "type \"" + S + "\" css@'input[type=password]'\n"
                + "#file \"data/users.csv\" user,password\n{\n    type \"$v{password}\" id@'pw'\n}\n");
        SelDocs.Options so = new SelDocs.Options();
        so.data = DataRows.config(null, dir.toFile());
        List<TestDoc> docs = new ArrayList<TestDoc>(SelDocs.fromScript(sel, "ui/login.sel", "ui", so, new SelDocs.Report()));
        assertThat(docs.get(0).dataRowsTable).isNotEmpty();

        TestCase tc = new TestCase();
        tc.setName("Call");
        tc.setUrl("/x");
        tc.setSourcefileName("api/x.xml");
        tc.getHeaders().put("X-Auth-Key", S);
        tc.getHeaders().put("Ocp-Apim-Subscription-Key", S);
        tc.getHeaders().put("X-Custom", "Bearer " + S);
        tc.setContent("{\"nested\": {\"client_secret\": \"" + S + "\"}, \"list\": [{\"password\": \"" + S + "\"}]}");
        tc.setExpectedResContent("{\"token\": \"" + S + "\"}");
        docs.add(ApiDocs.from(tc, "api", TestDoc.DEFAULT_REQ));
        TestCase form = new TestCase();
        form.setName("Form");
        form.setUrl("/f");
        form.setSourcefileName("api/x.xml");
        form.setContent("password=" + S + "&x={y}");
        docs.add(ApiDocs.from(form, "api", TestDoc.DEFAULT_REQ));
        TestCase xml = new TestCase();
        xml.setName("Xml");
        xml.setUrl("/x");
        xml.setSourcefileName("api/x.xml");
        xml.setContent("<auth user=\"u\" password=\"" + S + "\"><apiKey>" + S + "</apiKey></auth>");
        docs.add(ApiDocs.from(xml, "api", TestDoc.DEFAULT_REQ));

        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir.resolve("out");
        o.exports = ToolExports.parse("all");
        o.dataRows = "table";
        TestDocsGenerator.write(docs, o);
        int files = 0;
        try (Stream<Path> w = Files.walk(o.outDir)) {
            for (Path p : (Iterable<Path>) w.filter(Files::isRegularFile)::iterator) {
                files++;
                String text = p.toString().endsWith(".xlsx") ? unzipText(p) : new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                assertThat(text).as(p.getFileName().toString()).doesNotContain(S);
            }
        }
        assertThat(files).isEqualTo(12);
        String tcs = Files.readString(o.outDir.resolve("gatf-testcases.csv"));
        assertThat(tcs).contains("Navigate to https://admin:****@shop.test/?token=****&page=1", "Enter \"\"****\"\" into #password", "alice | ****",
                "X-Custom: Bearer ****");
    }

    /** Every xml part of an xlsx (all sheets, shared strings) as text. */
    private static String unzipText(Path x) throws Exception {
        StringBuilder b = new StringBuilder();
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(x.toFile())) {
            for (java.util.zip.ZipEntry e : java.util.Collections.list(z.entries())) b.append(new String(z.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
        }
        return b.toString();
    }

    @Test
    void explicitIdsNeverCollide() {
        List<TestDoc> ds = new ArrayList<TestDoc>();
        for (String src : new String[] { "a.sel", "b.sel" }) {
            TestDoc d = new TestDoc();
            d.type = "UI";
            d.source = src;
            d.addTags("@id:X-1", TestDoc.DEFAULT_REQ);
            ds.add(d);
        }
        StableIds.assign(ds);
        assertThat(ds).extracting(d -> d.id).containsExactly("X-1", "X-1-2");
    }

    @Test
    void dataRowIdsFollowTheRowNotItsPosition() {
        TestDoc a = new TestDoc(), b = new TestDoc();
        for (TestDoc d : new TestDoc[] { a, b }) { d.type = "UI"; d.source = "s.sel"; d.name = "n"; }
        a.dataRowKey = "user=alice";
        b.dataRowKey = "user=bob";
        StableIds.assign(new ArrayList<TestDoc>(List.of(a, b)));
        String ida = a.id, idb = b.id;
        StableIds.assign(new ArrayList<TestDoc>(List.of(b, a)));
        assertThat(a.id).isEqualTo(ida);
        assertThat(b.id).isEqualTo(idb);
    }

    @Test
    void includeCyclesAndCallFanOutAreBounded() throws Exception {
        Files.writeString(dir.resolve("a.sel"), "open chrome\ninclude b.sel\nclick id@'a'\n");
        Files.writeString(dir.resolve("b.sel"), "include a.sel\nclick id@'b'\n");
        SelDocs.Report r = new SelDocs.Report();
        TestDoc d = SelDocs.fromScript(dir.resolve("a.sel"), "a.sel", "", new SelDocs.Options(), r).get(0);
        assertThat(d.steps).containsExactly("Open the chrome browser", "Run the steps in a.sel", "Click #b", "Click #a");
        assertThat(r.problems).singleElement().asString().contains("include cycle");

        StringBuilder fan = new StringBuilder("open chrome\nfunc \"f\"\n{\n    click id@'x'\n");
        for (int i = 0; i < 12; i++) fan.append("    @call \"f\"\n");
        fan.append("}\n@call \"f\"\n");
        Files.writeString(dir.resolve("fan.sel"), fan.toString());
        SelDocs.Report r2 = new SelDocs.Report();
        TestDoc f = SelDocs.fromScript(dir.resolve("fan.sel"), "fan.sel", "", new SelDocs.Options(), r2).get(0);
        assertThat(f.steps.size()).isLessThanOrEqualTo(SelDocs.MAX_LINES);
        assertThat(f.steps).contains("[f] Perform \"f\" again (recursive call)");
        assertThat(r2.problems).isEmpty();   // recursion is one step per call: no fan-out

        StringBuilder wide = new StringBuilder("open chrome\nfunc \"g\"\n{\n");
        for (int i = 0; i < 60; i++) wide.append("    click id@'x").append(i).append("'\n");
        wide.append("}\nfunc \"h\"\n{\n");
        for (int i = 0; i < 60; i++) wide.append("    @call \"g\"\n");
        wide.append("}\n@call \"h\"\n");
        Files.writeString(dir.resolve("wide.sel"), wide.toString());
        SelDocs.Report r3 = new SelDocs.Report();
        TestDoc w = SelDocs.fromScript(dir.resolve("wide.sel"), "wide.sel", "", new SelDocs.Options(), r3).get(0);
        assertThat(w.steps.size()).isLessThanOrEqualTo(SelDocs.MAX_LINES);
        assertThat(r3.problems).singleElement().asString().contains("more than " + SelDocs.MAX_LINES);
    }

    @Test
    void skeletonEdgeCases() throws Exception {
        assertThat(SelSkeleton.gate("hover xpath@\"//a[@x=\\\"]\"")).isNull();   // quotes inside a locator: refused
        assertThat(SelSkeleton.safeId("C 123")).isEqualTo("C_123");
        assertThat(SelSkeleton.safeId("TC#1")).isEqualTo("TC_1");
        List<String[]> rows = new ArrayList<String[]>();
        rows.add(new String[] { "Test Case ID", "Title", "Module", "Test Steps" });
        rows.add(new String[] { "C 123", "One", "../../escape", "a" });
        rows.add(new String[] { "", "Two", "Web", "b" });
        rows.add(new String[] { "", "Three", "web", "c" });
        SelSkeleton.Result r = SelSkeleton.write(SelSkeleton.read(rows), "x.csv", null);
        assertThat(r.files.keySet()).containsExactly("_/_/escape.sel", "Web.sel", "web-2.sel");
        assertThat(r.files.get("_/_/escape.sel")).contains("// @id:C_123");
        assertThat(r.notes).singleElement().asString().contains("C_123");
        Path out = dir.resolve("sk");
        for (String n : r.files.keySet()) assertThat(out.resolve(n).normalize().startsWith(out)).as(n).isTrue();
    }

    @Test
    void requirementHeadersAndApiNamesInBrackets() throws Exception {
        for (String h : new String[] { "Requirement Key", "Req. ID", "Requirement #", "issue_key", "ID" }) {
            Path f = dir.resolve("r.csv");
            Files.writeString(f, h + ",Title\nREQ-12a,x\nREQS-5,y\n");
            assertThat(Sheets.readRequirements(f)).as(h).extracting(q -> q.id).containsExactly("REQ-12a", "REQS-5");
        }
        TestDoc api = new TestDoc();
        api.type = "API";
        api.source = "api/x.xml";
        api.name = "[smoke] case";
        Traceability.applyResults(List.of(api), List.of(new Traceability.Result("api/x.xml", "[smoke] case", "passed", null)));
        assertThat(api.status).isEqualTo("passed");
        assertThat(api.variantStatus).isEmpty();
    }
}
